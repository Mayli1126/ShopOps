package com.shopops.simulator.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.config.AuthProperties;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.trace.TraceContextHolder;
import com.shopops.simulator.dto.OperationAcceptedResponse;
import com.shopops.simulator.dto.SimulatorInjectRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** T19 deterministic anomaly injection without faking PAID/REFUNDED states. */
@Service
public class SimulatorInjectService {
    public static final Set<String> TYPES = Set.of("LOW_STOCK", "OUT_OF_STOCK",
            "STOCK_INCONSISTENT", "PAYMENT_TIMEOUT", "LOGISTICS_STALL",
            "AD_SPEND_SPIKE_NO_CONVERSION", "REFUND_SURGE", "SUPPORT_COMPLAINT_BURST",
            "STATE_INCONSISTENT");
    private static final Set<String> INJECT_ENVS = Set.of("dev", "test", "demo", "eval");
    private static final String SOURCE = "SIMULATOR";

    private final AuthProperties authProperties;
    private final boolean simulatorEnabled;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SecurityAuditService securityAuditService;
    private final TransactionTemplate transactionTemplate;

    public SimulatorInjectService(AuthProperties authProperties,
                                  @Value("${shopops.simulator.enabled:true}") boolean simulatorEnabled,
                                  JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                  SecurityAuditService securityAuditService,
                                  PlatformTransactionManager transactionManager) {
        this.authProperties = authProperties;
        this.simulatorEnabled = simulatorEnabled;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.securityAuditService = securityAuditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public OperationAcceptedResponse inject(String userId, SimulatorInjectRequest request) {
        if (!simulatorEnabled) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "模拟器未启用");
        }
        SimulatorResetService.requireEnv(authProperties, INJECT_ENVS,
                "当前环境不允许异常注入");
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String storeId = OpsSupport.requireUuid(request.storeId(), "store_id");
        String type = request.type() == null ? null : request.type().trim();
        if (type == null || !TYPES.contains(type)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "type 不合法",
                    Map.of("field", "type", "allowed", String.join(",", TYPES)));
        }
        List<Map<String, Object>> storeRows = jdbcTemplate.queryForList(
                "SELECT id, owner_id, store_type, deleted_at FROM stores WHERE id = ?", storeId);
        if (storeRows.isEmpty() || storeRows.get(0).get("deleted_at") != null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "店铺不存在");
        }
        String storeType = String.valueOf(storeRows.get(0).get("store_type"));
        if (!"DEMO".equals(storeType) && !"EVAL".equals(storeType)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "仅 DEMO/EVAL 店铺允许异常注入",
                    Map.of("store_type", storeType));
        }
        String ownerId = String.valueOf(storeRows.get(0).get("owner_id"));
        Map<String, Object> params = request.params() == null ? Map.of() : request.params();
        String operationId = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        Map<String, Object> summary = transactionTemplate.execute(tx ->
                injectInTx(storeId, ownerId, type, params, operationId, now));
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("operation_id", operationId);
        auditAfter.put("store_id", storeId);
        auditAfter.put("type", type);
        if (summary != null) {
            auditAfter.putAll(summary);
        }
        securityAuditService.recordStore(storeId, "USER", userId, SOURCE, "SIMULATOR_INJECT",
                operationId, "SIMULATOR_INJECTED", null, auditAfter);
        return new OperationAcceptedResponse(operationId, "ACCEPTED",
                TraceContextHolder.currentOrGenerated().traceId());
    }

    private Map<String, Object> injectInTx(String storeId, String ownerId, String type,
                                           Map<String, Object> params, String operationId,
                                           LocalDateTime now) {
        return switch (type) {
            case "LOW_STOCK" -> injectStock(storeId, ownerId, "LOW_STOCK", params, operationId,
                    now, 5L, 0L, 0L, 5L, 0L, 0L);
            case "OUT_OF_STOCK" -> injectStock(storeId, ownerId, "OUT_OF_STOCK", params,
                    operationId, now, 0L, 0L, 0L, 0L, 0L, 0L);
            case "STOCK_INCONSISTENT" -> injectStock(storeId, ownerId, "STOCK_INCONSISTENT",
                    params, operationId, now, 15L, 0L, 0L, 20L, 0L, 0L);
            case "PAYMENT_TIMEOUT" -> injectPaymentTimeout(storeId, ownerId, params, operationId,
                    now);
            case "LOGISTICS_STALL" -> injectLogisticsStall(storeId, ownerId, params, operationId,
                    now);
            case "AD_SPEND_SPIKE_NO_CONVERSION" -> injectAdSpike(storeId, ownerId, params,
                    operationId, now);
            case "REFUND_SURGE" -> injectRefundSurge(storeId, ownerId, params, operationId, now);
            case "SUPPORT_COMPLAINT_BURST" -> injectSupportBurst(storeId, ownerId, params,
                    operationId, now);
            case "STATE_INCONSISTENT" -> injectStateInconsistent(storeId, ownerId, params,
                    operationId, now);
            default -> throw new ApiException(ErrorCode.VALIDATION_ERROR, "type 不合法");
        };
    }

    private Map<String, Object> injectStock(String storeId, String ownerId, String typeKey,
                                            Map<String, Object> params, String operationId,
                                            LocalDateTime now, long onHand, long reserved,
                                            long locked, long logOnHand, long logReserved,
                                            long logLocked) {
        FixtureSku sku = ensureFixtureSku(storeId, ownerId, typeKey, paramUuid(params, "sku_id"));
        List<Map<String, Object>> invRows = jdbcTemplate.queryForList(
                "SELECT id, on_hand, reserved, locked FROM inventory WHERE store_id = ? AND sku_id = ?",
                storeId, sku.skuId());
        long oldOnHand = 0L;
        long oldReserved = 0L;
        long oldLocked = 0L;
        if (invRows.isEmpty()) {
            jdbcTemplate.update("INSERT INTO inventory (id, store_id, sku_id, on_hand, reserved, "
                            + "locked, version, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?)",
                    DemoSeedGenerator.uuid("inject-inv-" + storeId + "-" + typeKey), storeId,
                    sku.skuId(), onHand, reserved, locked, ts(now), ts(now));
        } else {
            Map<String, Object> inv = invRows.get(0);
            oldOnHand = num(inv.get("on_hand"));
            oldReserved = num(inv.get("reserved"));
            oldLocked = num(inv.get("locked"));
            jdbcTemplate.update("UPDATE inventory SET on_hand = ?, reserved = ?, locked = ?, "
                            + "version = version + 1, updated_at = ? WHERE store_id = ? AND sku_id = ?",
                    onHand, reserved, locked, ts(now), storeId, sku.skuId());
        }
        jdbcTemplate.update("DELETE FROM inventory_logs WHERE store_id = ? AND sku_id = ?",
                storeId, sku.skuId());
        String before = "{\"on_hand\":" + oldOnHand + ",\"reserved\":" + oldReserved
                + ",\"locked\":" + oldLocked + "}";
        String after = "{\"on_hand\":" + logOnHand + ",\"reserved\":" + logReserved
                + ",\"locked\":" + logLocked + "}";
        jdbcTemplate.update(
                "INSERT INTO inventory_logs (id, store_id, sku_id, change_type, delta_on_hand, "
                        + "delta_reserved, delta_locked, before_json, after_json, biz_type, biz_id, "
                        + "operator_id, source, trace_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'ADJUSTMENT', ?, ?, ?, ?, ?, 'SIMULATOR_INJECT', ?, "
                        + "NULL, ?, NULL, ?, ?)",
                UuidV7.nextString(), storeId, sku.skuId(), onHand - oldOnHand,
                reserved - oldReserved, locked - oldLocked, before, after, operationId, SOURCE,
                ts(now), ts(now));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sku_id", sku.skuId());
        result.put("product_id", sku.productId());
        result.put("inventory", Map.of("on_hand", onHand, "reserved", reserved, "locked", locked,
                "available", onHand - reserved - locked));
        return result;
    }

    private Map<String, Object> injectPaymentTimeout(String storeId, String ownerId,
                                                     Map<String, Object> params,
                                                     String operationId, LocalDateTime now) {
        String orderId = DemoSeedGenerator.uuid("inject-order-" + storeId + "-PAYMENT_TIMEOUT");
        String buyerId = DemoSeedGenerator.uuid("inject-buyer-" + storeId);
        jdbcTemplate.update("DELETE FROM payments WHERE order_id = ?", orderId);
        jdbcTemplate.update("DELETE FROM order_items WHERE order_id = ?", orderId);
        jdbcTemplate.update("DELETE FROM orders WHERE id = ?", orderId);
        LocalDateTime created = now.minusHours(2);
        LocalDateTime deadline = now.minusHours(1);
        insertOrder(orderId, storeId, buyerId, "PENDING_PAYMENT", created, deadline, null, null,
                null, null, null, null, 0L, 0L, 0L, 0L, now);
        jdbcTemplate.update(
                "INSERT INTO payments (id, order_id, store_id, user_id, amount_cents, attempt_no, "
                        + "status, channel, idempotency_key, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 0, 1, 'TIMEOUT', 'MOCK', ?, ?, ?)",
                DemoSeedGenerator.uuid("inject-payment-" + storeId + "-PAYMENT_TIMEOUT"), orderId,
                storeId, buyerId, "sim-pay-" + operationId, ts(created), ts(now));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", orderId);
        result.put("payment_deadline_at", OpsSupport.instant(deadline));
        result.put("payment_status", "TIMEOUT");
        return result;
    }

    private Map<String, Object> injectLogisticsStall(String storeId, String ownerId,
                                                     Map<String, Object> params,
                                                     String operationId, LocalDateTime now) {
        String orderId = DemoSeedGenerator.uuid("inject-order-" + storeId + "-LOGISTICS_STALL");
        String buyerId = DemoSeedGenerator.uuid("inject-buyer-" + storeId);
        cleanupOrder(orderId);
        LocalDateTime created = now.minusHours(120);
        LocalDateTime shippedAt = now.minusHours(110);
        insertOrder(orderId, storeId, buyerId, "SHIPPED", created, created.plusHours(24),
                null, shippedAt, null, null, null, null, 0L, 0L, 0L, 0L, now);
        String logisticsId = DemoSeedGenerator.uuid("inject-logistics-" + storeId
                + "-LOGISTICS_STALL");
        String trackingNo = "SIM-" + shortStore(storeId) + "-LS";
        jdbcTemplate.update(
                "INSERT INTO logistics (id, store_id, order_id, shipment_type, tracking_no, carrier, "
                        + "status, shipped_at, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'ORIGINAL', ?, 'SIMULATOR', 'IN_TRANSIT', ?, 0, ?, ?)",
                logisticsId, storeId, orderId, trackingNo, ts(shippedAt), ts(created), ts(now));
        jdbcTemplate.update(
                "INSERT INTO logistics_events (id, store_id, logistics_id, event_code, description, "
                        + "event_time, external_event_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'PICKED_UP', '模拟物流停滞', ?, ?, ?, ?)",
                DemoSeedGenerator.uuid("inject-log-event-" + storeId + "-LOGISTICS_STALL"),
                storeId, logisticsId, ts(shippedAt), "sim-log-" + logisticsId, ts(created), ts(now));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", orderId);
        result.put("logistics_id", logisticsId);
        result.put("tracking_no", trackingNo);
        result.put("shipped_at", OpsSupport.instant(shippedAt));
        return result;
    }

    private Map<String, Object> injectAdSpike(String storeId, String ownerId,
                                              Map<String, Object> params, String operationId,
                                              LocalDateTime now) {
        String productId = paramUuid(params, "product_id");
        if (productId != null) {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM products WHERE id = ? AND store_id = ? AND deleted_at IS NULL",
                    Integer.class, productId, storeId);
            if (count == null || count == 0) {
                throw new ApiException(ErrorCode.NOT_FOUND, "product_id 不存在或不属于当前店铺",
                        Map.of("field", "params.product_id"));
            }
        } else {
            FixtureSku fixture = ensureFixtureSku(storeId, ownerId,
                    "AD_SPEND_SPIKE_NO_CONVERSION", null);
            productId = fixture.productId();
        }
        String campaignId = DemoSeedGenerator.uuid("inject-ad-campaign-" + storeId);
        jdbcTemplate.update("DELETE FROM ad_anomaly_findings WHERE campaign_id = ?", campaignId);
        jdbcTemplate.update("DELETE FROM ad_metrics_daily WHERE campaign_id = ?", campaignId);
        jdbcTemplate.update("DELETE FROM ad_campaigns WHERE id = ?", campaignId);
        jdbcTemplate.update(
                "INSERT INTO ad_campaigns (id, store_id, product_id, name, status, budget_cents, "
                        + "target_roas, start_at, end_at, approval_id, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, '注入高花费无转化活动', 'ACTIVE', 500000, 2.0000, ?, NULL, "
                        + "NULL, 0, ?, ?)",
                campaignId, storeId, productId, ts(now.minusDays(10)), ts(now), ts(now));
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        for (int d = 2; d >= 0; d--) {
            LocalDate date = today.minusDays(d);
            jdbcTemplate.update(
                    "INSERT INTO ad_metrics_daily (id, store_id, campaign_id, stat_date, impressions, "
                            + "clicks, spend_cents, conversions, revenue_cents, import_batch_id, "
                            + "created_at, updated_at) VALUES (?, ?, ?, ?, 10000, 100, 60000, 0, 0, "
                            + "NULL, ?, ?)",
                    DemoSeedGenerator.uuid("inject-ad-metric-" + storeId + "-" + date), storeId,
                    campaignId, java.sql.Date.valueOf(date), ts(now), ts(now));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("campaign_id", campaignId);
        result.put("product_id", productId);
        result.put("spend_cents", 180000L);
        result.put("conversions", 0);
        return result;
    }

    private Map<String, Object> injectRefundSurge(String storeId, String ownerId,
                                                  Map<String, Object> params,
                                                  String operationId, LocalDateTime now) {
        int count = countParam(params, 10);
        String buyerId = DemoSeedGenerator.uuid("inject-buyer-" + storeId);
        jdbcTemplate.update("DELETE FROM refunds WHERE store_id = ? AND idempotency_key LIKE 'sim-refund-%'",
                storeId);
        List<String> orderIds = new ArrayList<>();
        LocalDateTime created = now.minusHours(1);
        LocalDateTime cancelled = now.minusMinutes(30);
        for (int i = 0; i < count; i++) {
            String orderId = DemoSeedGenerator.uuid("inject-refund-order-" + storeId + "-" + i);
            cleanupOrder(orderId);
            insertOrder(orderId, storeId, buyerId, "CANCELLED", created, created.plusMinutes(30),
                    null, null, null, null, cancelled, "SIM_REFUND_SURGE", 0L,
                    0L, 0L, 0L, now);
            orderIds.add(orderId);
            jdbcTemplate.update(
                    "INSERT INTO refunds (id, order_id, store_id, refund_type, status, reason_code, "
                            + "reason_text, amount_cents, item_refund_cents, freight_refund_cents, "
                            + "approval_id, requester_user_id, idempotency_key, version, created_at, "
                            + "updated_at) VALUES (?, ?, ?, 'REFUND_ONLY', 'PENDING_APPROVAL', 'OTHER', "
                            + "'模拟退款激增', 0, 0, 0, ?, ?, ?, 0, ?, ?)",
                    DemoSeedGenerator.uuid("inject-refund-" + storeId + "-" + i), orderId, storeId,
                    DemoSeedGenerator.uuid("inject-refund-approval-" + storeId + "-" + i),
                    buyerId, "sim-refund-" + storeId + "-" + i, ts(now.minusMinutes(10)), ts(now));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("refund_count", count);
        result.put("order_count", orderIds.size());
        result.put("refund_status", "PENDING_APPROVAL");
        return result;
    }

    private Map<String, Object> injectSupportBurst(String storeId, String ownerId,
                                                   Map<String, Object> params,
                                                   String operationId, LocalDateTime now) {
        int count = countParam(params, 10);
        String buyerId = DemoSeedGenerator.uuid("inject-buyer-" + storeId);
        List<String> ticketIds = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String ticketId = DemoSeedGenerator.uuid("inject-support-" + storeId + "-" + i);
            LocalDateTime created = now.minusMinutes(count - i);
            jdbcTemplate.update("DELETE FROM support_messages WHERE ticket_id = ? AND store_id = ?",
                    ticketId, storeId);
            jdbcTemplate.update("DELETE FROM support_tickets WHERE id = ? AND store_id = ?",
                    ticketId, storeId);
            jdbcTemplate.update(
                    "INSERT INTO support_tickets (id, store_id, user_id, order_id, intent, priority, "
                            + "status, assignee_id, channel, last_agent_run_id, closed_at, version, "
                            + "created_at, updated_at) VALUES (?, ?, ?, NULL, 'COMPLAINT', 'P1', 'OPEN', "
                            + "NULL, 'MALL', NULL, NULL, 0, ?, ?)",
                    ticketId, storeId, buyerId, ts(created), ts(now));
            jdbcTemplate.update(
                    "INSERT INTO support_messages (id, ticket_id, store_id, sender_type, sender_id, "
                            + "content, citations_json, status, run_id, sent_at, created_at, "
                            + "updated_at) VALUES (?, ?, ?, 'USER', ?, ?, NULL, 'SENT', NULL, ?, ?, ?)",
                    DemoSeedGenerator.uuid("inject-support-msg-" + storeId + "-" + i), ticketId,
                    storeId, buyerId, "模拟投诉集中爆发消息 " + i, ts(created), ts(created), ts(now));
            ticketIds.add(ticketId);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ticket_count", count);
        result.put("intent", "COMPLAINT");
        result.put("priority", "P1");
        result.put("status", "OPEN");
        return result;
    }

    private Map<String, Object> injectStateInconsistent(String storeId, String ownerId,
                                                        Map<String, Object> params,
                                                        String operationId, LocalDateTime now) {
        String orderId = DemoSeedGenerator.uuid("inject-order-" + storeId + "-STATE_INCONSISTENT");
        String buyerId = DemoSeedGenerator.uuid("inject-buyer-" + storeId);
        cleanupOrder(orderId);
        LocalDateTime created = now.minusHours(1);
        insertOrder(orderId, storeId, buyerId, "SHIPPED", created, created.plusHours(24),
                null, null, null, null, null, null, 0L, 0L, 0L, 0L, now);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", orderId);
        result.put("order_status", "SHIPPED");
        result.put("shipped_at", null);
        result.put("logistics_exists", false);
        return result;
    }

    private void cleanupOrder(String orderId) {
        List<String> logisticsIds = jdbcTemplate.queryForList(
                "SELECT id FROM logistics WHERE order_id = ?", String.class, orderId);
        for (String logisticsId : logisticsIds) {
            jdbcTemplate.update("DELETE FROM logistics_events WHERE logistics_id = ?", logisticsId);
        }
        jdbcTemplate.update("DELETE FROM logistics WHERE order_id = ?", orderId);
        jdbcTemplate.update("DELETE FROM payments WHERE order_id = ?", orderId);
        jdbcTemplate.update("DELETE FROM refunds WHERE order_id = ?", orderId);
        jdbcTemplate.update("DELETE FROM order_items WHERE order_id = ?", orderId);
        jdbcTemplate.update("DELETE FROM orders WHERE id = ?", orderId);
    }

    private void insertOrder(String orderId, String storeId, String userId, String status,
                             LocalDateTime created, LocalDateTime deadline, LocalDateTime paidAt,
                             LocalDateTime shippedAt, LocalDateTime deliveredAt,
                             LocalDateTime completedAt, LocalDateTime cancelledAt,
                             String cancelReason,
                             long total, long discount, long freight, long payable,
                             LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO orders (id, store_id, user_id, order_source, status, risk_level, "
                        + "total_item_cents, discount_cents, freight_cents, payable_cents, "
                        + "refunded_cents, coupon_id, coupon_discount_cents, shipping_address_json, "
                        + "payment_deadline_at, paid_at, shipped_at, delivered_at, completed_at, "
                        + "cancelled_at, cancel_reason, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'NORMAL', ?, 'NONE', ?, ?, ?, ?, 0, NULL, 0, ?, ?, ?, ?, "
                        + "?, ?, ?, ?, 0, ?, ?)",
                orderId, storeId, userId, status, total, discount, freight, payable,
                "{\"recipient\":\"模拟用户\",\"phone\":\"00000000000\",\"province\":\"模拟省\","
                        + "\"city\":\"模拟市\",\"district\":\"模拟区\",\"detail\":\"模拟地址\"}",
                ts(deadline), ts(paidAt), ts(shippedAt), ts(deliveredAt), ts(completedAt),
                ts(cancelledAt), cancelReason, ts(created), ts(now));
    }

    private FixtureSku ensureFixtureSku(String storeId, String ownerId, String typeKey,
                                        String explicitSkuId) {
        if (explicitSkuId != null) {
            OpsSupport.requireUuid(explicitSkuId, "params.sku_id");
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT s.id, s.product_id FROM product_skus s JOIN inventory i "
                            + "ON i.sku_id = s.id AND i.store_id = s.store_id "
                            + "WHERE s.id = ? AND s.store_id = ?", explicitSkuId, storeId);
            if (rows.isEmpty()) {
                throw new ApiException(ErrorCode.NOT_FOUND, "params.sku_id 不存在或不属于当前店铺",
                        Map.of("field", "params.sku_id"));
            }
            return new FixtureSku(String.valueOf(rows.get(0).get("id")),
                    String.valueOf(rows.get(0).get("product_id")));
        }
        String categoryId = ensureCategory();
        String productId = DemoSeedGenerator.uuid("inject-product-" + storeId + "-" + typeKey);
        String skuId = DemoSeedGenerator.uuid("inject-sku-" + storeId + "-" + typeKey);
        Timestamp ts = ts(LocalDateTime.now(ZoneOffset.UTC));
        Integer productExists = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM products WHERE id = ?", Integer.class, productId);
        if (productExists == null || productExists == 0) {
            jdbcTemplate.update(
                    "INSERT INTO products (id, store_id, spu_code, category_id, title, brand, "
                            + "description, selling_points_json, images_json, status, "
                            + "current_version_no, compliance_status, risk_level, created_by, "
                            + "updated_by, version, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, '模拟品牌', '异常注入演示商品', '[\"演示\"]', "
                            + "'[\"https://example.com/demo/p.jpg\"]', 'ONLINE', 1, 'PASS', NULL, ?, ?, "
                            + "0, ?, ?)",
                    productId, storeId, "INJ-" + shortStore(storeId) + "-" + typeKey.substring(0, 3),
                    categoryId, "注入演示商品 " + typeKey, ownerId, ownerId, ts, ts);
        }
        Integer skuExists = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_skus WHERE id = ?", Integer.class, skuId);
        if (skuExists == null || skuExists == 0) {
            jdbcTemplate.update(
                    "INSERT INTO product_skus (id, store_id, product_id, sku_code, spec_json, "
                            + "price_cents, cost_cents, status, version, deleted_at, created_at, "
                            + "updated_at) VALUES (?, ?, ?, ?, '{\"color\":\"默认\"}', 1000, 500, "
                            + "'ACTIVE', 0, NULL, ?, ?)",
                    skuId, storeId, productId, "INJ-" + shortStore(storeId) + "-"
                            + typeKey.substring(0, 3), ts, ts);
        }
        Integer invExists = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory WHERE store_id = ? AND sku_id = ?",
                Integer.class, storeId, skuId);
        if (invExists == null || invExists == 0) {
            jdbcTemplate.update(
                    "INSERT INTO inventory (id, store_id, sku_id, on_hand, reserved, locked, "
                            + "version, created_at, updated_at) VALUES (?, ?, ?, 100, 0, 0, 0, ?, ?)",
                    DemoSeedGenerator.uuid("inject-inv-" + storeId + "-" + typeKey), storeId,
                    skuId, ts, ts);
        }
        return new FixtureSku(skuId, productId);
    }

    private String ensureCategory() {
        List<String> existing = jdbcTemplate.queryForList(
                "SELECT id FROM categories ORDER BY id ASC LIMIT 1", String.class);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        String id = DemoSeedGenerator.uuid("category");
        Timestamp ts = ts(LocalDateTime.now(ZoneOffset.UTC));
        jdbcTemplate.update(
                "INSERT INTO categories (id, name, parent_id, sort_no, status, created_at, updated_at) "
                        + "VALUES (?, '演示分类', NULL, 0, 'ACTIVE', ?, ?)", id, ts, ts);
        return id;
    }

    private static String paramUuid(Map<String, Object> params, String key) {
        Object value = params.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text) || !OpsSupport.isUuid(text.trim())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "params." + key + " 必须为 UUID",
                    Map.of("field", "params." + key));
        }
        return text.trim();
    }

    private static int countParam(Map<String, Object> params, int fallback) {
        Object value = params.get("count");
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Number number) || number.longValue() != number.doubleValue()
                || number.longValue() < 1 || number.longValue() > 50) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "params.count 必须为 1-50 的整数",
                    Map.of("field", "params.count"));
        }
        return number.intValue();
    }

    private static String shortStore(String storeId) {
        return storeId.replace("-", "").substring(0, 8);
    }

    private static long num(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private record FixtureSku(String skuId, String productId) {
    }
}
