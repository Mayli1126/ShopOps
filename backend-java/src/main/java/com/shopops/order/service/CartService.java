package com.shopops.order.service;

import com.shopops.catalog.support.ProductJsonSupport;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.order.dto.CartAddRequest;
import com.shopops.order.dto.CartItemResponse;
import com.shopops.order.dto.CartResponse;
import com.shopops.order.dto.CartUpdateRequest;
import com.shopops.order.repository.CartRepository;
import com.shopops.order.repository.OrderRows.CartItemJoinRow;
import com.shopops.order.repository.OrderRows.CartRow;
import com.shopops.order.repository.OrderRows.SkuLookupRow;
import com.shopops.order.repository.UserLockRepository;
import com.shopops.store.dto.OperationAcceptedResponse;
import com.shopops.store.repository.StoreRepository;
import com.shopops.store.repository.StoreRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class CartService {
    private final CartRepository cartRepository;
    private final UserLockRepository userLockRepository;
    private final StoreRepository storeRepository;
    private final ProductJsonSupport jsonSupport;
    private final SecurityAuditService securityAuditService;
    private final TransactionTemplate transactionTemplate;

    public CartService(CartRepository cartRepository,
                       UserLockRepository userLockRepository,
                       StoreRepository storeRepository,
                       ProductJsonSupport jsonSupport,
                       SecurityAuditService securityAuditService,
                       PlatformTransactionManager transactionManager) {
        this.cartRepository = cartRepository;
        this.userLockRepository = userLockRepository;
        this.storeRepository = storeRepository;
        this.jsonSupport = jsonSupport;
        this.securityAuditService = securityAuditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public CartResponse getCart(String userId, String storeId) {
        OrderValidation.requireUuid(storeId, "store_id");
        requireBrowsableStore(storeId);
        Optional<CartRow> cart = cartRepository.findCart(userId, storeId);
        if (cart.isEmpty()) {
            return new CartResponse(null, storeId, userId, List.of(), 0L, 0L, 0);
        }
        List<CartItemResponse> items = cartRepository.listItemsByCart(cart.get().id()).stream()
                .map(this::toItemResponse)
                .toList();
        long total = 0L;
        long selectedAmount = 0L;
        int itemCount = 0;
        for (CartItemResponse item : items) {
            if (item.valid()) {
                long line = item.lineAmountCents() == null ? 0L : item.lineAmountCents();
                total += line;
                if (item.selected()) {
                    selectedAmount += line;
                }
                itemCount += item.quantity();
            }
        }
        return new CartResponse(cart.get().id(), storeId, userId, items, total, selectedAmount, itemCount);
    }

    public CartItemResponse addItem(String userId, CartAddRequest request) {
        String storeId = OrderValidation.requireUuid(request.storeId(), "store_id");
        String skuId = OrderValidation.requireUuid(request.skuId(), "sku_id");
        if (request.quantity() == null || request.quantity() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "quantity 必须大于 0",
                    Map.of("field", "quantity"));
        }
        requireBrowsableStore(storeId);
        return transactionTemplate.execute(status -> {
            userLockRepository.lockUser(userId);
            SkuLookupRow sku = cartRepository.findSkuLookup(skuId)
                    .orElseThrow(() -> new ApiException(ErrorCode.CART_ITEM_INVALID, "SKU 不存在",
                            Map.of("field", "sku_id")));
            if (!storeId.equals(sku.storeId())) {
                throw new ApiException(ErrorCode.MIXED_STORE_CART, "SKU 不属于指定店铺",
                        Map.of("store_id", storeId, "sku_id", skuId));
            }
            validateOrderableSku(sku);
            CartRow cart = cartRepository.findCart(userId, storeId).orElse(null);
            if (cart == null) {
                String cartId = UuidV7.nextString();
                LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
                cartRepository.insertCart(cartId, userId, storeId, now);
                cart = new CartRow(cartId, storeId, userId, now);
            }
            Optional<CartItemJoinRow> existing = cartRepository.findItemByCartAndSku(cart.id(), skuId);
            int newQuantity = request.quantity() + existing.map(CartItemJoinRow::quantity).orElse(0);
            long available = OrderValidation.available(sku.onHand(), sku.reserved(), sku.locked());
            if (newQuantity > available) {
                throw new ApiException(ErrorCode.INVENTORY_INSUFFICIENT, "可用库存不足",
                        Map.of("sku_id", skuId, "available", available, "requested", newQuantity));
            }
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            String itemId;
            if (existing.isPresent()) {
                itemId = existing.get().id();
                cartRepository.updateItem(itemId, newQuantity, existing.get().selected(), now);
            } else {
                itemId = UuidV7.nextString();
                cartRepository.insertItem(itemId, cart.id(), storeId, skuId, newQuantity, true, now);
            }
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("cart_id", cart.id());
            after.put("sku_id", skuId);
            after.put("quantity", newQuantity);
            securityAuditService.recordGlobal("CART_ITEM_ADDED", "USER", userId, "CART", itemId,
                    null, after);
            return toItemResponse(cartRepository.findItemByIdAndUser(itemId, userId).orElseThrow());
        });
    }

    public CartItemResponse updateItem(String userId, String itemId, CartUpdateRequest request) {
        if (!OrderValidation.isUuid(itemId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "购物车项不存在");
        }
        if (request.quantity() != null && request.quantity() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "quantity 必须大于 0",
                    Map.of("field", "quantity"));
        }
        return transactionTemplate.execute(status -> {
            userLockRepository.lockUser(userId);
            CartItemJoinRow current = cartRepository.findItemByIdAndUser(itemId, userId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "购物车项不存在"));
            int newQuantity = request.quantity() == null ? current.quantity() : request.quantity();
            boolean newSelected = request.selected() == null ? current.selected() : request.selected();
            if (request.quantity() != null) {
                SkuLookupRow sku = cartRepository.findSkuLookup(current.skuId())
                        .orElseThrow(() -> cartItemInvalid("SKU 不存在"));
                if (!current.storeId().equals(sku.storeId())) {
                    throw cartItemInvalid("SKU 不属于当前店铺");
                }
                if (sku.productTitle() == null || sku.productDeletedAt() != null
                        || !"ONLINE".equals(sku.productStatus())
                        || sku.skuDeletedAt() != null || !"ACTIVE".equals(sku.skuStatus())) {
                    throw cartItemInvalid("SKU 不可用");
                }
                long available = OrderValidation.available(sku.onHand(), sku.reserved(), sku.locked());
                if (newQuantity > available) {
                    throw cartItemInvalid("可用库存不足");
                }
            }
            boolean changed = request.quantity() != null || request.selected() != null;
            if (changed) {
                LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
                cartRepository.updateItem(itemId, newQuantity, newSelected, now);
                Map<String, Object> before = new LinkedHashMap<>();
                before.put("quantity", current.quantity());
                before.put("selected", current.selected());
                Map<String, Object> after = new LinkedHashMap<>();
                after.put("quantity", newQuantity);
                after.put("selected", newSelected);
                securityAuditService.recordGlobal("CART_ITEM_UPDATED", "USER", userId, "CART", itemId,
                        before, after);
            }
            return toItemResponse(cartRepository.findItemByIdAndUser(itemId, userId).orElseThrow());
        });
    }

    public OperationAcceptedResponse deleteItem(String userId, String itemId) {
        if (!OrderValidation.isUuid(itemId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "购物车项不存在");
        }
        return transactionTemplate.execute(status -> {
            userLockRepository.lockUser(userId);
            CartItemJoinRow current = cartRepository.findItemByIdAndUser(itemId, userId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "购物车项不存在"));
            cartRepository.deleteItem(itemId);
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("sku_id", current.skuId());
            before.put("quantity", current.quantity());
            securityAuditService.recordGlobal("CART_ITEM_REMOVED", "USER", userId, "CART", itemId,
                    before, null);
            return new OperationAcceptedResponse(itemId, "DELETED");
        });
    }

    public SkuLookupRow validateOrderableSku(SkuLookupRow sku) {
        requireProductOnline(sku);
        requireSkuActive(sku);
        return sku;
    }

    public static void requireProductOnline(SkuLookupRow sku) {
        if (sku.productTitle() == null || sku.productDeletedAt() != null
                || !"ONLINE".equals(sku.productStatus())) {
            throw new ApiException(ErrorCode.PRODUCT_NOT_ONLINE, "商品未上架",
                    Map.of("product_id", sku.productId() == null ? "" : sku.productId()));
        }
    }

    public static void requireSkuActive(SkuLookupRow sku) {
        if (sku.skuDeletedAt() != null || !"ACTIVE".equals(sku.skuStatus())) {
            throw cartItemInvalid("SKU 不可用");
        }
    }

    private StoreRow requireBrowsableStore(String storeId) {
        StoreRow store = storeRepository.findById(storeId)
                .filter(StoreRow::isActive)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "店铺不存在"));
        if (!"DEMO".equals(store.storeType()) && !"REAL".equals(store.storeType())) {
            throw new ApiException(ErrorCode.NOT_FOUND, "店铺不存在");
        }
        return store;
    }

    public CartItemResponse toItemResponse(CartItemJoinRow row) {
        String invalidReason = null;
        long available = OrderValidation.available(row.onHand(), row.reserved(), row.locked());
        if (row.productId() == null || row.productDeletedAt() != null
                || !"ONLINE".equals(row.productStatus())) {
            invalidReason = OrderValidation.INVALID_REASON_PRODUCT_NOT_ONLINE;
        } else if (row.skuStatus() == null || row.skuDeletedAt() != null
                || !"ACTIVE".equals(row.skuStatus())) {
            invalidReason = OrderValidation.INVALID_REASON_SKU_DISABLED;
        } else if (available < row.quantity()) {
            invalidReason = OrderValidation.INVALID_REASON_INVENTORY_INSUFFICIENT;
        }
        boolean valid = invalidReason == null;
        Long lineAmount = row.unitPriceCents() == null
                ? null : row.unitPriceCents() * row.quantity();
        return new CartItemResponse(
                row.id(),
                row.cartId(),
                row.storeId(),
                row.skuId(),
                row.quantity(),
                row.selected(),
                valid,
                invalidReason,
                row.productId(),
                row.title(),
                jsonSupport.readObject(row.specJson()),
                OrderValidation.firstImageUrl(jsonSupport, row.imagesJson()),
                row.unitPriceCents(),
                lineAmount,
                available,
                row.productStatus());
    }

    public static List<String> orderedItemIds(List<CartItemJoinRow> rows) {
        List<String> ids = new ArrayList<>();
        for (CartItemJoinRow row : rows) {
            ids.add(row.id());
        }
        return ids;
    }

    private static ApiException cartItemInvalid(String message) {
        return new ApiException(ErrorCode.CART_ITEM_INVALID, message, Map.of());
    }
}
