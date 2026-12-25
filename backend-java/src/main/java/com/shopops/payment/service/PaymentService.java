package com.shopops.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.payment.adapter.PaymentAdapter;
import com.shopops.payment.adapter.PaymentAdapterRegistry;
import com.shopops.payment.config.PaymentProperties;
import com.shopops.payment.dto.PaymentPayRequest;
import com.shopops.payment.dto.PaymentResponse;
import com.shopops.payment.repository.PaymentRepository;
import com.shopops.payment.repository.PaymentRows.PaymentRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** T09 pay initiation/retry API service (D22). */
@Service
public class PaymentService {
    private static final String CHANNEL_MOCK = "MOCK";

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentAdapterRegistry adapterRegistry;
    private final PaymentProperties paymentProperties;
    private final PaymentViewMapper viewMapper;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public PaymentService(OrderRepository orderRepository,
                          PaymentRepository paymentRepository,
                          PaymentAdapterRegistry adapterRegistry,
                          PaymentProperties paymentProperties,
                          PaymentViewMapper viewMapper,
                          HttpIdempotencyCoordinator idempotencyCoordinator,
                          SecurityAuditService securityAuditService,
                          ObjectMapper objectMapper,
                          PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.adapterRegistry = adapterRegistry;
        this.paymentProperties = paymentProperties;
        this.viewMapper = viewMapper;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public PaymentResponse pay(String userId, String orderId, String idempotencyKey,
                               PaymentPayRequest request) {
        PaymentSupport.validateIdempotencyKey(idempotencyKey);
        if (!PaymentSupport.isUuid(orderId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        String channel = normalizeChannel(request == null ? null : request.channel());
        String scope = "POST:/api/mall/orders/" + orderId + "/pay:" + userId;
        String requestHash = requestHash(channel);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                null, scope, idempotencyKey, requestHash, "PAYMENT");
        if (claim.replay()) {
            return parseStoredResponse(claim.responseBodyJson());
        }
        try {
            return transactionTemplate.execute(tx -> payInTx(userId, orderId, idempotencyKey,
                    channel, scope));
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private PaymentResponse payInTx(String userId, String orderId, String idempotencyKey,
                                     String channel, String scope) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        OrderRow order = orderRepository.findOwnedByIdForUpdate(orderId, userId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!"PENDING_PAYMENT".equals(order.status())) {
            throw new ApiException(ErrorCode.ORDER_NOT_PAYABLE, "当前订单状态不可支付",
                    Map.of("status", order.status()));
        }
        if (!order.paymentDeadlineAt().isAfter(now)) {
            throw new ApiException(ErrorCode.PAYMENT_TIMEOUT, ErrorCode.PAYMENT_TIMEOUT.description());
        }
        PaymentRow existing = paymentRepository.findByOrderIdForUpdate(orderId).orElse(null);
        if (existing != null && existing.amountCents() != order.payableCents()) {
            throw new ApiException(ErrorCode.PAYMENT_NOT_ALLOWED, "支付金额与订单应付金额不一致");
        }
        PaymentRow result;
        if (existing == null) {
            PaymentAdapter adapter = adapterRegistry.require(paymentProperties.getAdapter());
            PaymentAdapter.PaymentCreation creation = createPayment(adapter, order, 1, channel);
            result = new PaymentRow(UuidV7.nextString(), orderId, order.storeId(), userId,
                    order.payableCents(), 1, "PENDING", channel, creation.providerPaymentNo(),
                    null, idempotencyKey, null, 0L, now, now);
            paymentRepository.insert(result);
            Map<String, Object> after = auditView(result);
            securityAuditService.recordStore(order.storeId(), "USER", userId, "MALL_API", "PAYMENT",
                    result.id(), "PAYMENT_INITIATED", null, after);
        } else if ("PENDING".equals(existing.status())) {
            result = existing;
        } else if ("FAILED".equals(existing.status()) || "TIMEOUT".equals(existing.status())) {
            int nextAttempt = existing.attemptNo() + 1;
            PaymentAdapter adapter = adapterRegistry.require(paymentProperties.getAdapter());
            PaymentAdapter.PaymentCreation creation = createPayment(adapter, order, nextAttempt, channel);
            int updated = paymentRepository.updateRetry(orderId, existing.version(),
                    order.payableCents(), channel, creation.providerPaymentNo(), idempotencyKey, now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.PAYMENT_NOT_ALLOWED, "支付尝试状态并发冲突");
            }
            result = paymentRepository.findByOrderId(orderId)
                    .orElseThrow(() -> new ApiException(ErrorCode.INTERNAL_ERROR, "支付记录更新失败"));
            Map<String, Object> before = auditView(existing);
            Map<String, Object> after = auditView(result);
            securityAuditService.recordStore(order.storeId(), "USER", userId, "MALL_API", "PAYMENT",
                    result.id(), "PAYMENT_RETRIED", before, after);
        } else {
            throw new ApiException(ErrorCode.PAYMENT_NOT_ALLOWED, "当前支付状态不允许发起支付",
                    Map.of("status", existing.status()));
        }
        PaymentResponse response = viewMapper.toResponse(result);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                "PAYMENT", result.id());
        return response;
    }

    private PaymentAdapter.PaymentCreation createPayment(PaymentAdapter adapter, OrderRow order,
                                                         int attemptNo, String channel) {
        PaymentAdapter.PaymentCreation creation = adapter.createPayment(
                new PaymentAdapter.PaymentCreateCommand(order.id(), order.payableCents(), attemptNo, channel));
        if (creation == null || creation.providerPaymentNo() == null
                || creation.providerPaymentNo().isBlank() || creation.providerPaymentNo().length() > 128) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "支付适配器返回非法支付单号");
        }
        return creation;
    }

    private Map<String, Object> auditView(PaymentRow row) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("payment_id", row.id());
        map.put("order_id", row.orderId());
        map.put("amount_cents", row.amountCents());
        map.put("attempt_no", row.attemptNo());
        map.put("status", row.status());
        map.put("channel", row.channel());
        map.put("external_payment_no_masked", PaymentSupport.maskExternalPaymentNo(row.externalPaymentNo()));
        return map;
    }

    private static String normalizeChannel(String raw) {
        if (raw == null || raw.isBlank()) {
            return CHANNEL_MOCK;
        }
        String value = raw.trim();
        if (!CHANNEL_MOCK.equals(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "仅支持 MOCK 支付渠道",
                    Map.of("field", "channel", "allowed", CHANNEL_MOCK));
        }
        return value;
    }

    private String requestHash(String channel) {
        Map<String, Object> canonical = new TreeMap<>();
        canonical.put("channel", channel);
        try {
            return PaymentSupport.sha256Hex(objectMapper.writeValueAsString(canonical));
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to hash pay request");
        }
    }

    private PaymentResponse parseStoredResponse(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, PaymentResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored payment response");
        }
    }
}
