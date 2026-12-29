package com.shopops.order.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.aftersales.repository.RefundQueryRepository;
import com.shopops.aftersales.repository.RefundRepository;
import com.shopops.aftersales.service.OrderRefundSummaryService;
import com.shopops.aftersales.service.RefundViewMapper;
import com.shopops.catalog.support.ProductJsonSupport;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.order.dto.AddressSnapshot;
import com.shopops.order.dto.CheckoutRequest;
import com.shopops.order.dto.OrderCancelRequest;
import com.shopops.order.dto.OrderItemResponse;
import com.shopops.order.dto.OrderResponse;
import com.shopops.order.repository.AddressRepository;
import com.shopops.order.repository.CartRepository;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.AddressRow;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.logistics.repository.ReviewRepository;
import com.shopops.logistics.service.LogisticsViewMapper;
import com.shopops.payment.repository.PaymentRepository;
import com.shopops.payment.repository.PaymentRows.PaymentRow;
import com.shopops.payment.service.PaymentLifecycleService;
import com.shopops.payment.service.PaymentViewMapper;
import com.shopops.promotion.service.CouponCheckoutService;
import com.shopops.promotion.service.FlashSaleOrderLifecycle;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Service
public class OrderService {
    private final OrderRepository orderRepository;
    private final AddressRepository addressRepository;
    private final CartRepository cartRepository;
    private final OrderItemResolver itemResolver;
    private final OrderConfigService orderConfigService;
    private final OrderAmountCalculator amountCalculator;
    private final OrderInventoryService inventoryService;
    private final OrderIdempotencyCoordinator idempotencyCoordinator;
    private final OutboxEventService outboxEventService;
    private final SecurityAuditService securityAuditService;
    private final ProductJsonSupport jsonSupport;
    private final ObjectMapper objectMapper;
    private final PaymentRepository paymentRepository;
    private final PaymentLifecycleService paymentLifecycleService;
    private final PaymentViewMapper paymentViewMapper;
    private final RefundQueryRepository refundQueryRepository;
    private final RefundRepository refundRepository;
    private final RefundViewMapper refundViewMapper;
    private final OrderRefundSummaryService orderRefundSummaryService;
    private final ReviewRepository reviewRepository;
    private final LogisticsViewMapper logisticsViewMapper;
    private final CouponCheckoutService couponCheckoutService;
    private final FlashSaleOrderLifecycle flashSaleOrderLifecycle;
    private final TransactionTemplate transactionTemplate;

    public OrderService(OrderRepository orderRepository,
                        AddressRepository addressRepository,
                        CartRepository cartRepository,
                        OrderItemResolver itemResolver,
                        OrderConfigService orderConfigService,
                        OrderAmountCalculator amountCalculator,
                        OrderInventoryService inventoryService,
                        OrderIdempotencyCoordinator idempotencyCoordinator,
                        OutboxEventService outboxEventService,
                        SecurityAuditService securityAuditService,
                        ProductJsonSupport jsonSupport,
                        ObjectMapper objectMapper,
                        PaymentRepository paymentRepository,
                        PaymentLifecycleService paymentLifecycleService,
                        PaymentViewMapper paymentViewMapper,
                        RefundQueryRepository refundQueryRepository,
                        RefundRepository refundRepository,
                        RefundViewMapper refundViewMapper,
                        OrderRefundSummaryService orderRefundSummaryService,
                        ReviewRepository reviewRepository,
                        LogisticsViewMapper logisticsViewMapper,
                        CouponCheckoutService couponCheckoutService,
                        FlashSaleOrderLifecycle flashSaleOrderLifecycle,
                        PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.addressRepository = addressRepository;
        this.cartRepository = cartRepository;
        this.itemResolver = itemResolver;
        this.orderConfigService = orderConfigService;
        this.amountCalculator = amountCalculator;
        this.inventoryService = inventoryService;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.outboxEventService = outboxEventService;
        this.securityAuditService = securityAuditService;
        this.jsonSupport = jsonSupport;
        this.objectMapper = objectMapper;
        this.paymentRepository = paymentRepository;
        this.paymentLifecycleService = paymentLifecycleService;
        this.paymentViewMapper = paymentViewMapper;
        this.refundQueryRepository = refundQueryRepository;
        this.refundRepository = refundRepository;
        this.refundViewMapper = refundViewMapper;
        this.orderRefundSummaryService = orderRefundSummaryService;
        this.reviewRepository = reviewRepository;
        this.logisticsViewMapper = logisticsViewMapper;
        this.couponCheckoutService = couponCheckoutService;
        this.flashSaleOrderLifecycle = flashSaleOrderLifecycle;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public OrderResult createOrder(String userId, String idempotencyKey, CheckoutRequest request) {
        validateIdempotencyKey(idempotencyKey);
        if (request.storeId() == null || request.storeId().isBlank()
                || request.addressId() == null || request.addressId().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "store_id/address_id 不能为空",
                    Map.of("field", request.storeId() == null || request.storeId().isBlank()
                            ? "store_id" : "address_id"));
        }
        String storeId = OrderValidation.requireUuid(request.storeId(), "store_id");
        OrderValidation.requireUuid(request.addressId(), "address_id");
        String scope = "POST:/api/mall/orders:" + userId;
        String requestHash = createRequestHash(request);
        OrderIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, requestHash, "ORDER");
        if (claim.replay()) {
            OrderResponse replay = parseStoredResponse(claim.responseBodyJson());
            int status = claim.responseStatus() == null ? 201 : claim.responseStatus();
            return new OrderResult(replay, status);
        }
        try {
            OrderResponse created = transactionTemplate.execute(tx ->
                    createOrderInTx(userId, storeId, request, scope, idempotencyKey));
            return new OrderResult(created, 201);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private OrderResponse createOrderInTx(String userId, String storeId, CheckoutRequest request,
                                           String scope, String idempotencyKey) {
        itemResolver.requireBrowsableStore(storeId);
        AddressRow address = addressRepository.findActiveByIdAndUser(request.addressId(), userId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "地址不存在"));
        List<OrderItemResolver.ResolvedLine> lines =
                itemResolver.resolve(userId, storeId, request.cartItemIds());
        OrderConfigService.OrderConfig config = orderConfigService.load(storeId);
        OrderAmountCalculator.Amounts amounts = amountCalculator.calculate(
                lines.stream().map(line -> new OrderAmountCalculator.Line(
                        line.unitPriceCents(), line.quantity())).toList(), config);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String orderId = UuidV7.nextString();
        LocalDateTime deadline = now.plusMinutes(config.paymentTimeoutMinutes());
        AddressSnapshot snapshot = new AddressSnapshot(
                address.recipient(), address.phone(), address.province(), address.city(),
                address.district(), address.detail());
        String shippingJson = toJson(snapshot);
        List<String> itemIds = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            itemIds.add(UuidV7.nextString());
        }
        CouponCheckoutService.Evaluation couponEvaluation = null;
        long couponDiscount = 0L;
        Map<String, Long> discountShares = Map.of();
        if (request.couponId() != null && !request.couponId().isBlank()) {
            couponEvaluation = couponCheckoutService.evaluate(userId, storeId,
                    lines.stream().map(line -> new CouponCheckoutService.QuoteLine(
                            line.cartItemId(), line.productId(), line.lineAmountCents(),
                            line.allowCoupon())).toList(), request.couponId(), now);
            couponDiscount = couponEvaluation.discountCents();
            discountShares = couponCheckoutService.allocate(couponEvaluation, itemIds);
        }
        long payableCents = amounts.totalItemCents() - couponDiscount + amounts.freightCents();
        if (payableCents < 0) {
            payableCents = 0L;
        }
        String appliedCouponId = couponEvaluation == null ? null : couponEvaluation.coupon().id();
        String orderSource = lines.stream().anyMatch(line -> line.activityId() != null)
                ? "FLASH_SALE" : "NORMAL";
        OrderRow order = new OrderRow(orderId, storeId, userId, orderSource, "PENDING_PAYMENT", "NONE",
                amounts.totalItemCents(), couponDiscount, amounts.freightCents(),
                payableCents, 0L, appliedCouponId, couponDiscount, shippingJson, deadline,
                null, null, null, null, null, null, 0L, now, now);
        orderRepository.insertOrder(order);

        List<OrderItemRow> items = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            OrderItemResolver.ResolvedLine line = lines.get(i);
            String itemId = itemIds.get(i);
            long share = discountShares.getOrDefault(itemId, 0L);
            items.add(new OrderItemRow(itemId, orderId, storeId, line.productId(),
                    line.skuId(), line.title(), line.rawSpecJson(), line.unitPriceCents(),
                    line.quantity(), line.lineAmountCents(), share,
                    line.lineAmountCents() - share, line.activityId(), line.flashSaleRecordId()));
        }
        orderRepository.insertOrderItems(items);
        List<OrderInventoryService.Line> normalReserveLines = lines.stream()
                .filter(line -> line.activityId() == null)
                .map(line -> new OrderInventoryService.Line(line.skuId(), line.quantity()))
                .toList();
        if (!normalReserveLines.isEmpty()) {
            inventoryService.reserve(storeId, orderId, userId, normalReserveLines, now);
        }
        for (OrderItemResolver.ResolvedLine line : lines) {
            if (line.activityId() != null && line.flashSaleRecordId() == null) {
                flashSaleOrderLifecycle.reserveCartFlashLineInTx(storeId, orderId, userId,
                        line.flashActivityItemId(), line.skuId(), line.quantity(), now);
            }
        }
        if (couponEvaluation != null) {
            couponCheckoutService.lockForOrderInTx(couponEvaluation, orderId, now);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("order_id", orderId);
        payload.put("user_id", userId);
        payload.put("order_source", orderSource);
        payload.put("payable_cents", payableCents);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "order.created", storeId,
                "ORDER", orderId, 0L, payload, null));

        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("order_id", orderId);
        auditAfter.put("status", "PENDING_PAYMENT");
        auditAfter.put("order_source", orderSource);
        auditAfter.put("total_item_cents", amounts.totalItemCents());
        auditAfter.put("discount_cents", couponDiscount);
        auditAfter.put("freight_cents", amounts.freightCents());
        auditAfter.put("payable_cents", payableCents);
        auditAfter.put("item_count", items.size());
        if (appliedCouponId != null) {
            auditAfter.put("coupon_id", appliedCouponId);
            auditAfter.put("coupon_discount_cents", couponDiscount);
        }
        auditAfter.put("payment_deadline_at", deadline.toString());
        securityAuditService.recordStore(storeId, "USER", userId, "MALL_API", "ORDER", orderId,
                "ORDER_CREATED", null, auditAfter);

        List<String> orderedCartItemIds = lines.stream()
                .map(OrderItemResolver.ResolvedLine::cartItemId)
                .toList();
        cartRepository.deleteItems(orderedCartItemIds);

        OrderResponse response = toDetailResponse(order, items);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 201, response,
                "ORDER", orderId);
        return response;
    }

    public PageResult<OrderResponse> listOrders(String userId, String fromRaw, String toRaw,
                                                 String statusRaw, Integer page, Integer pageSize,
                                                 String sortRaw) {
        PageQuery query = OrderValidation.validatePage(page, pageSize);
        String sort = OrderValidation.validateSort(sortRaw);
        String status = OrderValidation.validateOrderStatusFilter(statusRaw);
        LocalDateTime from = OrderValidation.parseDateTimeParam(fromRaw, "from");
        LocalDateTime to = OrderValidation.parseDateTimeParam(toRaw, "to");
        if (from != null && to != null) {
            if (from.isAfter(to)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 不能晚于 to",
                        Map.of("field", "from"));
            }
            if (Duration.between(from, to).toDays() > 366) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "时间范围不能超过 366 天",
                        Map.of("field", "from"));
            }
        }
        long total = orderRepository.countOwnedOrders(userId, from, to, status);
        List<OrderResponse> items = orderRepository
                .listOwnedOrders(userId, from, to, status, sort, query.pageSize(), query.offset())
                .stream().map(this::toSummaryResponse).toList();
        return PageResult.of(items, total, query);
    }

    public OrderResponse getOrder(String userId, String orderId) {
        if (!OrderValidation.isUuid(orderId)) {
            throw orderNotFound();
        }
        OrderRow order = orderRepository.findOwnedById(orderId, userId).orElseThrow(OrderService::orderNotFound);
        return toDetailResponse(order, orderRepository.listOrderItems(orderId));
    }

    public PageResult<OrderResponse> listStoreOrders(String storeId, String fromRaw, String toRaw,
                                                     String statusRaw, String riskRaw, Integer page,
                                                     Integer pageSize, String sortRaw) {
        PageQuery query = OrderValidation.validatePage(page, pageSize);
        String sort = OrderValidation.validateSort(sortRaw);
        String status = OrderValidation.validateOrderStatusFilter(statusRaw);
        String risk = validateRiskFilter(riskRaw);
        LocalDateTime from = OrderValidation.parseDateTimeParam(fromRaw, "from");
        LocalDateTime to = OrderValidation.parseDateTimeParam(toRaw, "to");
        if (from != null && to != null) {
            if (from.isAfter(to)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 不能晚于 to",
                        Map.of("field", "from"));
            }
            if (Duration.between(from, to).toDays() > 366) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "时间范围不能超过 366 天",
                        Map.of("field", "from"));
            }
        }
        long total = orderRepository.countStoreOrders(storeId, from, to, status, risk);
        List<OrderResponse> items = orderRepository
                .listStoreOrders(storeId, from, to, status, risk, sort, query.pageSize(), query.offset())
                .stream().map(this::toSummaryResponse).toList();
        return PageResult.of(items, total, query);
    }

    public OrderResponse getStoreOrder(String userId, String storeId, String orderId) {
        if (!OrderValidation.isUuid(orderId)) {
            throw orderNotFound();
        }
        OrderRow order = orderRepository.findById(orderId).orElseThrow(OrderService::orderNotFound);
        if (!storeId.equals(order.storeId())) {
            securityAuditService.recordAccessDenied(order.storeId(), userId,
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "order_belongs_to_other_store", null);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        return toDetailResponse(order, orderRepository.listOrderItems(orderId));
    }

    private static String validateRiskFilter(String risk) {
        if (risk == null || risk.isBlank()) {
            return null;
        }
        String value = risk.trim();
        if (!"LOW".equals(value) && !"MEDIUM".equals(value) && !"HIGH".equals(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "未知风险等级",
                    Map.of("field", "risk_level", "allowed", "LOW,MEDIUM,HIGH"));
        }
        return value;
    }

    public OrderResult cancelOrder(String userId, String orderId, String idempotencyKey,
                                   OrderCancelRequest request) {
        if (!OrderValidation.isUuid(orderId)) {
            throw orderNotFound();
        }
        validateIdempotencyKey(idempotencyKey);
        String reason = normalizeCancelReason(request == null ? null : request.reason());
        String scope = "POST:/api/mall/orders/" + orderId + "/cancel:" + userId;
        String requestHash = cancelRequestHash(reason);
        OrderIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                null, scope, idempotencyKey, requestHash, "ORDER");
        if (claim.replay()) {
            OrderResponse replay = parseStoredResponse(claim.responseBodyJson());
            int status = claim.responseStatus() == null ? 200 : claim.responseStatus();
            return new OrderResult(replay, status);
        }
        try {
            OrderResponse cancelled = transactionTemplate.execute(tx ->
                    cancelOrderInTx(userId, orderId, reason, scope, idempotencyKey));
            return new OrderResult(cancelled, 200);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private OrderResponse cancelOrderInTx(String userId, String orderId, String reason,
                                          String scope, String idempotencyKey) {
        OrderRow order = orderRepository.findOwnedById(orderId, userId).orElseThrow(OrderService::orderNotFound);
        if ("CANCELLED".equals(order.status())) {
            OrderResponse response = toDetailResponse(order, orderRepository.listOrderItems(orderId));
            idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                    "ORDER", orderId);
            return response;
        }
        if (!"PENDING_PAYMENT".equals(order.status())) {
            throw new ApiException(ErrorCode.ORDER_NOT_CANCELLABLE, "当前订单状态不可取消",
                    Map.of("status", order.status()));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        int updated = orderRepository.cancelPendingOrder(orderId, userId, reason, now);
        if (updated != 1) {
            OrderRow latest = orderRepository.findOwnedById(orderId, userId).orElseThrow(OrderService::orderNotFound);
            if ("CANCELLED".equals(latest.status())) {
                OrderResponse response = toDetailResponse(latest, orderRepository.listOrderItems(orderId));
                idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                        "ORDER", orderId);
                return response;
            }
            throw new ApiException(ErrorCode.ORDER_NOT_CANCELLABLE, "当前订单状态不可取消",
                    Map.of("status", latest.status()));
        }
        List<OrderItemRow> items = orderRepository.listOrderItems(orderId);
        paymentLifecycleService.cancelPendingPaymentOnOrderCancel(order.storeId(), orderId, userId, now);
        List<OrderItemRow> normalItems = items.stream()
                .filter(item -> item.flashSaleRecordId() == null && item.activityId() == null)
                .toList();
        List<OrderItemRow> flashItems = items.stream()
                .filter(item -> item.flashSaleRecordId() != null || item.activityId() != null)
                .toList();
        if (!normalItems.isEmpty()) {
            inventoryService.release(order.storeId(), orderId, userId, "MALL_CANCEL",
                    normalItems.stream().map(item -> new OrderInventoryService.Line(
                            item.skuId(), item.quantity())).toList(), now);
        }
        if (!flashItems.isEmpty()) {
            flashSaleOrderLifecycle.releaseOnCancelOrTimeoutInTx(order, flashItems, "CANCELLED",
                    userId, "MALL_CANCEL", now);
        }
        couponCheckoutService.releaseForOrderInTx(order.storeId(), orderId, now);
        writeCancelledOutbox(order, reason, now, order.version() + 1);
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", "PENDING_PAYMENT");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", "CANCELLED");
        after.put("cancel_reason", reason);
        securityAuditService.recordStore(order.storeId(), "USER", userId, "MALL_API", "ORDER", orderId,
                "ORDER_CANCELLED", before, after);
        OrderRow latest = orderRepository.findOwnedById(orderId, userId).orElseThrow();
        OrderResponse response = toDetailResponse(latest, items);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                "ORDER", orderId);
        return response;
    }

    public boolean cancelExpiredOrder(String orderId, LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-order-timeout")) {
            Boolean result = transactionTemplate.execute(tx -> {
                OrderRow order = orderRepository.findById(orderId).orElse(null);
                if (order == null || !"PENDING_PAYMENT".equals(order.status())) {
                    return false;
                }
                int updated = orderRepository.cancelPendingOrder(orderId, null, "PAYMENT_TIMEOUT", now);
                if (updated != 1) {
                    return false;
                }
                List<OrderItemRow> items = orderRepository.listOrderItems(orderId);
                paymentLifecycleService.timeoutPendingPaymentOnOrderTimeout(order.storeId(), orderId, now);
                List<OrderItemRow> normalItems = items.stream()
                        .filter(item -> item.flashSaleRecordId() == null && item.activityId() == null)
                        .toList();
                List<OrderItemRow> flashItems = items.stream()
                        .filter(item -> item.flashSaleRecordId() != null || item.activityId() != null)
                        .toList();
                if (!normalItems.isEmpty()) {
                    inventoryService.release(order.storeId(), orderId, null, "ORDER_TIMEOUT",
                            normalItems.stream().map(item -> new OrderInventoryService.Line(
                                    item.skuId(), item.quantity())).toList(), now);
                }
                if (!flashItems.isEmpty()) {
                    flashSaleOrderLifecycle.releaseOnCancelOrTimeoutInTx(order, flashItems, "EXPIRED",
                            null, "ORDER_TIMEOUT", now);
                }
                couponCheckoutService.releaseForOrderInTx(order.storeId(), orderId, now);
                writeCancelledOutbox(order, "PAYMENT_TIMEOUT", now, order.version() + 1);
                Map<String, Object> before = new LinkedHashMap<>();
                before.put("status", "PENDING_PAYMENT");
                Map<String, Object> after = new LinkedHashMap<>();
                after.put("status", "CANCELLED");
                after.put("cancel_reason", "PAYMENT_TIMEOUT");
                securityAuditService.recordStore(order.storeId(), "SYSTEM", null, "ORDER_TIMEOUT", "ORDER",
                        orderId, "ORDER_CANCELLED", before, after);
                return true;
            });
            return Boolean.TRUE.equals(result);
        }
    }

    private void writeCancelledOutbox(OrderRow order, String reason, LocalDateTime cancelledAt,
                                      long aggregateVersion) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("order_id", order.id());
        payload.put("cancel_reason", reason);
        payload.put("cancelled_at", cancelledAt.toString());
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "order.cancelled",
                order.storeId(), "ORDER", order.id(), aggregateVersion, payload, null));
    }

    public OrderResponse updateOrderAddress(String userId, String orderId, String addressId) {
        if (!OrderValidation.isUuid(orderId)) {
            throw orderNotFound();
        }
        if (addressId == null || addressId.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "address_id 不能为空",
                    Map.of("field", "address_id"));
        }
        OrderValidation.requireUuid(addressId, "address_id");
        return transactionTemplate.execute(tx -> {
            OrderRow order = orderRepository.findOwnedById(orderId, userId)
                    .orElseThrow(OrderService::orderNotFound);
            if (!"PENDING_PAYMENT".equals(order.status()) && !"PAID".equals(order.status())) {
                throw new ApiException(ErrorCode.ADDRESS_NOT_CHANGEABLE, "当前订单状态不可修改地址",
                        Map.of("status", order.status()));
            }
            AddressRow address = addressRepository.findActiveByIdAndUser(addressId, userId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "地址不存在"));
            AddressSnapshot snapshot = new AddressSnapshot(
                    address.recipient(), address.phone(), address.province(), address.city(),
                    address.district(), address.detail());
            String newJson = toJson(snapshot);
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            int updated = orderRepository.updateAddressSnapshot(orderId, userId, newJson,
                    order.version(), now);
            if (updated != 1) {
                OrderRow latest = orderRepository.findOwnedById(orderId, userId)
                        .orElseThrow(OrderService::orderNotFound);
                if (!"PENDING_PAYMENT".equals(latest.status()) && !"PAID".equals(latest.status())) {
                    throw new ApiException(ErrorCode.ADDRESS_NOT_CHANGEABLE, "当前订单状态不可修改地址",
                            Map.of("status", latest.status()));
                }
                throw new ApiException(ErrorCode.STATE_CONFLICT, "订单已被并发修改");
            }
            Map<String, Object> before = addressAudit(order);
            Map<String, Object> after = addressAudit(snapshot);
            securityAuditService.recordStore(order.storeId(), "USER", userId, "MALL_API", "ORDER",
                    orderId, "ORDER_ADDRESS_UPDATED", before, after);
            OrderRow latest = orderRepository.findOwnedById(orderId, userId).orElseThrow();
            return toDetailResponse(latest, orderRepository.listOrderItems(orderId));
        });
    }

    private Map<String, Object> addressAudit(OrderRow order) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("address_changed", true);
        map.put("address_hash", sha256(order.shippingAddressJson() == null ? "" : order.shippingAddressJson()));
        return map;
    }

    private Map<String, Object> addressAudit(AddressSnapshot snapshot) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("recipient_masked", OrderValidation.maskUsernameOrName(snapshot.recipient()));
        map.put("phone_masked", OrderValidation.maskPhone(snapshot.phone()));
        map.put("city", snapshot.city());
        if (snapshot.district() != null) {
            map.put("district", snapshot.district());
        }
        map.put("detail_length", snapshot.detail() == null ? 0 : snapshot.detail().length());
        return map;
    }

    private OrderResponse toSummaryResponse(OrderRow row) {
        OrderRefundSummaryService.OrderRefundSummary refundSummary =
                orderRefundSummaryService.summarize(row, null, false,
                        LocalDateTime.now(ZoneOffset.UTC));
        return baseResponse(row, null, null, null, null, refundSummary, false);
    }

    private OrderResponse toDetailResponse(OrderRow row, List<OrderItemRow> items) {
        List<OrderItemResponse> itemResponses = items.stream().map(this::toItemResponse).toList();
        List<Object> payments = new ArrayList<>();
        paymentRepository.findByOrderId(row.id()).ifPresent(payment ->
                payments.add(paymentViewMapper.toResponse(payment)));
        List<Object> refunds = new ArrayList<>();
        refunds.addAll(refundRepository.listByOrderId(row.id()).stream()
                .map(refundViewMapper::toResponse).toList());
        List<Object> reviews = new ArrayList<>();
        reviews.addAll(reviewRepository.listByOrderId(row.id()).stream()
                .map(logisticsViewMapper::toReviewResponse).toList());
        OrderRefundSummaryService.OrderRefundSummary refundSummary =
                orderRefundSummaryService.summarize(row, items, true,
                        LocalDateTime.now(ZoneOffset.UTC));
        return baseResponse(row, itemResponses, payments, refunds, reviews, refundSummary, true);
    }

    private OrderResponse baseResponse(OrderRow row, List<OrderItemResponse> items,
                                       List<Object> payments, List<Object> refunds,
                                       List<Object> reviews,
                                       OrderRefundSummaryService.OrderRefundSummary refundSummary,
                                       boolean detail) {
        JsonNode address = null;
        if (detail) {
            address = jsonSupport.readObject(row.shippingAddressJson());
        }
        PaymentRow payment = paymentRepository.findByOrderId(row.id()).orElse(null);
        Object latestPayment = payment == null ? null : paymentViewMapper.toSummary(payment);
        boolean hasActiveRefund = refundQueryRepository.hasActiveRefund(row.id());
        return new OrderResponse(
                row.id(),
                row.storeId(),
                row.userId(),
                row.orderSource(),
                row.status(),
                row.riskLevel(),
                row.totalItemCents(),
                row.discountCents(),
                row.freightCents(),
                row.payableCents(),
                row.refundedCents(),
                row.couponId(),
                row.couponDiscountCents(),
                address,
                row.paymentDeadlineAt(),
                row.paidAt(),
                row.shippedAt(),
                row.deliveredAt(),
                row.completedAt(),
                row.cancelledAt(),
                row.cancelReason(),
                row.version(),
                detail ? items : null,
                detail ? payments : null,
                detail ? refunds : null,
                row.createdAt(),
                row.updatedAt(),
                latestPayment,
                hasActiveRefund,
                refundSummary.refundEligible(),
                refundSummary.refundableCents(),
                detail ? (refundSummary.refundWindowEndsAt() == null
                        ? NullNode.getInstance() : refundSummary.refundWindowEndsAt()) : null,
                detail ? refundSummary.refundableItems() : null,
                detail ? reviews : null);
    }

    private OrderItemResponse toItemResponse(OrderItemRow item) {
        return new OrderItemResponse(
                item.id(),
                item.orderId(),
                item.productId(),
                item.skuId(),
                item.titleSnapshot(),
                jsonSupport.readObject(item.specSnapshotJson()),
                item.unitPriceCents(),
                item.quantity(),
                item.lineAmountCents(),
                item.discountShareCents(),
                item.paidAmountCents(),
                item.activityId(),
                item.flashSaleRecordId());
    }

    private OrderResponse parseStoredResponse(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, OrderResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored order response");
        }
    }

    private String createRequestHash(CheckoutRequest request) {
        Map<String, Object> canonical = new TreeMap<>();
        canonical.put("address_id", request.addressId());
        if (request.cartItemIds() == null) {
            canonical.put("cart_item_ids", null);
        } else {
            canonical.put("cart_item_ids", request.cartItemIds().stream().sorted().toList());
        }
        canonical.put("coupon_id", request.couponId() == null ? "" : request.couponId());
        canonical.put("store_id", request.storeId());
        return sha256(toJson(canonical));
    }

    private String cancelRequestHash(String reason) {
        Map<String, Object> canonical = new TreeMap<>();
        canonical.put("reason", reason);
        return sha256(toJson(canonical));
    }

    private void validateIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
        }
    }

    private static String normalizeCancelReason(String reason) {
        String value = reason == null ? "" : reason.trim();
        if (value.isEmpty()) {
            return "USER_CANCELLED";
        }
        if (value.length() > 255) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "取消原因过长",
                    Map.of("field", "reason"));
        }
        return value;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize order data");
        }
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static ApiException orderNotFound() {
        return new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
    }

    public record OrderResult(OrderResponse order, int httpStatus) {
    }
}
