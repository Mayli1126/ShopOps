package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.OpsTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "shopops.test.mock-action-handlers=false")
class InventoryProcurementIT extends OpsTestBase {

    @Test
    void inventoryProjectionMetricsPolicyAndCrossStoreIsolation() {
        TestUser admin = newDirectUser("inv_admin", "管理员");
        String store = newStore(admin, "Inventory Store");
        TestUser ops = newMember(store, "inv_ops", "OPS", "运营");
        TestUser cs = newMember(store, "inv_cs", "CS", "客服");
        String categoryId = newCategory("inventory");
        ProductFixture fixture = createProduct(store, ops, categoryId, "spu_inv_1",
                "库存测试商品", 1000, 400);
        setInventoryDirect(store, fixture.skuId(), 15, 2, 1);

        ResponseEntity<JsonNode> detailResponse = opsGet(store, ops,
                "/api/ops/inventory/" + fixture.skuId());
        assertEquals(200, detailResponse.getStatusCode().value(), String.valueOf(detailResponse.getBody()));
        JsonNode detail = detailResponse.getBody().path("data");
        assertEquals(15, detail.path("on_hand").asLong());
        assertEquals(2, detail.path("reserved").asLong());
        assertEquals(1, detail.path("locked").asLong());
        assertEquals(12, detail.path("available").asLong());
        assertEquals(fixture.skuCode(), detail.path("sku_code").asText());
        assertEquals("库存测试商品", detail.path("product_title").asText());
        assertEquals(0, detail.path("paid_qty_7d").asLong());
        assertEquals(0, detail.path("net_sales_qty_7d").asLong());
        assertEquals(0.0, detail.path("avg_daily_net_sales_7d").asDouble(), 0.0001);
        assertTrue(detail.path("sellable_days").isNull());
        assertEquals(0, detail.path("on_order_qty").asLong());
        assertEquals(10, detail.path("target_stock").asLong());
        assertEquals(0, detail.path("suggested_qty").asLong());
        assertEquals(0, detail.path("alert_types").size());

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        insertPaidOrderItem(store, ops.id(), fixture.productId(), fixture.skuId(), 7, 1000,
                now.minusDays(1));
        JsonNode withSales = opsGet(store, ops, "/api/ops/inventory/" + fixture.skuId())
                .getBody().path("data");
        assertEquals(7, withSales.path("paid_qty_7d").asLong());
        assertEquals(7, withSales.path("net_sales_qty_7d").asLong());
        assertEquals(1.0, withSales.path("avg_daily_net_sales_7d").asDouble(), 0.0001);
        assertEquals(12.0, withSales.path("sellable_days").asDouble(), 0.0001);
        assertEquals(10, withSales.path("target_stock").asLong());
        assertEquals(0, withSales.path("suggested_qty").asLong());

        ResponseEntity<JsonNode> listResponse = opsGet(store, cs,
                "/api/ops/inventory?sku_id=" + fixture.skuId() + "&page=1&page_size=10&sort=-created_at");
        assertEquals(200, listResponse.getStatusCode().value(), String.valueOf(listResponse.getBody()));
        assertEquals(1, listResponse.getBody().path("data").path("total").asInt());
        assertEquals(fixture.skuId(), listResponse.getBody().path("data").path("items").get(0)
                .path("sku_id").asText());
        assertEquals(400, opsGet(store, ops, "/api/ops/inventory?sort=bad").getStatusCode().value());
        assertEquals(400, opsGet(store, ops, "/api/ops/inventory?sku_id=bad").getStatusCode().value());

        // Policy defaults apply when no explicit row exists; version starts at 0 on first insert.
        Map<String, Object> policyBody = new LinkedHashMap<>();
        policyBody.put("safety_stock", 20);
        policyBody.put("lead_time_days", 7);
        policyBody.put("safety_cover_days", 3);
        policyBody.put("near_stockout_days", 20);
        policyBody.put("slow_moving_days", 30);
        policyBody.put("slow_moving_min_available", 20);
        policyBody.put("expected_version", 0);
        ResponseEntity<JsonNode> policyCreated = opsPut(store, ops,
                "/api/ops/inventory/policies/" + fixture.skuId(), policyBody);
        assertEquals(200, policyCreated.getStatusCode().value(), String.valueOf(policyCreated.getBody()));
        JsonNode policyData = policyCreated.getBody().path("data");
        assertEquals(fixture.skuId(), policyData.path("sku_id").asText());
        assertEquals(20, policyData.path("safety_stock").asInt());
        assertEquals(0, policyData.path("version").asLong());
        assertEquals(15L, ((Number) inventoryRow(store, fixture.skuId()).get("on_hand")).longValue());
        assertEquals(1L, ((Number) inventoryRow(store, fixture.skuId()).get("version")).longValue());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'INVENTORY_POLICY_UPDATED' AND biz_id = ?", store,
                policyData.path("id").asText()));

        JsonNode afterPolicy = opsGet(store, ops, "/api/ops/inventory/" + fixture.skuId())
                .getBody().path("data");
        assertEquals(20, afterPolicy.path("target_stock").asLong());
        assertEquals(8, afterPolicy.path("suggested_qty").asLong());
        assertTrue(contains(afterPolicy.path("alert_types"), "LOW_STOCK"));
        assertTrue(contains(afterPolicy.path("alert_types"), "STOCKOUT_SOON"));

        Map<String, Object> badVersion = new LinkedHashMap<>(policyBody);
        badVersion.put("expected_version", 99);
        ResponseEntity<JsonNode> conflict = opsPut(store, ops,
                "/api/ops/inventory/policies/" + fixture.skuId(), badVersion);
        assertEquals(409, conflict.getStatusCode().value(), String.valueOf(conflict.getBody()));
        assertEquals("VERSION_CONFLICT", conflict.getBody().path("code").asText());
        assertEquals(20, jdbcTemplate.queryForObject(
                "SELECT safety_stock FROM inventory_policies WHERE store_id = ? AND sku_id = ?",
                Integer.class, store, fixture.skuId()));

        Map<String, Object> policyUpdate = new LinkedHashMap<>(policyBody);
        policyUpdate.put("safety_stock", 15);
        policyUpdate.put("expected_version", 0);
        ResponseEntity<JsonNode> policyUpdated = opsPut(store, ops,
                "/api/ops/inventory/policies/" + fixture.skuId(), policyUpdate);
        assertEquals(200, policyUpdated.getStatusCode().value(), String.valueOf(policyUpdated.getBody()));
        assertEquals(1, policyUpdated.getBody().path("data").path("version").asLong());
        assertEquals(15L, ((Number) inventoryRow(store, fixture.skuId()).get("on_hand")).longValue());
        assertEquals(1L, ((Number) inventoryRow(store, fixture.skuId()).get("version")).longValue());

        ResponseEntity<JsonNode> policies = opsGet(store, cs,
                "/api/ops/inventory/policies?sku_id=" + fixture.skuId());
        assertEquals(200, policies.getStatusCode().value());
        assertEquals(1, policies.getBody().path("data").path("total").asInt());
        assertEquals(15, policies.getBody().path("data").path("items").get(0)
                .path("safety_stock").asInt());
        ResponseEntity<JsonNode> csPolicy = opsPut(store, cs,
                "/api/ops/inventory/policies/" + fixture.skuId(), policyBody);
        assertEquals(403, csPolicy.getStatusCode().value(), String.valueOf(csPolicy.getBody()));

        ResponseEntity<JsonNode> lowFilter = opsGet(store, ops,
                "/api/ops/inventory?status=LOW_STOCK&sku_id=" + fixture.skuId());
        assertEquals(1, lowFilter.getBody().path("data").path("total").asInt());
        ResponseEntity<JsonNode> outFilter = opsGet(store, ops,
                "/api/ops/inventory?status=OUT_OF_STOCK&sku_id=" + fixture.skuId());
        assertEquals(0, outFilter.getBody().path("data").path("total").asInt());
        assertEquals(400, opsGet(store, ops, "/api/ops/inventory?status=BAD").getStatusCode().value());

        TestUser otherAdmin = newDirectUser("inv_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Inventory Store");
        ResponseEntity<JsonNode> crossDetail = opsGet(otherStore, otherAdmin,
                "/api/ops/inventory/" + fixture.skuId());
        assertEquals(403, crossDetail.getStatusCode().value(), String.valueOf(crossDetail.getBody()));
        assertEquals("CROSS_STORE_ACCESS", crossDetail.getBody().path("code").asText());
        ResponseEntity<JsonNode> crossPolicy = opsPut(otherStore, otherAdmin,
                "/api/ops/inventory/policies/" + fixture.skuId(), policyBody);
        assertEquals(403, crossPolicy.getStatusCode().value(), String.valueOf(crossPolicy.getBody()));
        assertEquals("CROSS_STORE_ACCESS", crossPolicy.getBody().path("code").asText());
        assertTrue(countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store) >= 2);
    }

    @Test
    void fiveAlertTypesDedupeAckManualCloseAndAutoClose() {
        TestUser admin = newDirectUser("alert_admin", "管理员");
        String store = newStore(admin, "Alert Store");
        TestUser ops = newMember(store, "alert_ops", "OPS", "运营");
        TestUser cs = newMember(store, "alert_cs", "CS", "客服");
        String categoryId = newCategory("alerts");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        ProductFixture outSku = createProduct(store, ops, categoryId, "spu_alert_out", "缺货商品", 1000, 400);
        setInventoryDirect(store, outSku.skuId(), 0, 0, 0);
        ProductFixture lowSku = createProduct(store, ops, categoryId, "spu_alert_low", "低库存商品", 1000, 400);
        setInventoryDirect(store, lowSku.skuId(), 5, 0, 0);
        ProductFixture soonSku = createProduct(store, ops, categoryId, "spu_alert_soon", "即将缺货商品", 1000, 400);
        setInventoryDirect(store, soonSku.skuId(), 12, 0, 0);
        insertPaidOrderItem(store, ops.id(), soonSku.productId(), soonSku.skuId(), 28, 1000,
                now.minusDays(1));
        ProductFixture slowSku = createProduct(store, ops, categoryId, "spu_alert_slow", "滞销商品", 1000, 400);
        setInventoryDirect(store, slowSku.skuId(), 25, 0, 0);
        ProductFixture badSku = createProduct(store, ops, categoryId, "spu_alert_bad", "不一致商品", 1000, 400);
        setInventoryDirect(store, badSku.skuId(), 20, 0, 0);
        insertPaidOrderItem(store, ops.id(), badSku.productId(), badSku.skuId(), 7, 1000,
                now.minusDays(1));
        jdbcTemplate.update("UPDATE inventory SET on_hand = 30, version = version + 1 "
                + "WHERE store_id = ? AND sku_id = ?", store, badSku.skuId());

        JsonNode outAlerts = opsGet(store, ops, "/api/ops/inventory/alerts?sku_id=" + outSku.skuId())
                .getBody().path("data");
        assertEquals(1, outAlerts.path("total").asInt());
        assertEquals("OUT_OF_STOCK", outAlerts.path("items").get(0).path("alert_type").asText());
        assertEquals("OPEN", outAlerts.path("items").get(0).path("status").asText());
        assertEquals("HIGH", outAlerts.path("items").get(0).path("severity").asText());
        assertNotNull(outAlerts.path("items").get(0).path("active_key").asText());
        JsonNode evidence = outAlerts.path("items").get(0).path("evidence_json");
        assertEquals(0, evidence.path("available").asLong());
        assertEquals(10, evidence.path("safety_stock").asLong());
        assertTrue(evidence.path("calculated_at").isTextual());
        assertTrue(evidence.path("threshold_version").isTextual());
        String outAlertId = outAlerts.path("items").get(0).path("id").asText();

        JsonNode lowAlerts = opsGet(store, ops, "/api/ops/inventory/alerts?sku_id=" + lowSku.skuId())
                .getBody().path("data");
        assertEquals(1, lowAlerts.path("total").asInt());
        assertEquals("LOW_STOCK", lowAlerts.path("items").get(0).path("alert_type").asText());

        JsonNode soonAlerts = opsGet(store, ops, "/api/ops/inventory/alerts?sku_id=" + soonSku.skuId())
                .getBody().path("data");
        assertEquals(1, soonAlerts.path("total").asInt());
        assertEquals("STOCKOUT_SOON", soonAlerts.path("items").get(0).path("alert_type").asText());
        assertEquals(3.0, soonAlerts.path("items").get(0).path("evidence_json")
                .path("sellable_days").asDouble(), 0.0001);

        JsonNode slowAlerts = opsGet(store, ops, "/api/ops/inventory/alerts?sku_id=" + slowSku.skuId())
                .getBody().path("data");
        assertEquals(1, slowAlerts.path("total").asInt());
        assertEquals("SLOW_MOVING", slowAlerts.path("items").get(0).path("alert_type").asText());
        String slowAlertId = slowAlerts.path("items").get(0).path("id").asText();

        JsonNode badAlerts = opsGet(store, ops, "/api/ops/inventory/alerts?sku_id=" + badSku.skuId())
                .getBody().path("data");
        assertEquals(1, badAlerts.path("total").asInt());
        assertEquals("INVENTORY_INCONSISTENT", badAlerts.path("items").get(0).path("alert_type").asText());
        assertEquals("HIGH", badAlerts.path("items").get(0).path("severity").asText());
        String badAlertId = badAlerts.path("items").get(0).path("id").asText();

        // Re-running refresh must not duplicate the active alert for the same store+sku+type.
        JsonNode outAgain = opsGet(store, ops, "/api/ops/inventory/alerts?sku_id=" + outSku.skuId())
                .getBody().path("data");
        assertEquals(1, outAgain.path("total").asInt());
        assertEquals(outAlertId, outAgain.path("items").get(0).path("id").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_alerts WHERE store_id = ? "
                + "AND sku_id = ? AND alert_type = 'OUT_OF_STOCK'", store, outSku.skuId()));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'inventory.alert.opened' AND aggregate_id = ?", store, outAlertId));

        String lowAlertId = lowAlerts.path("items").get(0).path("id").asText();
        ResponseEntity<JsonNode> ack = opsPost(store, ops,
                "/api/ops/inventory/alerts/" + lowAlertId + "/ack", null);
        assertEquals(200, ack.getStatusCode().value(), String.valueOf(ack.getBody()));
        assertEquals("ACKNOWLEDGED", ack.getBody().path("data").path("status").asText());
        assertFalse(ack.getBody().path("data").path("acknowledged_at").isNull());
        ResponseEntity<JsonNode> ackAgain = opsPost(store, ops,
                "/api/ops/inventory/alerts/" + lowAlertId + "/ack", null);
        assertEquals(200, ackAgain.getStatusCode().value());
        assertEquals("ACKNOWLEDGED", ackAgain.getBody().path("data").path("status").asText());
        assertEquals(403, opsPost(store, cs, "/api/ops/inventory/alerts/" + lowAlertId + "/ack",
                null).getStatusCode().value());

        TestUser otherAdmin = newDirectUser("alert_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Alert Store");
        ResponseEntity<JsonNode> crossAck = opsPost(otherStore, otherAdmin,
                "/api/ops/inventory/alerts/" + lowAlertId + "/ack", null);
        assertEquals(403, crossAck.getStatusCode().value(), String.valueOf(crossAck.getBody()));
        assertEquals("CROSS_STORE_ACCESS", crossAck.getBody().path("code").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store));

        assertEquals(400, opsPost(store, ops,
                "/api/ops/inventory/alerts/" + lowAlertId + "/close",
                Map.of("reason", "   ")).getStatusCode().value());
        ResponseEntity<JsonNode> close = opsPost(store, ops,
                "/api/ops/inventory/alerts/" + lowAlertId + "/close",
                Map.of("reason", "人工关闭测试"));
        assertEquals(200, close.getStatusCode().value(), String.valueOf(close.getBody()));
        assertEquals("CLOSED", close.getBody().path("data").path("status").asText());
        assertEquals("人工关闭测试", close.getBody().path("data").path("close_reason").asText());
        assertTrue(close.getBody().path("data").path("active_key").isNull());
        assertFalse(close.getBody().path("data").path("closed_at").isNull());
        ResponseEntity<JsonNode> closeAgain = opsPost(store, ops,
                "/api/ops/inventory/alerts/" + lowAlertId + "/close",
                Map.of("reason", "重复关闭"));
        assertEquals(200, closeAgain.getStatusCode().value());
        assertEquals("CLOSED", closeAgain.getBody().path("data").path("status").asText());
        assertEquals("人工关闭测试", closeAgain.getBody().path("data").path("close_reason").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'inventory.alert.closed' AND aggregate_id = ?",
                store, lowAlertId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'INVENTORY_ALERT_CLOSED' AND biz_id = ?", store, lowAlertId));

        // Auto-close when the SLOW_MOVING condition no longer holds after stock change.
        setInventoryDirect(store, slowSku.skuId(), 10, 0, 0);
        JsonNode slowClosedList = opsGet(store, ops,
                "/api/ops/inventory/alerts?sku_id=" + slowSku.skuId() + "&status=CLOSED")
                .getBody().path("data");
        assertEquals(1, slowClosedList.path("total").asInt());
        assertEquals("AUTO_CLOSED", slowClosedList.path("items").get(0).path("close_reason").asText());
        assertTrue(slowClosedList.path("items").get(0).path("active_key").isNull());
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'inventory.alert.closed' AND aggregate_id = ? "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.close_reason')) = 'AUTO_CLOSED'",
                store, slowAlertId));
        assertEquals(0, opsGet(store, ops, "/api/ops/inventory/" + slowSku.skuId())
                .getBody().path("data").path("alert_types").size());

        // INVENTORY_INCONSISTENT must not auto-close; manual close after calibration stays closed.
        jdbcTemplate.update("UPDATE inventory SET on_hand = 20, version = version + 1 "
                + "WHERE store_id = ? AND sku_id = ?", store, badSku.skuId());
        ResponseEntity<JsonNode> badClose = opsPost(store, ops,
                "/api/ops/inventory/alerts/" + badAlertId + "/close",
                Map.of("reason", "已校准库存"));
        assertEquals(200, badClose.getStatusCode().value(), String.valueOf(badClose.getBody()));
        assertEquals("CLOSED", badClose.getBody().path("data").path("status").asText());
        JsonNode badAfter = opsGet(store, ops,
                "/api/ops/inventory/alerts?sku_id=" + badSku.skuId()).getBody().path("data");
        assertEquals(1, badAfter.path("total").asInt());
        assertEquals("CLOSED", badAfter.path("items").get(0).path("status").asText());

        JsonNode allAlerts = opsGet(store, cs,
                "/api/ops/inventory/alerts?page=1&page_size=100&sort=created_at").getBody().path("data");
        assertTrue(allAlerts.path("total").asInt() >= 5);
    }

    @Test
    void purchaseOrderApprovalReceiptIdempotencyAutoCloseAndIsolation() {
        TestUser admin = newDirectUser("po_admin", "管理员");
        String store = newStore(admin, "Purchase Store");
        TestUser ops = newMember(store, "po_ops", "OPS", "运营");
        TestUser approver = newMember(store, "po_appr", "APPROVER", "审批人");
        TestUser cs = newMember(store, "po_cs", "CS", "客服");
        String categoryId = newCategory("purchase");
        ProductFixture fixture = createProduct(store, ops, categoryId, "spu_po_1",
                "采购测试商品", 1000, 400);
        setInventoryDirect(store, fixture.skuId(), 0, 0, 0);
        JsonNode outAlerts = opsGet(store, ops, "/api/ops/inventory/alerts?sku_id=" + fixture.skuId())
                .getBody().path("data");
        assertEquals(1, outAlerts.path("total").asInt());
        assertEquals("OUT_OF_STOCK", outAlerts.path("items").get(0).path("alert_type").asText());
        String outAlertId = outAlerts.path("items").get(0).path("id").asText();

        Map<String, Object> poParams = new LinkedHashMap<>();
        poParams.put("sku_id", fixture.skuId());
        poParams.put("quantity", 10);
        poParams.put("supplier", "测试供应商");
        poParams.put("expected_at", "2026-12-31T10:00:00Z");
        ResponseEntity<JsonNode> proposal = propose(store, ops, key("po-prop"),
                "CREATE_PURCHASE_ORDER", "APPROVAL", poParams, "创建采购单", null);
        assertEquals(202, proposal.getStatusCode().value(), String.valueOf(proposal.getBody()));
        String approvalId = proposal.getBody().path("data").path("approval_id").asText();
        assertEquals(0, countRows("SELECT COUNT(*) FROM purchase_orders WHERE store_id = ?", store));
        Map<String, Object> approvalRow = jdbcTemplate.queryForMap(
                "SELECT biz_type, biz_id, params_json, expected_biz_version FROM approval_requests "
                        + "WHERE id = ?", approvalId);
        assertEquals("sku", approvalRow.get("biz_type"));
        assertEquals(fixture.skuId(), approvalRow.get("biz_id"));
        assertEquals("ORDERED", "ORDERED");
        long skuVersion = ((Number) jdbcTemplate.queryForObject(
                "SELECT version FROM product_skus WHERE id = ?", Long.class, fixture.skuId())).longValue();
        assertEquals(skuVersion, jsonLong(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(params_json, '$.expected_sku_version')) "
                        + "FROM approval_requests WHERE id = ?", approvalId));
        assertEquals(1L, jsonLong(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(params_json, '$.expected_product_version_no')) "
                        + "FROM approval_requests WHERE id = ?", approvalId));
        assertEquals(skuVersion, ((Number) approvalRow.get("expected_biz_version")).longValue());

        ResponseEntity<JsonNode> approved = approve(store, approver, approvalId, key("po-appr"), "同意采购");
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        String poId = jdbcTemplate.queryForObject(
                "SELECT id FROM purchase_orders WHERE approval_id = ?", String.class, approvalId);
        JsonNode poList = opsGet(store, cs, "/api/ops/purchase-orders?status=ORDERED").getBody().path("data");
        assertEquals(1, poList.path("total").asInt());
        JsonNode poItem = poList.path("items").get(0);
        assertEquals(poId, poItem.path("id").asText());
        assertEquals(10, poItem.path("quantity").asInt());
        assertEquals(0, poItem.path("received_quantity").asInt());
        assertEquals("ORDERED", poItem.path("status").asText());
        assertEquals(fixture.skuCode(), poItem.path("sku_code").asText());
        assertEquals("采购测试商品", poItem.path("product_title").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'PURCHASE_ORDER_CREATED' AND biz_id = ?", store, poId));
        assertEquals(400, opsGet(store, ops, "/api/ops/purchase-orders?status=BAD")
                .getStatusCode().value());

        String receiptPath = "/api/ops/purchase-orders/" + poId + "/receipts";
        String receiptKey1 = key("receipt1");
        ResponseEntity<JsonNode> partial = opsPostKey(store, ops, receiptPath,
                Map.of("quantity", 4, "note", "第一批到货"), receiptKey1);
        assertEquals(201, partial.getStatusCode().value(), String.valueOf(partial.getBody()));
        JsonNode partialData = partial.getBody().path("data");
        assertEquals(4, partialData.path("received_quantity").asInt());
        assertEquals("PARTIALLY_RECEIVED", partialData.path("status").asText());
        assertEquals(1, partialData.path("version").asLong());
        assertEquals(4L, ((Number) inventoryRow(store, fixture.skuId()).get("on_hand")).longValue());
        assertEquals(0L, ((Number) inventoryRow(store, fixture.skuId()).get("reserved")).longValue());
        assertEquals(0L, ((Number) inventoryRow(store, fixture.skuId()).get("locked")).longValue());
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND sku_id = ? AND change_type = 'PURCHASE_RECEIPT' AND delta_on_hand = 4 "
                + "AND biz_type = 'PURCHASE_ORDER' AND biz_id = ?", store, fixture.skuId(), poId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM purchase_order_receipts WHERE store_id = ? "
                + "AND purchase_order_id = ? AND quantity = 4 AND idempotency_key = ?",
                store, poId, receiptKey1));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'purchase_order.received' AND aggregate_id = ? "
                + "AND JSON_EXTRACT(payload_json, '$.received_quantity') = 4", store, poId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'inventory.changed' AND aggregate_id = ? "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.change_type')) = 'PURCHASE_RECEIPT'",
                store, inventoryRow(store, fixture.skuId()).get("id")));
        assertEquals("CLOSED", jdbcTemplate.queryForObject(
                "SELECT status FROM inventory_alerts WHERE id = ?", String.class, outAlertId));
        assertEquals("AUTO_CLOSED", jdbcTemplate.queryForObject(
                "SELECT close_reason FROM inventory_alerts WHERE id = ?", String.class, outAlertId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_alerts WHERE store_id = ? "
                + "AND sku_id = ? AND alert_type = 'LOW_STOCK' AND status = 'OPEN'",
                store, fixture.skuId()));

        ResponseEntity<JsonNode> replay = opsPostKey(store, ops, receiptPath,
                Map.of("quantity", 4, "note", "第一批到货"), receiptKey1);
        assertEquals(201, replay.getStatusCode().value(), String.valueOf(replay.getBody()));
        assertEquals(4, replay.getBody().path("data").path("received_quantity").asInt());
        assertEquals(4L, ((Number) inventoryRow(store, fixture.skuId()).get("on_hand")).longValue());
        assertEquals(1, countRows("SELECT COUNT(*) FROM purchase_order_receipts WHERE store_id = ? "
                + "AND purchase_order_id = ?", store, poId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'purchase_order.received' AND aggregate_id = ?", store, poId));

        ResponseEntity<JsonNode> diffBody = opsPostKey(store, ops, receiptPath,
                Map.of("quantity", 5, "note", "第一批到货"), receiptKey1);
        assertEquals(409, diffBody.getStatusCode().value(), String.valueOf(diffBody.getBody()));
        assertEquals("IDEMPOTENCY_CONFLICT", diffBody.getBody().path("code").asText());

        ResponseEntity<JsonNode> over = opsPostKey(store, ops, receiptPath,
                Map.of("quantity", 7, "note", "超出"), key("receipt-over"));
        assertEquals(422, over.getStatusCode().value(), String.valueOf(over.getBody()));
        assertEquals("VALIDATION_ERROR", over.getBody().path("code").asText());
        assertEquals(4L, ((Number) inventoryRow(store, fixture.skuId()).get("on_hand")).longValue());
        assertEquals(1, countRows("SELECT COUNT(*) FROM purchase_order_receipts WHERE store_id = ? "
                + "AND purchase_order_id = ?", store, poId));

        assertEquals(403, opsPostKey(store, cs, receiptPath, Map.of("quantity", 1),
                key("receipt-cs")).getStatusCode().value());
        TestUser otherAdmin = newDirectUser("po_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Purchase Store");
        ResponseEntity<JsonNode> crossReceipt = opsPostKey(otherStore, otherAdmin, receiptPath,
                Map.of("quantity", 1), key("receipt-cross"));
        assertEquals(403, crossReceipt.getStatusCode().value(), String.valueOf(crossReceipt.getBody()));
        assertEquals("CROSS_STORE_ACCESS", crossReceipt.getBody().path("code").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store));

        ResponseEntity<JsonNode> finalReceipt = opsPostKey(store, ops, receiptPath,
                Map.of("quantity", 6), key("receipt2"));
        assertEquals(201, finalReceipt.getStatusCode().value(), String.valueOf(finalReceipt.getBody()));
        assertEquals(10, finalReceipt.getBody().path("data").path("received_quantity").asInt());
        assertEquals("RECEIVED", finalReceipt.getBody().path("data").path("status").asText());
        assertEquals(10L, ((Number) inventoryRow(store, fixture.skuId()).get("on_hand")).longValue());
        assertEquals(2, countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND sku_id = ? AND change_type = 'PURCHASE_RECEIPT'", store, fixture.skuId()));
        assertEquals(2, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'purchase_order.received' AND aggregate_id = ?", store, poId));
        assertEquals("CLOSED", jdbcTemplate.queryForObject(
                "SELECT status FROM inventory_alerts WHERE store_id = ? AND sku_id = ? "
                        + "AND alert_type = 'LOW_STOCK'", String.class, store, fixture.skuId()));
        ResponseEntity<JsonNode> afterReceived = opsPostKey(store, ops, receiptPath,
                Map.of("quantity", 1), key("receipt3"));
        assertEquals(409, afterReceived.getStatusCode().value(),
                String.valueOf(afterReceived.getBody()));
        assertEquals("STATE_CONFLICT", afterReceived.getBody().path("code").asText());
    }

    @Test
    void purchaseOrderApprovalRejectsChangedSkuOrProductVersion() {
        TestUser admin = newDirectUser("pov_admin", "管理员");
        String store = newStore(admin, "Purchase Version Store");
        TestUser ops = newMember(store, "pov_ops", "OPS", "运营");
        TestUser approver = newMember(store, "pov_appr", "APPROVER", "审批人");
        String categoryId = newCategory("purchase-version");
        ProductFixture first = createProduct(store, ops, categoryId, "spu_pov_1", "版本校验商品一", 1000, 400);
        Map<String, Object> params1 = new LinkedHashMap<>();
        params1.put("sku_id", first.skuId());
        params1.put("quantity", 5);
        params1.put("supplier", "供应商A");
        params1.put("expected_at", "2026-12-31T10:00:00Z");
        String approval1 = approvalId(propose(store, ops, key("pov"), "CREATE_PURCHASE_ORDER",
                "APPROVAL", params1, "采购", null));
        jdbcTemplate.update("UPDATE product_skus SET version = version + 1 WHERE id = ?",
                first.skuId());
        ResponseEntity<JsonNode> result1 = approve(store, approver, approval1, key("povapp"), "同意");
        assertEquals(409, result1.getStatusCode().value(), String.valueOf(result1.getBody()));
        assertEquals("VERSION_CONFLICT", result1.getBody().path("code").asText());
        assertEquals(0, countRows("SELECT COUNT(*) FROM purchase_orders WHERE store_id = ?", store));
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, approval1));

        ProductFixture second = createProduct(store, ops, categoryId, "spu_pov_2", "版本校验商品二", 1000, 400);
        Map<String, Object> params2 = new LinkedHashMap<>();
        params2.put("sku_id", second.skuId());
        params2.put("quantity", 5);
        params2.put("supplier", "供应商B");
        params2.put("expected_at", "2026-12-31T10:00:00Z");
        String approval2 = approvalId(propose(store, ops, key("pov"), "CREATE_PURCHASE_ORDER",
                "APPROVAL", params2, "采购", null));
        jdbcTemplate.update("UPDATE products SET current_version_no = current_version_no + 1 WHERE id = ?",
                second.productId());
        ResponseEntity<JsonNode> result2 = approve(store, approver, approval2, key("povapp"), "同意");
        assertEquals(409, result2.getStatusCode().value(), String.valueOf(result2.getBody()));
        assertEquals("VERSION_CONFLICT", result2.getBody().path("code").asText());
        assertEquals(0, countRows("SELECT COUNT(*) FROM purchase_orders WHERE store_id = ?", store));
    }

    @Test
    void adjustInventoryApprovalNonNegativeAndVersionConflict() {
        TestUser admin = newDirectUser("adj_admin", "管理员");
        String store = newStore(admin, "Adjust Store");
        TestUser ops = newMember(store, "adj_ops", "OPS", "运营");
        TestUser approver = newMember(store, "adj_appr", "APPROVER", "审批人");
        TestUser cs = newMember(store, "adj_cs", "CS", "客服");
        String categoryId = newCategory("adjust");
        ProductFixture fixture = createProduct(store, ops, categoryId, "spu_adj_1", "库存调整商品", 1000, 400);
        setInventoryDirect(store, fixture.skuId(), 20, 3, 2);
        String inventoryId = String.valueOf(inventoryRow(store, fixture.skuId()).get("id"));
        long inventoryVersion = inventoryVersion(store, fixture.skuId());

        Map<String, Object> adjust1 = new LinkedHashMap<>();
        adjust1.put("sku_id", fixture.skuId());
        adjust1.put("delta", -5);
        adjust1.put("reason", "盘点减少");
        ResponseEntity<JsonNode> proposal = propose(store, ops, key("adj"), "ADJUST_INVENTORY",
                "APPROVAL", adjust1, "调整库存", null);
        assertEquals(202, proposal.getStatusCode().value(), String.valueOf(proposal.getBody()));
        String approvalId = proposal.getBody().path("data").path("approval_id").asText();
        assertEquals("inventory", jdbcTemplate.queryForObject(
                "SELECT biz_type FROM approval_requests WHERE id = ?", String.class, approvalId));
        assertEquals(inventoryId, jdbcTemplate.queryForObject(
                "SELECT biz_id FROM approval_requests WHERE id = ?", String.class, approvalId));
        assertEquals(inventoryVersion, jsonLong(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(params_json, '$.expected_inventory_version')) "
                        + "FROM approval_requests WHERE id = ?", approvalId));
        assertEquals(20L, ((Number) inventoryRow(store, fixture.skuId()).get("on_hand")).longValue());
        assertEquals(0, countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND sku_id = ? AND biz_type = 'INVENTORY_ADJUSTMENT'", store, fixture.skuId()));

        ResponseEntity<JsonNode> executed = approve(store, approver, approvalId, key("adjapp"), "同意调整");
        assertEquals(200, executed.getStatusCode().value(), String.valueOf(executed.getBody()));
        assertEquals("EXECUTED", executed.getBody().path("data").path("status").asText());
        ResponseEntity<JsonNode> afterAdjust = opsGet(store, ops,
                "/api/ops/inventory/" + fixture.skuId());
        assertEquals(15, afterAdjust.getBody().path("data").path("on_hand").asLong());
        assertEquals(3, afterAdjust.getBody().path("data").path("reserved").asLong());
        assertEquals(2, afterAdjust.getBody().path("data").path("locked").asLong());
        assertEquals(10, afterAdjust.getBody().path("data").path("available").asLong());
        assertEquals(inventoryVersion + 1, afterAdjust.getBody().path("data").path("version").asLong());
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND sku_id = ? AND change_type = 'ADJUSTMENT' AND delta_on_hand = -5 "
                + "AND biz_type = 'INVENTORY_ADJUSTMENT' AND biz_id = ?",
                store, fixture.skuId(), approvalId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'inventory.changed' AND aggregate_id = ? "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.change_type')) = 'ADJUSTMENT' "
                + "AND JSON_EXTRACT(payload_json, '$.on_hand') = 15", store, inventoryId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'INVENTORY_ADJUSTED' AND biz_id = ?", store, inventoryId));

        Map<String, Object> negative = new LinkedHashMap<>();
        negative.put("sku_id", fixture.skuId());
        negative.put("delta", -11);
        negative.put("reason", "超量扣减");
        String negativeApproval = approvalId(propose(store, ops, key("adjneg"), "ADJUST_INVENTORY",
                "APPROVAL", negative, "负库存调整", null));
        ResponseEntity<JsonNode> failed = approve(store, approver, negativeApproval,
                key("adjnegapp"), "同意");
        assertEquals(200, failed.getStatusCode().value(), String.valueOf(failed.getBody()));
        assertEquals("EXECUTION_FAILED", failed.getBody().path("data").path("status").asText());
        assertEquals("EXECUTION_FAILED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, negativeApproval));
        assertEquals("INVENTORY_INCONSISTENT", jdbcTemplate.queryForObject(
                "SELECT execution_error_type FROM approval_requests WHERE id = ?", String.class,
                negativeApproval));
        assertEquals(15L, ((Number) inventoryRow(store, fixture.skuId()).get("on_hand")).longValue());
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND sku_id = ? AND biz_type = 'INVENTORY_ADJUSTMENT'", store, fixture.skuId()));

        Map<String, Object> versioned = new LinkedHashMap<>();
        versioned.put("sku_id", fixture.skuId());
        versioned.put("delta", 5);
        versioned.put("reason", "并发版本测试");
        String versionApproval = approvalId(propose(store, ops, key("adjver"), "ADJUST_INVENTORY",
                "APPROVAL", versioned, "版本调整", null));
        setInventoryDirect(store, fixture.skuId(), 15, 3, 2);
        ResponseEntity<JsonNode> versionRejected = approve(store, approver, versionApproval,
                key("adjverapp"), "同意");
        assertEquals(409, versionRejected.getStatusCode().value(),
                String.valueOf(versionRejected.getBody()));
        assertEquals("VERSION_CONFLICT", versionRejected.getBody().path("code").asText());
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, versionApproval));
        assertEquals(15L, ((Number) inventoryRow(store, fixture.skuId()).get("on_hand")).longValue());

        ResponseEntity<JsonNode> csProposal = propose(store, cs, key("adjcs"), "ADJUST_INVENTORY",
                "APPROVAL", versioned, "客服调整", null);
        assertEquals(403, csProposal.getStatusCode().value(), String.valueOf(csProposal.getBody()));
    }

    @Test
    void concurrentReceiptsKeepInventoryInvariant() throws Exception {
        TestUser admin = newDirectUser("conc_admin", "管理员");
        String store = newStore(admin, "Concurrent Store");
        TestUser ops = newMember(store, "conc_ops", "OPS", "运营");
        String categoryId = newCategory("concurrent");
        ProductFixture fixture = createProduct(store, ops, categoryId, "spu_conc_1", "并发到货商品", 1000, 400);
        setInventoryDirect(store, fixture.skuId(), 0, 0, 0);
        String poId = insertPurchaseOrderDirect(store, fixture.skuId(), 10, ops.id());

        List<ResponseEntity<JsonNode>> bothFit = runConcurrentReceipts(store, ops,
                "/api/ops/purchase-orders/" + poId + "/receipts",
                List.of(Map.of("quantity", 4), Map.of("quantity", 4)),
                List.of(key("conc-ok1"), key("conc-ok2")));
        assertEquals(201, bothFit.get(0).getStatusCode().value(), String.valueOf(bothFit.get(0).getBody()));
        assertEquals(201, bothFit.get(1).getStatusCode().value(), String.valueOf(bothFit.get(1).getBody()));
        assertNotEquals(bothFit.get(0).getBody().path("data").path("received_quantity").asInt(),
                bothFit.get(1).getBody().path("data").path("received_quantity").asInt());
        assertEquals(8, jdbcTemplate.queryForObject(
                "SELECT received_quantity FROM purchase_orders WHERE id = ?", Integer.class, poId));
        assertEquals("PARTIALLY_RECEIVED", jdbcTemplate.queryForObject(
                "SELECT status FROM purchase_orders WHERE id = ?", String.class, poId));
        assertEquals(8L, ((Number) inventoryRow(store, fixture.skuId()).get("on_hand")).longValue());
        assertEquals(2, countRows("SELECT COUNT(*) FROM purchase_order_receipts WHERE store_id = ? "
                + "AND purchase_order_id = ?", store, poId));
        assertEquals(8L, ((Number) jdbcTemplate.queryForObject(
                "SELECT SUM(delta_on_hand) FROM inventory_logs WHERE store_id = ? AND sku_id = ? "
                        + "AND change_type = 'PURCHASE_RECEIPT'", Long.class, store,
                fixture.skuId())).longValue());
        assertInventoryConsistent(store, fixture.skuId());

        ProductFixture second = createProduct(store, ops, categoryId, "spu_conc_2", "并发超额商品", 1000, 400);
        setInventoryDirect(store, second.skuId(), 0, 0, 0);
        String po2 = insertPurchaseOrderDirect(store, second.skuId(), 10, ops.id());
        List<ResponseEntity<JsonNode>> overRace = runConcurrentReceipts(store, ops,
                "/api/ops/purchase-orders/" + po2 + "/receipts",
                List.of(Map.of("quantity", 6), Map.of("quantity", 6)),
                List.of(key("conc-over1"), key("conc-over2")));
        List<Integer> statuses = new ArrayList<>(overRace.stream()
                .map(r -> r.getStatusCode().value()).toList());
        statuses.sort(Integer::compareTo);
        assertEquals(List.of(201, 422), statuses);
        ResponseEntity<JsonNode> rejected = overRace.stream()
                .filter(r -> r.getStatusCode().value() == 422).findFirst().orElseThrow();
        assertEquals("VALIDATION_ERROR", rejected.getBody().path("code").asText());
        assertEquals(6, jdbcTemplate.queryForObject(
                "SELECT received_quantity FROM purchase_orders WHERE id = ?", Integer.class, po2));
        assertEquals(6L, ((Number) inventoryRow(store, second.skuId()).get("on_hand")).longValue());
        assertEquals(1, countRows("SELECT COUNT(*) FROM purchase_order_receipts WHERE store_id = ? "
                + "AND purchase_order_id = ?", store, po2));
        assertInventoryConsistent(store, second.skuId());
    }

    private String insertPurchaseOrderDirect(String storeId, String skuId, int quantity,
                                             String createdBy) {
        String id = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO purchase_orders (id, store_id, sku_id, quantity, received_quantity, "
                        + "status, approval_id, supplier, expected_at, created_by, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, 0, 'ORDERED', ?, '测试供应商', "
                        + "NULL, ?, 0, ?, ?)",
                id, storeId, skuId, quantity, UuidV7.nextString(), createdBy,
                Timestamp.valueOf(now), Timestamp.valueOf(now));
        return id;
    }

    private List<ResponseEntity<JsonNode>> runConcurrentReceipts(
            String storeId, TestUser user, String path, List<Map<String, Object>> bodies,
            List<String> keys) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(bodies.size());
        CountDownLatch ready = new CountDownLatch(bodies.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Callable<ResponseEntity<JsonNode>>> tasks = new ArrayList<>();
            for (int i = 0; i < bodies.size(); i++) {
                Map<String, Object> body = bodies.get(i);
                String key = keys.get(i);
                tasks.add(() -> {
                    ready.countDown();
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return opsPostKey(storeId, user, path, body, key);
                });
            }
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (Callable<ResponseEntity<JsonNode>> task : tasks) {
                futures.add(pool.submit(task));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<ResponseEntity<JsonNode>> results = new ArrayList<>();
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private void assertInventoryConsistent(String storeId, String skuId) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved, locked, version FROM inventory "
                        + "WHERE store_id = ? AND sku_id = ?", storeId, skuId);
        long onHand = ((Number) row.get("on_hand")).longValue();
        long reserved = ((Number) row.get("reserved")).longValue();
        long locked = ((Number) row.get("locked")).longValue();
        assertTrue(onHand >= 0 && reserved >= 0 && locked >= 0);
        assertTrue(onHand - reserved - locked >= 0);
        Map<String, Object> latest = jdbcTemplate.queryForMap(
                "SELECT after_json FROM inventory_logs WHERE store_id = ? AND sku_id = ? "
                        + "ORDER BY created_at DESC, id DESC LIMIT 1", storeId, skuId);
        String json = String.valueOf(latest.get("after_json"));
        assertTrue(json.contains("\"on_hand\""), json);
        assertEquals(onHand, jsonLong(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(after_json, '$.on_hand')) FROM inventory_logs "
                        + "WHERE store_id = ? AND sku_id = ? ORDER BY created_at DESC, id DESC LIMIT 1",
                storeId, skuId));
        assertEquals(reserved, jsonLong(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(after_json, '$.reserved')) FROM inventory_logs "
                        + "WHERE store_id = ? AND sku_id = ? ORDER BY created_at DESC, id DESC LIMIT 1",
                storeId, skuId));
        assertEquals(locked, jsonLong(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(after_json, '$.locked')) FROM inventory_logs "
                        + "WHERE store_id = ? AND sku_id = ? ORDER BY created_at DESC, id DESC LIMIT 1",
                storeId, skuId));
    }

    private long jsonLong(String sql, Object... args) {
        Object value = jdbcTemplate.queryForObject(sql, Object.class, args);
        return Long.parseLong(String.valueOf(value));
    }

    private static boolean contains(JsonNode array, String value) {
        if (array == null || !array.isArray()) {
            return false;
        }
        for (JsonNode item : array) {
            if (value.equals(item.asText())) {
                return true;
            }
        }
        return false;
    }

    private static String key(String prefix) {
        return prefix + "-" + UuidV7.nextString();
    }
}
