package com.shopops.order.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.catalog.support.ProductJsonSupport;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.order.repository.CartRepository;
import com.shopops.order.repository.OrderRows.CartItemJoinRow;
import com.shopops.order.repository.OrderRows.CartRow;
import com.shopops.store.repository.StoreRepository;
import com.shopops.store.repository.StoreRow;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves cart_item_ids (or selected cart items) for checkout preview/order, enforcing store
 * membership of items, ONLINE product, ACTIVE SKU and sufficient available inventory.
 */
@Component
public class OrderItemResolver {
    private final CartRepository cartRepository;
    private final StoreRepository storeRepository;
    private final ProductJsonSupport jsonSupport;

    public OrderItemResolver(CartRepository cartRepository, StoreRepository storeRepository,
                             ProductJsonSupport jsonSupport) {
        this.cartRepository = cartRepository;
        this.storeRepository = storeRepository;
        this.jsonSupport = jsonSupport;
    }

    public StoreRow requireBrowsableStore(String storeId) {
        StoreRow store = storeRepository.findById(storeId)
                .filter(StoreRow::isActive)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "店铺不存在"));
        if (!"DEMO".equals(store.storeType()) && !"REAL".equals(store.storeType())) {
            throw new ApiException(ErrorCode.NOT_FOUND, "店铺不存在");
        }
        return store;
    }

    public List<ResolvedLine> resolve(String userId, String storeId, List<String> cartItemIds) {
        List<CartItemJoinRow> rows;
        if (cartItemIds == null) {
            Optional<CartRow> cart = cartRepository.findCart(userId, storeId);
            if (cart.isEmpty()) {
                throw cartItemInvalid("购物车为空");
            }
            rows = cartRepository.listItemsByCart(cart.get().id()).stream()
                    .filter(CartItemJoinRow::selected)
                    .toList();
            if (rows.isEmpty()) {
                throw cartItemInvalid("未选择购物车商品");
            }
        } else {
            if (cartItemIds.isEmpty()) {
                throw cartItemInvalid("cart_item_ids 不能为空");
            }
            Set<String> unique = new LinkedHashSet<>();
            for (String id : cartItemIds) {
                if (!OrderValidation.isUuid(id)) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "Invalid UUID",
                            Map.of("field", "cart_item_ids"));
                }
                unique.add(id);
            }
            List<CartItemJoinRow> found = cartRepository.findItemsByIdsForUser(
                    userId, new ArrayList<>(unique));
            Map<String, CartItemJoinRow> byId = new LinkedHashMap<>();
            for (CartItemJoinRow row : found) {
                byId.put(row.id(), row);
            }
            if (byId.size() != unique.size()) {
                throw cartItemInvalid("购物车项不存在");
            }
            rows = new ArrayList<>();
            for (String id : unique) {
                CartItemJoinRow row = byId.get(id);
                if (!storeId.equals(row.storeId())) {
                    throw new ApiException(ErrorCode.MIXED_STORE_CART, "购物车项不属于指定店铺",
                            Map.of("store_id", storeId, "cart_item_id", id));
                }
                rows.add(row);
            }
        }
        List<ResolvedLine> result = new ArrayList<>();
        for (CartItemJoinRow row : rows) {
            if (!storeId.equals(row.storeId())) {
                throw new ApiException(ErrorCode.MIXED_STORE_CART, "购物车项不属于指定店铺",
                        Map.of("store_id", storeId, "cart_item_id", row.id()));
            }
            if (row.productId() == null || row.productDeletedAt() != null
                    || !"ONLINE".equals(row.productStatus())) {
                throw new ApiException(ErrorCode.PRODUCT_NOT_ONLINE, "商品未上架",
                        Map.of("product_id", row.productId() == null ? "" : row.productId()));
            }
            if (row.skuStatus() == null || row.skuDeletedAt() != null
                    || !"ACTIVE".equals(row.skuStatus())) {
                throw cartItemInvalid("SKU 不可用");
            }
            long available = OrderValidation.available(row.onHand(), row.reserved(), row.locked());
            if (available < row.quantity()) {
                throw new ApiException(ErrorCode.INVENTORY_INSUFFICIENT, "可用库存不足",
                        Map.of("sku_id", row.skuId(), "available", available,
                                "requested", row.quantity()));
            }
            if (row.unitPriceCents() == null) {
                throw cartItemInvalid("SKU 价格缺失");
            }
            JsonNode specJson = jsonSupport.readObject(row.specJson());
            result.add(new ResolvedLine(
                    row.id(),
                    row.productId(),
                    row.skuId(),
                    row.title(),
                    specJson,
                    row.specJson(),
                    OrderValidation.firstImageUrl(jsonSupport, row.imagesJson()),
                    row.unitPriceCents(),
                    row.quantity(),
                    row.unitPriceCents() * row.quantity(),
                    available,
                    row.productStatus()));
        }
        return result;
    }

    private static ApiException cartItemInvalid(String message) {
        return new ApiException(ErrorCode.CART_ITEM_INVALID, message, Map.of());
    }

    public record ResolvedLine(String cartItemId, String productId, String skuId, String title,
                               JsonNode specJson, String rawSpecJson, String imageUrl,
                               long unitPriceCents, int quantity, long lineAmountCents,
                               long available, String productStatus) {
    }
}
