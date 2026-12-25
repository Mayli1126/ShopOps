package com.shopops.support;

import com.shopops.common.id.UuidV7;
import com.shopops.common.security.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/** Shared T08 setup/cleanup helpers: direct consumers/JWT, stores, products, addresses, carts. */
public abstract class OrderTestBase extends AuthTestBase {
    @Autowired
    protected JwtService jwtService;

    protected CatalogFixtureSupport fixture;
    protected final List<String> createdStoreIds = new ArrayList<>();
    protected final List<String> createdUserIds = new ArrayList<>();

    @BeforeEach
    void setUpOrderFixture() {
        fixture = new CatalogFixtureSupport(jdbcTemplate);
    }

    @AfterEach
    void cleanOrderFixture() {
        for (String storeId : createdStoreIds) {
            jdbcTemplate.update("DELETE FROM notifications WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM return_orders WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM refund_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM product_reviews WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM logistics_events WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM logistics WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM refunds WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM payments WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM anomaly_tickets WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM order_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM orders WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM inventory_logs WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM outbox_events WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store_configs WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store_members WHERE store_id = ?", storeId);
        }
        for (String userId : createdUserIds) {
            jdbcTemplate.update("DELETE ci FROM cart_items ci JOIN carts c ON c.id = ci.cart_id "
                    + "WHERE c.user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM carts WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM user_addresses WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM auth_sessions WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        jdbcTemplate.update("DELETE FROM idempotency_records");
        jdbcTemplate.update("DELETE FROM processed_events");
        jdbcTemplate.update("DELETE FROM audit_logs");
        if (fixture != null) {
            fixture.cleanup();
        }
        createdStoreIds.clear();
        createdUserIds.clear();
    }

    protected TestUser newUser(String prefix) {
        String id = UuidV7.nextString();
        String username = TestHttpSupport.uniqueUsername(prefix);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO users (id, username, password_hash, nickname, status, platform_role, "
                        + "created_at, updated_at) VALUES (?, ?, 'direct-test-hash', ?, 'ACTIVE', 'NONE', ?, ?)",
                id, username, prefix, Timestamp.valueOf(now), Timestamp.valueOf(now));
        createdUserIds.add(id);
        return new TestUser(id, jwtService.issueAccessToken(id, "NONE"));
    }

    protected String newStore(String name, String storeType) {
        String id = UuidV7.nextString();
        fixture.createStore(id, name, storeType, "ACTIVE", null,
                LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        createdStoreIds.add(id);
        return id;
    }

    protected String newStore(String name) {
        return newStore(name, "DEMO");
    }

    protected String newCategory(String name) {
        return fixture.createCategory(UuidV7.nextString(), name, null, 500, "ACTIVE");
    }

    protected ProductSku newOnlineProduct(String storeId, String categoryId, String title,
                                          long priceCents, long onHand) {
        String suffix = java.util.UUID.randomUUID().toString();
        String productId = fixture.createProduct(UuidV7.nextString(), storeId, categoryId,
                "SPU-" + suffix, title, "TestBrand", "test description",
                "ONLINE", null, LocalDateTime.now(ZoneOffset.UTC).minusMinutes(5));
        String skuId = fixture.createSku(UuidV7.nextString(), storeId, productId,
                "SKU-" + suffix, "{\"color\":\"default\"}",
                priceCents, Math.max(1L, priceCents / 2), "ACTIVE",
                LocalDateTime.now(ZoneOffset.UTC).minusMinutes(5));
        fixture.createInventory(skuId, storeId, onHand, 0L, 0L);
        return new ProductSku(productId, skuId);
    }

    protected String insertAddress(String userId, String recipient, String phone, String detail) {
        String id = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO user_addresses (id, user_id, recipient, phone, province, city, district, "
                        + "detail, is_default, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, '省', '市', '区', ?, TRUE, ?, ?)",
                id, userId, recipient, phone, detail, Timestamp.valueOf(now), Timestamp.valueOf(now));
        return id;
    }

    protected String addCartItemDirect(String userId, String storeId, String skuId, int quantity) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String cartId = jdbcTemplate.query(
                        "SELECT id FROM carts WHERE user_id = ? AND store_id = ?",
                        (rs, rowNum) -> rs.getString("id"), userId, storeId)
                .stream().findFirst().orElse(null);
        if (cartId == null) {
            cartId = UuidV7.nextString();
            jdbcTemplate.update(
                    "INSERT INTO carts (id, store_id, user_id, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?)",
                    cartId, storeId, userId, Timestamp.valueOf(now), Timestamp.valueOf(now));
        }
        String itemId = UuidV7.nextString();
        jdbcTemplate.update(
                "INSERT INTO cart_items (id, cart_id, store_id, sku_id, quantity, selected, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, TRUE, ?, ?)",
                itemId, cartId, storeId, skuId, quantity, Timestamp.valueOf(now), Timestamp.valueOf(now));
        return itemId;
    }

    protected void setOrderConfig(String storeId, int timeoutMinutes, int freightFlat,
                                  int freeShippingThreshold) {
        String json = "{\"payment_timeout_minutes\":" + timeoutMinutes
                + ",\"freight_flat_cents\":" + freightFlat
                + ",\"free_shipping_threshold_cents\":" + freeShippingThreshold + "}";
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO store_configs (id, store_id, config_type, config_json, version, updated_by, "
                        + "created_at, updated_at) VALUES (?, ?, 'ORDER', ?, 0, NULL, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE config_json = VALUES(config_json), updated_at = VALUES(updated_at)",
                UuidV7.nextString(), storeId, json, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    protected record TestUser(String id, String token) {
    }

    protected record ProductSku(String productId, String skuId) {
    }
}
