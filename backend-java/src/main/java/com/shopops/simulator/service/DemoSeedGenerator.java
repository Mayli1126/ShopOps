package com.shopops.simulator.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * T19 deterministic fixed-seed demo data generator: 5000 orders / 10000 order items across target
 * DEMO stores plus products/SKUs/inventory/configs/ads/support/anomalies. All ids/timestamps are
 * derived from a fixed seed base so repeated resets are reproducible.
 */
@Component
public class DemoSeedGenerator {
    public static final String SEED_VERSION = "t19-demo-seed-v1";
    public static final LocalDateTime BASE_TIME = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final int TOTAL_ORDERS = 5000;
    private static final int PRODUCTS_PER_STORE = 10;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public DemoSeedGenerator(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                             SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public static String uuid(String seed) {
        return UUID.nameUUIDFromBytes(("t19:" + seed).getBytes(StandardCharsets.UTF_8)).toString();
    }

    public Map<String, Object> seed(List<StoreTarget> stores) {
        Map<String, Object> summary = new LinkedHashMap<>();
        String categoryId = ensureCategory();
        String demoAddress = demoAddressJson();
        int totalOrders = 0;
        int totalItems = 0;
        int totalAdMetrics = 0;
        int totalTickets = 0;
        int totalAnomalies = 0;
        int storeCount = stores.size();
        if (storeCount > 0) {
            for (int si = 0; si < storeCount; si++) {
                StoreTarget target = stores.get(si);
                seedCatalogAndProducts(target, categoryId);
            }
            int base = TOTAL_ORDERS / storeCount;
            int remainder = TOTAL_ORDERS % storeCount;
            for (int si = 0; si < storeCount; si++) {
                StoreTarget target = stores.get(si);
                int count = base + (si < remainder ? 1 : 0);
                List<Object[]> orders = new ArrayList<>(count);
                List<Object[]> items = new ArrayList<>(count * 2);
                for (int i = 0; i < count; i++) {
                    buildOrder(target, i, demoAddress, orders, items);
                }
                batchInsert("INSERT INTO orders (id, store_id, user_id, order_source, status, "
                        + "risk_level, total_item_cents, discount_cents, freight_cents, payable_cents, "
                        + "refunded_cents, coupon_id, coupon_discount_cents, shipping_address_json, "
                        + "payment_deadline_at, paid_at, shipped_at, delivered_at, completed_at, "
                        + "cancelled_at, cancel_reason, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        orders);
                batchInsert("INSERT INTO order_items (id, order_id, store_id, product_id, sku_id, "
                        + "title_snapshot, spec_snapshot_json, unit_price_cents, quantity, "
                        + "line_amount_cents, discount_share_cents, paid_amount_cents, activity_id, "
                        + "flash_sale_record_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, ?)", items);
                totalOrders += count;
                totalItems += count * 2;
                totalAdMetrics += seedAds(target);
                totalTickets += seedSupport(target);
                totalAnomalies += seedAnomalies(target);
            }
        }
        summary.put("seed_version", SEED_VERSION);
        summary.put("stores", storeCount);
        summary.put("orders", totalOrders);
        summary.put("order_items", totalItems);
        summary.put("products", storeCount * PRODUCTS_PER_STORE);
        summary.put("product_skus", storeCount * PRODUCTS_PER_STORE * 2);
        summary.put("ad_metrics_daily", totalAdMetrics);
        summary.put("support_tickets", totalTickets);
        summary.put("anomaly_tickets", totalAnomalies);
        return summary;
    }

    private String ensureCategory() {
        List<String> existing = jdbcTemplate.queryForList(
                "SELECT id FROM categories ORDER BY id ASC LIMIT 1", String.class);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        String id = uuid("category");
        Timestamp ts = Timestamp.valueOf(BASE_TIME);
        jdbcTemplate.update(
                "INSERT INTO categories (id, name, parent_id, sort_no, status, created_at, updated_at) "
                        + "VALUES (?, '演示分类', NULL, 0, 'ACTIVE', ?, ?)",
                id, ts, ts);
        return id;
    }

    private void seedCatalogAndProducts(StoreTarget target, String categoryId) {
        String storeId = target.storeId();
        String ownerId = target.ownerId();
        String shortStore = shortStore(storeId);
        Timestamp ts = Timestamp.valueOf(BASE_TIME);
        List<Object[]> products = new ArrayList<>();
        List<Object[]> skus = new ArrayList<>();
        List<Object[]> inventories = new ArrayList<>();
        for (int p = 0; p < PRODUCTS_PER_STORE; p++) {
            String pid = productId(storeId, p);
            products.add(new Object[]{pid, storeId, "T19-" + shortStore + "-" + p, categoryId,
                    "演示商品 " + p, "演示品牌", "T19 固定种子演示商品", "[\"演示卖点\"]",
                    "[\"https://example.com/demo/p.jpg\"]", "ONLINE", 1, "PASS", null,
                    ownerId, ownerId, 0L, ts, ts});
            for (int s = 0; s < 2; s++) {
                String sid = skuId(storeId, p, s);
                long price = priceCents(p, s);
                skus.add(new Object[]{sid, storeId, pid, "T19-" + shortStore + "-" + p + "-" + s,
                        "{\"color\":\"默认\",\"spec\":\"S" + s + "\"}", price, price / 2,
                        "ACTIVE", 0L, null, ts, ts});
                inventories.add(new Object[]{uuid("inv-" + storeId + "-" + p + "-" + s), storeId,
                        sid, 500L + p * 10L + s * 5L, 0L, 0L, 0L, ts, ts});
            }
        }
        batchInsert("INSERT INTO products (id, store_id, spu_code, category_id, title, brand, "
                + "description, selling_points_json, images_json, status, current_version_no, "
                + "compliance_status, risk_level, created_by, updated_by, version, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", products);
        batchInsert("INSERT INTO product_skus (id, store_id, product_id, sku_code, spec_json, "
                + "price_cents, cost_cents, status, version, deleted_at, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", skus);
        batchInsert("INSERT INTO inventory (id, store_id, sku_id, on_hand, reserved, locked, "
                + "version, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", inventories);
        List<Object[]> configs = new ArrayList<>();
        for (String type : seedCatalog.configJsonByType().keySet()) {
            String json = seedCatalog.configJsonByType().get(type);
            configs.add(new Object[]{uuid("config-" + storeId + "-" + type), storeId, type, json,
                    0L, ownerId, ts, ts});
        }
        batchInsert("INSERT INTO store_configs (id, store_id, config_type, config_json, version, "
                + "updated_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", configs);
        jdbcTemplate.update("UPDATE stores SET seed_version = ?, updated_at = ? WHERE id = ? "
                + "AND store_type = 'DEMO'", SEED_VERSION, ts, storeId);
    }

    private void buildOrder(StoreTarget target, int i, String demoAddress, List<Object[]> orders,
                            List<Object[]> items) {
        String storeId = target.storeId();
        String orderId = uuid("order-" + storeId + "-" + i);
        String userId = uuid("buyer-" + storeId + "-" + (i % 100));
        boolean cancelled = i % 5 == 0;
        int p1 = i % PRODUCTS_PER_STORE;
        int p2 = (i + 3) % PRODUCTS_PER_STORE;
        String product1 = productId(storeId, p1);
        String product2 = productId(storeId, p2);
        String sku1 = skuId(storeId, p1, 0);
        String sku2 = skuId(storeId, p2, 1);
        long unit1 = priceCents(p1, 0);
        long unit2 = priceCents(p2, 1);
        int qty1 = 1 + (i % 2);
        int qty2 = 1 + ((i / 2) % 2);
        long line1 = unit1 * qty1;
        long line2 = unit2 * qty2;
        long total = line1 + line2;
        LocalDateTime created = BASE_TIME.plusMinutes(i);
        LocalDateTime deadline = created.plusMinutes(30);
        Timestamp paidAt = null;
        Timestamp shippedAt = null;
        Timestamp deliveredAt = null;
        Timestamp completedAt = null;
        Timestamp cancelledAt = null;
        String cancelReason = null;
        LocalDateTime updated = created;
        if (!cancelled) {
            LocalDateTime paid = created.plusMinutes(5);
            LocalDateTime shipped = created.plusMinutes(30);
            LocalDateTime delivered = created.plusHours(2);
            LocalDateTime completed = created.plusHours(3);
            paidAt = Timestamp.valueOf(paid);
            shippedAt = Timestamp.valueOf(shipped);
            deliveredAt = Timestamp.valueOf(delivered);
            completedAt = Timestamp.valueOf(completed);
            updated = completed;
        } else {
            LocalDateTime cancelledTime = created.plusMinutes(10);
            cancelledAt = Timestamp.valueOf(cancelledTime);
            cancelReason = "DEMO_CANCELLED";
            updated = cancelledTime;
        }
        orders.add(new Object[]{orderId, storeId, userId, "NORMAL", cancelled ? "CANCELLED"
                : "COMPLETED", "NONE", total, 0L, 0L, total, 0L, null, 0L, demoAddress,
                Timestamp.valueOf(deadline), paidAt, shippedAt, deliveredAt, completedAt,
                cancelledAt, cancelReason, 0L, Timestamp.valueOf(created), Timestamp.valueOf(updated)});
        items.add(new Object[]{uuid("orderitem-" + orderId + "-1"), orderId, storeId, product1,
                sku1, "演示商品 " + p1, "{\"color\":\"默认\",\"spec\":\"S0\"}", unit1, qty1, line1,
                0L, line1, Timestamp.valueOf(created), Timestamp.valueOf(created)});
        items.add(new Object[]{uuid("orderitem-" + orderId + "-2"), orderId, storeId, product2,
                sku2, "演示商品 " + p2, "{\"color\":\"默认\",\"spec\":\"S1\"}", unit2, qty2, line2,
                0L, line2, Timestamp.valueOf(created), Timestamp.valueOf(created)});
    }

    private int seedAds(StoreTarget target) {
        String storeId = target.storeId();
        Timestamp ts = Timestamp.valueOf(BASE_TIME);
        List<Object[]> campaigns = new ArrayList<>();
        List<Object[]> metrics = new ArrayList<>();
        for (int c = 0; c < 3; c++) {
            String campaignId = uuid("adcampaign-" + storeId + "-" + c);
            campaigns.add(new Object[]{campaignId, storeId, productId(storeId, c), "演示广告活动 " + c,
                    "ACTIVE", 500000L, new java.math.BigDecimal("2.0000"),
                    Timestamp.valueOf(BASE_TIME.minusDays(30)), null, null, 0L, ts, ts});
            for (int d = 0; d < 7; d++) {
                java.time.LocalDate statDate = BASE_TIME.toLocalDate().minusDays(6 - d);
                metrics.add(new Object[]{uuid("admetric-" + campaignId + "-" + statDate), storeId,
                        campaignId, java.sql.Date.valueOf(statDate), 5000L + d * 100L, 300L, 30000L,
                        10L, 90000L, null, ts, ts});
            }
        }
        batchInsert("INSERT INTO ad_campaigns (id, store_id, product_id, name, status, budget_cents, "
                + "target_roas, start_at, end_at, approval_id, version, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", campaigns);
        batchInsert("INSERT INTO ad_metrics_daily (id, store_id, campaign_id, stat_date, impressions, "
                + "clicks, spend_cents, conversions, revenue_cents, import_batch_id, created_at, "
                + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", metrics);
        return metrics.size();
    }

    private int seedSupport(StoreTarget target) {
        String storeId = target.storeId();
        Timestamp ts = Timestamp.valueOf(BASE_TIME);
        List<Object[]> tickets = new ArrayList<>();
        List<Object[]> messages = new ArrayList<>();
        String[] intents = {"ORDER_STATUS", "LOGISTICS", "REFUND_RETURN", "PRODUCT_INFO", "COMPLAINT"};
        for (int t = 0; t < 5; t++) {
            String ticketId = uuid("ticket-" + storeId + "-" + t);
            String userId = uuid("buyer-" + storeId + "-" + (t % 20));
            LocalDateTime created = BASE_TIME.plusMinutes(t);
            boolean resolved = t % 2 == 0;
            Timestamp createdTs = Timestamp.valueOf(created);
            Timestamp closedTs = resolved ? Timestamp.valueOf(created.plusHours(1)) : null;
            tickets.add(new Object[]{ticketId, storeId, userId, null, intents[t], t % 2 == 0 ? "P2" : "P3",
                    resolved ? "RESOLVED" : "CLOSED", null, "MALL", null, closedTs, 0L, createdTs, createdTs});
            messages.add(new Object[]{uuid("message-" + ticketId), ticketId, storeId, "USER", userId,
                    "演示客服消息 " + t, null, "SENT", null, createdTs, createdTs, createdTs});
        }
        batchInsert("INSERT INTO support_tickets (id, store_id, user_id, order_id, intent, priority, "
                + "status, assignee_id, channel, last_agent_run_id, closed_at, version, created_at, "
                + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", tickets);
        batchInsert("INSERT INTO support_messages (id, ticket_id, store_id, sender_type, sender_id, "
                + "content, citations_json, status, run_id, sent_at, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", messages);
        return tickets.size();
    }

    private int seedAnomalies(StoreTarget target) {
        String storeId = target.storeId();
        Timestamp ts = Timestamp.valueOf(BASE_TIME);
        List<Object[]> tickets = new ArrayList<>();
        List<Object[]> actions = new ArrayList<>();
        String[] types = {"LATE_SHIPMENT", "LOGISTICS_STALLED", "REFUND_SURGE",
                "STATE_INCONSISTENCY", "PAYMENT_EXCEPTION"};
        for (int a = 0; a < types.length; a++) {
            String ticketId = uuid("anomaly-" + storeId + "-" + a);
            boolean storeScope = "REFUND_SURGE".equals(types[a]);
            String orderId = storeScope ? null : uuid("order-" + storeId + "-" + (a + 1));
            Timestamp detected = Timestamp.valueOf(BASE_TIME.plusDays(a));
            Timestamp closed = Timestamp.valueOf(BASE_TIME.plusDays(a).plusHours(1));
            tickets.add(new Object[]{ticketId, storeId, types[a], storeScope ? "STORE" : "ORDER",
                    storeScope ? storeId : orderId, orderId, a % 2 == 0 ? "HIGH" : "MEDIUM",
                    a % 2 == 0 ? "P1" : "P2", "CLOSED", null,
                    "{\"seed\":true,\"demo\":true,\"anomaly_type\":\"" + types[a] + "\"}",
                    "{\"summary\":\"演示异常处置方案\"}", detected, detected, closed, "DEMO_SEED_CLOSED",
                    0L, detected, closed});
            if (a < 2) {
                actions.add(new Object[]{uuid("action-" + ticketId), ticketId, storeId,
                        a == 0 ? "MANUAL_TAKEOVER" : "EXPEDITE_WAREHOUSE", "{\"demo\":true}", "EXECUTED",
                        null, "{\"ok\":true}", ticketStoreOwner(target), closed, 0L, detected, closed});
            }
        }
        batchInsert("INSERT INTO anomaly_tickets (id, store_id, anomaly_type, scope_type, scope_id, "
                + "order_id, risk_level, priority, status, active_key, evidence_json, plan_json, "
                + "first_detected_at, last_detected_at, closed_at, close_reason, version, created_at, "
                + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                tickets);
        batchInsert("INSERT INTO anomaly_actions (id, ticket_id, store_id, action_type, params_json, "
                + "status, approval_id, result_json, created_by, executed_at, version, created_at, "
                + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", actions);
        return tickets.size();
    }

    private static String ticketStoreOwner(StoreTarget target) {
        return target.ownerId();
    }

    private static String productId(String storeId, int p) {
        return uuid("product-" + storeId + "-" + p);
    }

    private static String skuId(String storeId, int p, int s) {
        return uuid("sku-" + storeId + "-" + p + "-" + s);
    }

    private static long priceCents(int p, int s) {
        return 2000L + p * 500L + s * 100L;
    }

    private static String shortStore(String storeId) {
        return storeId.replace("-", "").substring(0, 8);
    }

    private String demoAddressJson() {
        try {
            Map<String, Object> address = new LinkedHashMap<>();
            address.put("recipient", "演示用户");
            address.put("phone", "00000000000");
            address.put("province", "演示省");
            address.put("city", "演示市");
            address.put("district", "演示区");
            address.put("detail", "演示地址");
            return objectMapper.writeValueAsString(address);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void batchInsert(String sql, List<Object[]> rows) {
        int chunk = 500;
        for (int i = 0; i < rows.size(); i += chunk) {
            List<Object[]> part = rows.subList(i, Math.min(rows.size(), i + chunk));
            jdbcTemplate.batchUpdate(sql, part);
        }
    }

    public record StoreTarget(String storeId, String ownerId) {
    }
}
