package com.shopops.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.event.ProcessedEventService;
import com.shopops.common.id.UuidV7;
import com.shopops.common.logging.LogSanitizer;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.order.service.OrderInventoryService;
import com.shopops.payment.dto.PaymentCallbackAck;
import com.shopops.payment.repository.PaymentRepository;
import com.shopops.payment.repository.PaymentRows.PaymentRow;
import com.shopops.promotion.service.CouponCheckoutService;
import com.shopops.promotion.service.FlashSaleOrderLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Transactional payment callback state machine. All order/payment/inventory/Outbox/audit/anomaly
 * effects commit or roll back together; orders are always locked before payments (D22).
 */
@Service
public class PaymentCallbackService {
    private static final String CONSUMER_PREFIX = "payment-callback:";

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final OrderInventoryService inventoryService;
    private final ProcessedEventService processedEventService;
    private final OutboxEventService outboxEventService;
    private final SecurityAuditService securityAuditService;
    private final PaymentAnomalyService anomalyService;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final FlashSaleOrderLifecycle flashSaleOrderLifecycle;
    private final CouponCheckoutService couponCheckoutService;
    private final TransactionTemplate transactionTemplate;

    public PaymentCallbackService(OrderRepository orderRepository,
                                  PaymentRepository paymentRepository,
                                  OrderInventoryService inventoryService,
                                  ProcessedEventService processedEventService,
                                  OutboxEventService outboxEventService,
                                  SecurityAuditService securityAuditService,
                                  PaymentAnomalyService anomalyService,
                                  JdbcTemplate jdbcTemplate,
                                  ObjectMapper objectMapper,
                                  FlashSaleOrderLifecycle flashSaleOrderLifecycle,
                                  CouponCheckoutService couponCheckoutService,
                                  PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.inventoryService = inventoryService;
        this.processedEventService = processedEventService;
        this.outboxEventService = outboxEventService;
        this.securityAuditService = securityAuditService;
        this.anomalyService = anomalyService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.flashSaleOrderLifecycle = flashSaleOrderLifecycle;
        this.couponCheckoutService = couponCheckoutService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public PaymentCallbackAck process(VerifiedPaymentCallback callback, LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("callback-payment")) {
            return transactionTemplate.execute(status -> processInTx(callback, now));
        }
    }

    private PaymentCallbackAck processInTx(VerifiedPaymentCallback callback, LocalDateTime now) {
        OrderRow order = orderRepository.findByIdForUpdate(callback.orderId()).orElseThrow(() ->
                new ApiException(ErrorCode.VALIDATION_ERROR, "订单不存在",
                        Map.of("field", "payload.order_id")));
        PaymentRow payment = paymentRepository.findByOrderIdForUpdate(order.id()).orElse(null);
        String consumerName = consumerName(payment, order.id());
        String eventId = callbackEventId(callback.provider(), callback.callbackId());

        List<String> existing = jdbcTemplate.queryForList(
                "SELECT consumer_name FROM processed_events WHERE event_id = ?",
                String.class, eventId);
        boolean expectedSeen = existing.contains(consumerName);
        boolean otherCallbackConsumer = existing.stream()
                .anyMatch(name -> name.startsWith(CONSUMER_PREFIX) && !name.equals(consumerName));
        if (otherCallbackConsumer) {
            return anomaly(callback, order, payment, "CALLBACK_ID_REUSED", now,
                    "callback_id 已被其他支付使用");
        }
        if (expectedSeen) {
            return duplicateAck(callback, order, payment);
        }
        if (!processedEventService.tryMarkProcessed(eventId, consumerName)) {
            return duplicateAck(callback, order, payment);
        }

        if (payment == null) {
            return anomaly(callback, order, null, "PAYMENT_NOT_FOUND", now, "订单尚无支付记录");
        }
        if (callback.paymentId() != null && !callback.paymentId().equals(payment.id())) {
            return anomaly(callback, order, payment, "PAYMENT_ID_MISMATCH", now, "payment_id 不匹配");
        }
        if (callback.externalPaymentNo() != null
                && !callback.externalPaymentNo().equals(payment.externalPaymentNo())) {
            return anomaly(callback, order, payment, "EXTERNAL_PAYMENT_NO_MISMATCH", now,
                    "external_payment_no 不匹配");
        }
        if (payment.attemptNo() != callback.attemptNo()) {
            return anomaly(callback, order, payment, "STALE_ATTEMPT", now, "支付尝试号已过期");
        }
        if (payment.amountCents() != callback.amountCents()
                || order.payableCents() != callback.amountCents()) {
            return anomaly(callback, order, payment, "AMOUNT_MISMATCH", now, "回调金额与订单应付金额不匹配");
        }
        if (callback.success()) {
            return processSuccess(callback, order, payment, now);
        }
        return processFailure(callback, order, payment, now);
    }

    private PaymentCallbackAck processSuccess(VerifiedPaymentCallback callback, OrderRow order,
                                              PaymentRow payment, LocalDateTime now) {
        if ("SUCCEEDED".equals(payment.status())) {
            return anomaly(callback, order, payment, "DUPLICATE_SUCCESS_CALLBACK", now,
                    "不同 callback_id 的重复成功回调");
        }
        if ("CANCELLED".equals(order.status())) {
            return anomaly(callback, order, payment, "LATE_CALLBACK_CANCELLED_ORDER", now,
                    "已取消订单收到迟到成功回调");
        }
        if (!"PENDING_PAYMENT".equals(order.status())) {
            return anomaly(callback, order, payment, "ORDER_NOT_PENDING_PAYMENT", now,
                    "订单状态不允许支付成功回调");
        }
        if (!"PENDING".equals(payment.status())) {
            return anomaly(callback, order, payment, "PAYMENT_NOT_PENDING", now,
                    "支付状态不允许成功回调");
        }
        if (!order.paymentDeadlineAt().isAfter(now)) {
            return anomaly(callback, order, payment, "LATE_CALLBACK_AFTER_TIMEOUT", now,
                    "订单支付期限已过");
        }
        int paymentUpdated = paymentRepository.markSucceeded(payment.id(), payment.version(),
                payment.attemptNo(), callback.callbackId(), now);
        if (paymentUpdated != 1) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "支付成功状态并发冲突");
        }
        int orderUpdated = orderRepository.markPaid(order.id(), order.version(), now);
        if (orderUpdated != 1) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "订单支付状态并发冲突");
        }
        List<OrderItemRow> items = orderRepository.listOrderItems(order.id());
        inventoryService.confirmSale(order.storeId(), order.id(), null, "PAYMENT_CALLBACK",
                items.stream().map(item -> new OrderInventoryService.Line(
                        item.skuId(), item.quantity())).toList(), now);
        flashSaleOrderLifecycle.markPaidInTx(order.storeId(), order.id(), now);
        couponCheckoutService.redeemForOrderInTx(order.storeId(), order.id(), now);

        Map<String, Object> orderPaidPayload = new LinkedHashMap<>();
        orderPaidPayload.put("order_id", order.id());
        orderPaidPayload.put("user_id", order.userId());
        orderPaidPayload.put("payable_cents", order.payableCents());
        orderPaidPayload.put("paid_at", PaymentSupport.isoInstant(now));
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "order.paid",
                order.storeId(), "ORDER", order.id(), order.version() + 1, orderPaidPayload, null));

        Map<String, Object> callbackPayload = new LinkedHashMap<>();
        callbackPayload.put("payment_id", payment.id());
        callbackPayload.put("order_id", order.id());
        callbackPayload.put("callback_id", callback.callbackId());
        callbackPayload.put("status", "SUCCEEDED");
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "payment.callback.processed", order.storeId(), "PAYMENT", payment.id(),
                payment.version() + 1, callbackPayload, null));

        Map<String, Object> paymentBefore = paymentAudit(payment);
        Map<String, Object> paymentAfter = new LinkedHashMap<>(paymentBefore);
        paymentAfter.put("status", "SUCCEEDED");
        paymentAfter.put("callback_id", callback.callbackId());
        paymentAfter.put("attempt_no", payment.attemptNo());
        securityAuditService.recordStore(order.storeId(), "SYSTEM", null, "PAYMENT_CALLBACK",
                "PAYMENT", payment.id(), "PAYMENT_SUCCEEDED", paymentBefore, paymentAfter);

        Map<String, Object> orderBefore = new LinkedHashMap<>();
        orderBefore.put("status", "PENDING_PAYMENT");
        Map<String, Object> orderAfter = new LinkedHashMap<>();
        orderAfter.put("status", "PAID");
        orderAfter.put("paid_at", PaymentSupport.isoInstant(now));
        orderAfter.put("payable_cents", order.payableCents());
        orderAfter.put("payment_id", payment.id());
        orderAfter.put("attempt_no", payment.attemptNo());
        securityAuditService.recordStore(order.storeId(), "SYSTEM", null, "PAYMENT_CALLBACK",
                "ORDER", order.id(), "ORDER_PAID", orderBefore, orderAfter);

        return new PaymentCallbackAck(true, false, "PROCESSED", callback.callbackId(),
                order.id(), payment.id(), payment.attemptNo(), "SUCCEEDED", "PAID", null);
    }

    private PaymentCallbackAck processFailure(VerifiedPaymentCallback callback, OrderRow order,
                                              PaymentRow payment, LocalDateTime now) {
        if ("SUCCEEDED".equals(payment.status())) {
            return anomaly(callback, order, payment, "FAILURE_AFTER_SUCCESS", now,
                    "支付已成功收到失败回调");
        }
        if (!"PENDING_PAYMENT".equals(order.status())) {
            return anomaly(callback, order, payment, "ORDER_NOT_PENDING_PAYMENT", now,
                    "订单状态不允许失败回调");
        }
        if (!"PENDING".equals(payment.status())) {
            return anomaly(callback, order, payment, "PAYMENT_NOT_PENDING", now,
                    "支付状态不允许失败回调");
        }
        int updated = paymentRepository.markFailed(payment.id(), payment.version(),
                payment.attemptNo(), callback.callbackId(), now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "支付失败状态并发冲突");
        }
        Map<String, Object> callbackPayload = new LinkedHashMap<>();
        callbackPayload.put("payment_id", payment.id());
        callbackPayload.put("order_id", order.id());
        callbackPayload.put("callback_id", callback.callbackId());
        callbackPayload.put("status", "FAILED");
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "payment.callback.processed", order.storeId(), "PAYMENT", payment.id(),
                payment.version() + 1, callbackPayload, null));

        Map<String, Object> before = paymentAudit(payment);
        Map<String, Object> after = new LinkedHashMap<>(before);
        after.put("status", "FAILED");
        after.put("callback_id", callback.callbackId());
        if (callback.failureReason() != null) {
            after.put("failure_reason", safeFailureReason(callback.failureReason()));
        }
        securityAuditService.recordStore(order.storeId(), "SYSTEM", null, "PAYMENT_CALLBACK",
                "PAYMENT", payment.id(), "PAYMENT_FAILED", before, after);
        return new PaymentCallbackAck(true, false, "PROCESSED", callback.callbackId(),
                order.id(), payment.id(), payment.attemptNo(), "FAILED", "PENDING_PAYMENT", null);
    }

    private PaymentCallbackAck anomaly(VerifiedPaymentCallback callback, OrderRow order,
                                       PaymentRow payment, String reason, LocalDateTime now,
                                       String message) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("order_id", order.id());
        if (payment != null) {
            evidence.put("payment_id", payment.id());
        } else if (callback.paymentId() != null) {
            evidence.put("payment_id", callback.paymentId());
        }
        evidence.put("attempt_no", callback.attemptNo());
        evidence.put("payload_amount_cents", callback.amountCents());
        evidence.put("order_payable_cents", order.payableCents());
        evidence.put("order_status", order.status());
        if (payment != null) {
            evidence.put("payment_status", payment.status());
            evidence.put("current_attempt_no", payment.attemptNo());
        }
        if (callback.failureReason() != null) {
            evidence.put("failure_reason", safeFailureReason(callback.failureReason()));
        }
        anomalyService.recordPaymentException(order.storeId(), order.id(), reason, evidence,
                "PAYMENT_CALLBACK", now);
        return new PaymentCallbackAck(true, false, "PAYMENT_EXCEPTION", callback.callbackId(),
                order.id(), payment == null ? callback.paymentId() : payment.id(),
                payment == null ? callback.attemptNo() : payment.attemptNo(),
                payment == null ? null : payment.status(), order.status(), reason + ": " + message);
    }

    private PaymentCallbackAck duplicateAck(VerifiedPaymentCallback callback, OrderRow order,
                                            PaymentRow payment) {
        return new PaymentCallbackAck(true, true, "DUPLICATE", callback.callbackId(),
                order.id(), payment == null ? callback.paymentId() : payment.id(),
                payment == null ? callback.attemptNo() : payment.attemptNo(),
                payment == null ? null : payment.status(), order.status(), "DUPLICATE_CALLBACK");
    }

    private Map<String, Object> paymentAudit(PaymentRow payment) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("payment_id", payment.id());
        map.put("order_id", payment.orderId());
        map.put("amount_cents", payment.amountCents());
        map.put("attempt_no", payment.attemptNo());
        map.put("status", payment.status());
        map.put("channel", payment.channel());
        map.put("external_payment_no_masked", PaymentSupport.maskExternalPaymentNo(payment.externalPaymentNo()));
        return map;
    }

    public static String callbackEventId(String provider, String callbackId) {
        return UUID.nameUUIDFromBytes(("payment-callback|" + provider + "|" + callbackId)
                .getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String consumerName(PaymentRow payment, String orderId) {
        return payment != null ? CONSUMER_PREFIX + payment.id() : CONSUMER_PREFIX + "none:" + orderId;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    private static String safeFailureReason(String value) {
        if (value == null) {
            return null;
        }
        return truncate(LogSanitizer.sanitizeMessage(value), 256);
    }
}
