package com.shopops.order.service;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.order.dto.CheckoutPreviewItem;
import com.shopops.order.dto.CheckoutPreviewResponse;
import com.shopops.order.dto.CheckoutRequest;
import com.shopops.order.repository.AddressRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class CheckoutService {
    private final OrderItemResolver itemResolver;
    private final AddressRepository addressRepository;
    private final OrderConfigService orderConfigService;
    private final OrderAmountCalculator amountCalculator;

    public CheckoutService(OrderItemResolver itemResolver,
                           AddressRepository addressRepository,
                           OrderConfigService orderConfigService,
                           OrderAmountCalculator amountCalculator) {
        this.itemResolver = itemResolver;
        this.addressRepository = addressRepository;
        this.orderConfigService = orderConfigService;
        this.amountCalculator = amountCalculator;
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
        if (request.couponId() != null && !request.couponId().isBlank()) {
            throw couponUnavailable();
        }
        itemResolver.requireBrowsableStore(storeId);
        addressRepository.findActiveByIdAndUser(request.addressId(), userId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "地址不存在"));
        List<OrderItemResolver.ResolvedLine> lines =
                itemResolver.resolve(userId, storeId, request.cartItemIds());
        OrderConfigService.OrderConfig config = orderConfigService.load(storeId);
        OrderAmountCalculator.Amounts amounts = amountCalculator.calculate(
                lines.stream().map(line -> new OrderAmountCalculator.Line(
                        line.unitPriceCents(), line.quantity())).toList(), config);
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
                        0L,
                        line.available(),
                        true,
                        null))
                .toList();
        return new CheckoutPreviewResponse(amounts.totalItemCents(), amounts.discountCents(),
                amounts.freightCents(), amounts.payableCents(), items, null, request.addressId());
    }

    private static ApiException couponUnavailable() {
        return new ApiException(ErrorCode.COUPON_UNAVAILABLE, "T08 暂不支持优惠券，请在 T18 后使用",
                Map.of("field", "coupon_id"));
    }
}
