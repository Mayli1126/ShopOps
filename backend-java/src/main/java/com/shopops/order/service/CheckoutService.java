package com.shopops.order.service;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.order.dto.CheckoutPreviewItem;
import com.shopops.order.dto.CheckoutPreviewResponse;
import com.shopops.order.dto.CheckoutRequest;
import com.shopops.order.repository.AddressRepository;
import com.shopops.promotion.service.CouponCheckoutService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

@Service
public class CheckoutService {
    private final OrderItemResolver itemResolver;
    private final AddressRepository addressRepository;
    private final OrderConfigService orderConfigService;
    private final OrderAmountCalculator amountCalculator;
    private final CouponCheckoutService couponCheckoutService;

    public CheckoutService(OrderItemResolver itemResolver,
                           AddressRepository addressRepository,
                           OrderConfigService orderConfigService,
                           OrderAmountCalculator amountCalculator,
                           CouponCheckoutService couponCheckoutService) {
        this.itemResolver = itemResolver;
        this.addressRepository = addressRepository;
        this.orderConfigService = orderConfigService;
        this.amountCalculator = amountCalculator;
        this.couponCheckoutService = couponCheckoutService;
    }

    public CheckoutPreviewResponse preview(String userId, CheckoutRequest request) {
        if (request.storeId() == null || request.storeId().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "store_id 不能为空",
                    Map.of("field", "store_id"));
        }
        if (request.addressId() == null || request.addressId().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "address_id 不能为空",
                    Map.of("field", "address_id"));
        }
        String storeId = OrderValidation.requireUuid(request.storeId(), "store_id");
        OrderValidation.requireUuid(request.addressId(), "address_id");
        itemResolver.requireBrowsableStore(storeId);
        addressRepository.findActiveByIdAndUser(request.addressId(), userId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "地址不存在"));
        List<OrderItemResolver.ResolvedLine> lines =
                itemResolver.resolve(userId, storeId, request.cartItemIds());
        OrderConfigService.OrderConfig config = orderConfigService.load(storeId);
        OrderAmountCalculator.Amounts amounts = amountCalculator.calculate(
                lines.stream().map(line -> new OrderAmountCalculator.Line(
                        line.unitPriceCents(), line.quantity())).toList(), config);
        CouponCheckoutService.Evaluation evaluation = null;
        long discount = 0L;
        Map<String, Long> shares = Map.of();
        if (request.couponId() != null && !request.couponId().isBlank()) {
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            evaluation = couponCheckoutService.evaluate(userId, storeId,
                    lines.stream().map(line -> new CouponCheckoutService.QuoteLine(
                            line.cartItemId(), line.productId(), line.lineAmountCents(),
                            line.allowCoupon())).toList(), request.couponId(), now);
            discount = evaluation.discountCents();
            shares = couponCheckoutService.allocate(evaluation,
                    lines.stream().map(OrderItemResolver.ResolvedLine::cartItemId).toList());
        }
        long payable = amounts.totalItemCents() - discount + amounts.freightCents();
        if (payable < 0) {
            payable = 0L;
        }
        final Map<String, Long> finalShares = shares;
        List<CheckoutPreviewItem> items = lines.stream()
                .map(line -> new CheckoutPreviewItem(
                        line.cartItemId(),
                        line.productId(),
                        line.skuId(),
                        line.title(),
                        line.specJson(),
                        line.imageUrl(),
                        line.unitPriceCents(),
                        line.quantity(),
                        line.lineAmountCents(),
                        finalShares.getOrDefault(line.cartItemId(), 0L),
                        line.available(),
                        true,
                        null))
                .toList();
        return new CheckoutPreviewResponse(amounts.totalItemCents(), discount,
                amounts.freightCents(), payable, items,
                evaluation == null ? null : evaluation.coupon().id(), request.addressId());
    }
}
