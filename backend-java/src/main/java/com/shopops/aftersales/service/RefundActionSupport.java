package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.aftersales.repository.RefundItemRepository;
import com.shopops.aftersales.repository.RefundRepository;
import com.shopops.aftersales.repository.RefundRows.OccupiedRefundItemRow;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.aftersales.repository.ReturnOrderRepository;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.payment.adapter.PaymentAdapter;
import com.shopops.payment.adapter.PaymentAdapterRegistry;
import com.shopops.payment.config.PaymentProperties;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared persistence/audit/payment-refund helpers for CREATE_REFUND/CREATE_COMPENSATION handlers. */
@Component
public class RefundActionSupport {
    public static final String SOURCE_OPS_API = "OPS_API";
    public static final String SOURCE_APPROVAL_WORKER = "APPROVAL_WORKER";
    public static final String SOURCE_REFUND_CALLBACK = "REFUND_CALLBACK";
    public static final String SOURCE_OPS_REFUND_API = "OPS_API";

    private final OrderRepository orderRepository;
    private final RefundRepository refundRepository;
    private final RefundItemRepository refundItemRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final RefundPricingService pricingService;
    private final PaymentAdapterRegistry adapterRegistry;
    private final PaymentProperties paymentProperties;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;

    public RefundActionSupport(OrderRepository orderRepository,
                               RefundRepository refundRepository,
                               RefundItemRepository refundItemRepository,
                               ReturnOrderRepository returnOrderRepository,
                               RefundPricingService pricingService,
                               PaymentAdapterRegistry adapterRegistry,
                               PaymentProperties paymentProperties,
                               SecurityAuditService securityAuditService,
                               ObjectMapper objectMapper) {
        this.orderRepository = orderRepository;
        this.refundRepository = refundRepository;
        this.refundItemRepository = refundItemRepository;
        this.returnOrderRepository = returnOrderRepository;
        this.pricingService = pricingService;
        this.adapterRegistry = adapterRegistry;
        this.paymentProperties = paymentProperties;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
    }

    public OrderRepository orderRepository() {
        return orderRepository;
    }

    public RefundRepository refundRepository() {
        return refundRepository;
    }

    public RefundItemRepository refundItemRepository() {
        return refundItemRepository;
    }

    public ReturnOrderRepository returnOrderRepository() {
        return returnOrderRepository;
    }

    public RefundPricingService pricingService() {
        return pricingService;
    }

    public ObjectMapper objectMapper() {
        return objectMapper;
    }

    public OrderRow lockOrderForStore(String orderId, String storeId, String actorUserId) {
        if (!RefundSupport.isUuid(orderId)) {
            throw RefundSupport.validation("order_id", "order_id 必须为 UUID");
        }
        OrderRow order = orderRepository.findByIdForUpdate(orderId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!storeId.equals(order.storeId())) {
            securityAuditService.recordAccessDenied(order.storeId(), actorUserId,
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "order_belongs_to_other_store", null);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                    ErrorCode.CROSS_STORE_ACCESS.description());
        }
        return order;
    }

    public RefundRow lockRefund(String refundId) {
        if (!RefundSupport.isUuid(refundId)) {
            throw RefundSupport.validation("refund_id", "refund_id 必须为 UUID");
        }
        return refundRepository.findByIdForUpdate(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
    }

    public List<OrderItemRow> orderItems(String orderId) {
        return orderRepository.listOrderItems(orderId);
    }

    public List<RefundRow> orderRefunds(String orderId) {
        return refundRepository.listByOrderId(orderId);
    }

    public List<OccupiedRefundItemRow> occupiedItems(String orderId) {
        return refundItemRepository.listOccupiedByOrderId(orderId);
    }

    public String initiatePaymentRefund(String refundId, String orderId, long amountCents,
                                        String reason) {
        PaymentAdapter adapter = adapterRegistry.require(paymentProperties.getAdapter());
        PaymentAdapter.PaymentRefundCreation creation;
        try {
            creation = adapter.createRefund(new PaymentAdapter.PaymentRefundCreateCommand(
                    refundId, orderId, amountCents, reason));
        } catch (RuntimeException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "支付退款发起失败");
        }
        if (creation == null || creation.paymentRefundNo() == null
                || creation.paymentRefundNo().isBlank() || creation.paymentRefundNo().length() > 128) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "支付适配器返回非法退款单号");
        }
        return creation.paymentRefundNo();
    }

    public void auditStatus(String storeId, String refundId, String orderId, String refundType,
                            String actorUserId, String source, String action, String beforeStatus,
                            String afterStatus, Long amountCents, String failureReason,
                            LocalDateTime now) {
        Map<String, Object> before = beforeStatus == null ? null : new LinkedHashMap<>();
        if (before != null) {
            before.put("status", beforeStatus);
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("refund_id", refundId);
        after.put("order_id", orderId);
        after.put("refund_type", refundType);
        after.put("status", afterStatus);
        if (amountCents != null) {
            after.put("amount_cents", amountCents);
        }
        if (failureReason != null) {
            after.put("failure_reason", RefundSupport.truncate(failureReason, 256));
        }
        after.put("event_time", RefundSupport.isoInstant(now));
        securityAuditService.recordStore(storeId, actorUserId == null ? "SYSTEM" : "USER",
                actorUserId, source, "REFUND", refundId, action, before, after);
    }

    public void auditStatus(RefundRow refund, String actorUserId, String source, String action,
                            String beforeStatus, String afterStatus, String failureReason,
                            LocalDateTime now) {
        auditStatus(refund.storeId(), refund.id(), refund.orderId(), refund.refundType(),
                actorUserId, source, action, beforeStatus, afterStatus, refund.amountCents(),
                failureReason, now);
    }

    public void auditReturn(String storeId, String returnOrderId, String refundId, String orderId,
                            String actorUserId, String source, String action, String beforeStatus,
                            String afterStatus, LocalDateTime now) {
        auditReturn(storeId, returnOrderId, refundId, orderId, actorUserId, source, action,
                beforeStatus, afterStatus, now, null);
    }

    public void auditReturn(String storeId, String returnOrderId, String refundId, String orderId,
                            String actorUserId, String source, String action, String beforeStatus,
                            String afterStatus, LocalDateTime now, Map<String, Object> extra) {
        Map<String, Object> before = beforeStatus == null ? null : new LinkedHashMap<>();
        if (before != null) {
            before.put("status", beforeStatus);
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("return_order_id", returnOrderId);
        after.put("refund_id", refundId);
        after.put("order_id", orderId);
        after.put("status", afterStatus);
        after.put("event_time", RefundSupport.isoInstant(now));
        if (extra != null) {
            after.putAll(extra);
        }
        securityAuditService.recordStore(storeId, actorUserId == null ? "SYSTEM" : "USER",
                actorUserId, source, "RETURN_ORDER", returnOrderId, action, before, after);
    }

    public ObjectNode objectNode() {
        return objectMapper.createObjectNode();
    }
}
