package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.Batch2TestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "shopops.test.mock-action-handlers=false")
class T24WorkflowToolsIT extends Batch2TestBase {
    private static final String SERVICE_TOKEN = "test-service-token";

    @AfterEach
    void cleanT24FixtureExtras() {
        for (String storeId : new ArrayList<>(createdStoreIds)) {
            jdbcTemplate.update("DELETE FROM reshipment_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM reshipments WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM logistics_events WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM logistics WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_records WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_activities WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM coupon_usages WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM user_coupons WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM coupons WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM payments WHERE store_id = ?", storeId);
        }
    }

    @Test
    void productAndInventoryWorkflowToolsRunRealServicesAndHitlGates() {
        TestUser admin = newDirectUser("t24p_admin", "管理员");
        String store = newStore(admin, "T24 Product Store");
        TestUser ops = newMember(store, "t24p_ops", "OPS", "运营");
        TestUser approver = newMember(store, "t24p_appr", "APPROVER", "审批人");
        String run = UuidV7.nextString();
        String token = delegate(ops, store, run);
        String categoryId = newCategory("t24pcat");
        String suffix = suffix();
        String spu = "spu_t24_" + suffix;

        Map<String, Object> draftArgs = new LinkedHashMap<>();
        draftArgs.put("spu_code", spu);
        draftArgs.put("category_id", categoryId);
        draftArgs.put("title", "T24工具商品");
        draftArgs.put("brand", "自有品牌");
        draftArgs.put("description", "优质商品描述，适合日常使用。");
        draftArgs.put("selling_points", List.of("卖点一", "卖点二"));
        draftArgs.put("images", List.of("https://example.com/t24.jpg"));
        draftArgs.put("skus", List.of(TestHttpSupport.map("sku_code", spu + "-S1",
                "spec", Map.of("color", "blue"), "price_cents", 1200, "cost_cents", 500,
                "status", "ACTIVE")));
        JsonNode draft = invokeOk(token, run, "create_product_draft", draftArgs,
                key("t24p-create"));
        assertEquals("WAITING_HUMAN", draft.path("data").path("status").asText());
        String createApproval = draft.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                createApproval));
        assertEquals(0, countRows("SELECT COUNT(*) FROM products WHERE store_id = ? AND spu_code = ?",
                store, spu));
        assertEquals("EXECUTED", confirm(store, admin, createApproval, key("t24p-create-cf"), null)
                .getBody().path("data").path("status").asText());

        Map<String, Object> productRow = jdbcTemplate.queryForMap(
                "SELECT id, status, version, current_version_no FROM products WHERE store_id = ? "
                        + "AND spu_code = ?", store, spu);
        String productId = String.valueOf(productRow.get("id"));
        String skuId = jdbcTemplate.queryForObject(
                "SELECT id FROM product_skus WHERE product_id = ?", String.class, productId);
        assertEquals("DRAFT", productRow.get("status"));
        assertEquals(1, ((Number) productRow.get("current_version_no")).intValue());

        JsonNode productRead = invokeOk(token, run, "get_product",
                Map.of("product_id", productId), key("t24p-get"));
        assertEquals(productId, productRead.path("data").path("data").path("id").asText());
        JsonNode products = invokeOk(token, run, "list_products",
                Map.of("keyword", "T24工具商品"), key("t24p-list"));
        assertTrue(products.path("data").path("data").path("total").asInt() >= 1);
        JsonNode compliance = invokeOk(token, run, "check_product_compliance",
                Map.of("product_id", productId), key("t24p-comp"));
        assertEquals(true, compliance.path("data").path("data").path("read_only").asBoolean());
        assertTrue(compliance.path("data").path("data").has("status"));
        assertTrue(compliance.path("data").path("data").has("issues"));

        JsonNode updated = invokeOk(token, run, "update_product_draft",
                TestHttpSupport.map("product_id", productId,
                        "expected_version", ((Number) productRow.get("version")).longValue(),
                        "title", "T24工具商品已更新",
                        "skus", List.of(TestHttpSupport.map("sku_id", skuId,
                                "price_cents", 1300))), key("t24p-update"));
        assertEquals("WAITING_HUMAN", updated.path("data").path("status").asText());
        String updateApproval = updated.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                updateApproval));
        assertEquals("T24工具商品", jdbcTemplate.queryForObject(
                "SELECT title FROM products WHERE id = ?", String.class, productId));
        assertEquals("EXECUTED", confirm(store, admin, updateApproval, key("t24p-update-cf"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("T24工具商品已更新", jdbcTemplate.queryForObject(
                "SELECT title FROM products WHERE id = ?", String.class, productId));
        assertEquals(1300L, jdbcTemplate.queryForObject(
                "SELECT price_cents FROM product_skus WHERE id = ?", Long.class, skuId));
        long versionAfterUpdate = jdbcTemplate.queryForObject(
                "SELECT version FROM products WHERE id = ?", Long.class, productId);

        JsonNode publish = invokeOk(token, run, "propose_product_publish",
                Map.of("product_id", productId), key("t24p-publish"));
        assertEquals("WAITING_HUMAN", publish.path("data").path("status").asText());
        String publishApproval = publish.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                publishApproval));
        assertEquals("PENDING_REVIEW", jdbcTemplate.queryForObject(
                "SELECT status FROM products WHERE id = ?", String.class, productId));
        assertEquals("EXECUTED", approve(store, approver, publishApproval, key("t24p-pub-ap"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("ONLINE", jdbcTemplate.queryForObject(
                "SELECT status FROM products WHERE id = ?", String.class, productId));

        JsonNode price = invokeOk(token, run, "propose_product_price_change",
                TestHttpSupport.map("product_id", productId,
                        "sku_prices", List.of(TestHttpSupport.map("sku_id", skuId,
                                "new_price_cents", 1500)),
                        "expected_version", versionAfterUpdate), key("t24p-price"));
        assertEquals("WAITING_HUMAN", price.path("data").path("status").asText());
        String priceApproval = price.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                priceApproval));
        assertEquals(1300L, jdbcTemplate.queryForObject(
                "SELECT price_cents FROM product_skus WHERE id = ?", Long.class, skuId));
        assertEquals("EXECUTED", approve(store, approver, priceApproval, key("t24p-price-ap"), null)
                .getBody().path("data").path("status").asText());
        assertEquals(1500L, jdbcTemplate.queryForObject(
                "SELECT price_cents FROM product_skus WHERE id = ?", Long.class, skuId));

        JsonNode offline = invokeOk(token, run, "propose_product_offline",
                Map.of("product_id", productId), key("t24p-offline"));
        assertEquals("WAITING_HUMAN", offline.path("data").path("status").asText());
        String offlineApproval = offline.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                offlineApproval));
        assertEquals("EXECUTED", approve(store, approver, offlineApproval, key("t24p-offline-ap"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("OFFLINE", jdbcTemplate.queryForObject(
                "SELECT status FROM products WHERE id = ?", String.class, productId));

        JsonNode rollback = invokeOk(token, run, "propose_product_rollback",
                TestHttpSupport.map("product_id", productId, "target_version_no", 2),
                key("t24p-rollback"));
        assertEquals("WAITING_HUMAN", rollback.path("data").path("status").asText());
        String rollbackApproval = rollback.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                rollbackApproval));
        assertEquals("EXECUTED", approve(store, approver, rollbackApproval, key("t24p-rollback-ap"), null)
                .getBody().path("data").path("status").asText());
        assertEquals(1300L, jdbcTemplate.queryForObject(
                "SELECT price_cents FROM product_skus WHERE id = ?", Long.class, skuId));
        assertEquals("T24工具商品已更新", jdbcTemplate.queryForObject(
                "SELECT title FROM products WHERE id = ?", String.class, productId));

        setInventoryDirect(store, skuId, 80, 0, 0);
        JsonNode lowStock = invokeOk(token, run, "list_low_stock_products",
                TestHttpSupport.map("threshold", 100), key("t24i-low"));
        boolean found = false;
        for (JsonNode item : lowStock.path("data").path("data").path("items")) {
            if (skuId.equals(item.path("sku_id").asText())) {
                found = true;
            }
        }
        assertTrue(found, lowStock.toString());
        JsonNode trend = invokeOk(token, run, "get_sales_trend",
                TestHttpSupport.map("sku_id", skuId, "days", 7), key("t24i-trend"));
        assertEquals(7, trend.path("data").path("data").path("days").size());
        JsonNode forecast = invokeOk(token, run, "get_inventory_forecast",
                TestHttpSupport.map("sku_id", skuId, "safety_stock", 20,
                        "lead_time_days", 3, "safety_cover_days", 2), key("t24i-fc"));
        assertEquals(20, forecast.path("data").path("data").path("safety_stock").asInt());
        JsonNode inventory = invokeOk(token, run, "get_inventory",
                Map.of("sku_id", skuId), key("t24i-inv"));
        assertEquals(80L, inventory.path("data").path("data").path("on_hand").asLong());
        JsonNode poList = invokeOk(token, run, "list_purchase_orders", Map.of(),
                key("t24i-polist"));
        assertTrue(poList.path("data").path("data").has("items"));

        LocalDateTime expectedAt = LocalDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0);
        JsonNode po = invokeOk(token, run, "propose_purchase_order",
                TestHttpSupport.map("sku_id", skuId, "quantity", 5, "supplier", "T24供应商",
                        "expected_at", expectedAt.toInstant(ZoneOffset.UTC).toString()),
                key("t24i-po"));
        assertEquals("WAITING_HUMAN", po.path("data").path("status").asText());
        String poApproval = po.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                poApproval));
        assertEquals(0, countRows("SELECT COUNT(*) FROM purchase_orders WHERE store_id = ?", store));
        assertEquals("EXECUTED", approve(store, approver, poApproval, key("t24i-po-ap"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("ORDERED", jdbcTemplate.queryForObject(
                "SELECT status FROM purchase_orders WHERE approval_id = ?", String.class, poApproval));

        JsonNode adjust = invokeOk(token, run, "propose_inventory_adjustment",
                TestHttpSupport.map("sku_id", skuId, "delta", -5, "reason", "盘点调整"),
                key("t24i-adjust"));
        assertEquals("WAITING_HUMAN", adjust.path("data").path("status").asText());
        String adjustApproval = adjust.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                adjustApproval));
        assertEquals(80L, jdbcTemplate.queryForObject(
                "SELECT on_hand FROM inventory WHERE store_id = ? AND sku_id = ?", Long.class,
                store, skuId));
        assertEquals("EXECUTED", approve(store, approver, adjustApproval, key("t24i-adjust-ap"), null)
                .getBody().path("data").path("status").asText());
        assertEquals(75L, jdbcTemplate.queryForObject(
                "SELECT on_hand FROM inventory WHERE store_id = ? AND sku_id = ?", Long.class,
                store, skuId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND sku_id = ? AND change_type = 'ADJUSTMENT' AND biz_id = ?",
                store, skuId, adjustApproval));
    }

    @Test
    void adWorkflowToolsReturnRealMetricsAndRunHitlActions() {
        TestUser admin = newDirectUser("t24a_admin", "管理员");
        String store = newStore(admin, "T24 Ads Store");
        TestUser ops = newMember(store, "t24a_ops", "OPS", "运营");
        TestUser approver = newMember(store, "t24a_appr", "APPROVER", "审批人");
        String categoryId = newCategory("t24acat");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_t24a_" + suffix(),
                "T24广告商品", 1000, 400);
        String campaignId = insertAdCampaignDirect(store, product.productId(), "T24低ROAS活动",
                "ACTIVE", 10000);
        insertAdMetric(store, campaignId, LocalDateTime.of(2026, 12, 20, 0, 0),
                1000, 100, 10000, 5, 1000);
        insertAdMetric(store, campaignId, LocalDateTime.of(2026, 12, 21, 0, 0),
                1000, 100, 10000, 5, 1000);
        String run = UuidV7.nextString();
        String token = delegate(ops, store, run);

        JsonNode perf = invokeOk(token, run, "query_ad_performance",
                TestHttpSupport.map("from", "2026-12-20T00:00:00Z", "to", "2026-12-21T23:59:59Z",
                        "campaign_id", campaignId, "metrics", List.of("impressions", "roas")),
                key("t24a-perf"));
        JsonNode perfSummary = perf.path("data").path("data").path("summary");
        assertEquals(2000L, perfSummary.path("impressions").asLong());
        assertEquals(0.1, perfSummary.path("roas").asDouble(), 0.0001);
        JsonNode lowRoas = invokeOk(token, run, "find_low_roas_campaigns",
                TestHttpSupport.map("target_roas", 2, "from", "2026-12-20T00:00:00Z",
                        "to", "2026-12-21T23:59:59Z"),
                key("t24a-lowroas"));
        boolean foundLow = false;
        for (JsonNode item : lowRoas.path("data").path("data").path("items")) {
            if (campaignId.equals(item.path("campaign_id").asText())) {
                foundLow = true;
            }
        }
        assertTrue(foundLow, lowRoas.toString());

        String findingId = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update("INSERT INTO ad_anomaly_findings (id, store_id, campaign_id, "
                        + "anomaly_type, stat_date, severity, evidence_json, status, active_key, "
                        + "version, created_at, updated_at) VALUES (?, ?, ?, 'LOW_ROAS', '2026-12-21', "
                        + "'HIGH', ?, 'OPEN', ?, 0, ?, ?)",
                findingId, store, campaignId, "{\"roas\":0.1,\"target_roas\":2}",
                "LOW_ROAS:" + campaignId + ":" + findingId, Timestamp.valueOf(now),
                Timestamp.valueOf(now));
        JsonNode explainedCampaign = invokeOk(token, run, "explain_ad_anomaly",
                Map.of("campaign_id", campaignId), key("t24a-explain-c"));
        assertEquals(campaignId, explainedCampaign.path("data").path("data").path("campaign_id").asText());
        assertTrue(explainedCampaign.path("data").path("data").path("findings").size() >= 1);
        JsonNode explainedFinding = invokeOk(token, run, "explain_ad_anomaly",
                Map.of("finding_id", findingId), key("t24a-explain-f"));
        assertEquals(findingId, explainedFinding.path("data").path("data").path("finding_id").asText());
        assertEquals(0.1, explainedFinding.path("data").path("data").path("evidence")
                .path("roas").asDouble(), 0.0001);

        String header = "campaign_id,stat_date,impressions,clicks,spend_cents,conversions,revenue_cents\n";
        String csv = header + campaignId + ",2026-12-22,500,50,5000,2,500\n";
        ResponseEntity<JsonNode> uploaded = uploadAdImport(store, ops, key("t24a-up"),
                "t24.csv", csv, "APPEND_NEW_ONLY");
        assertEquals(201, uploaded.getStatusCode().value(), String.valueOf(uploaded.getBody()));
        String batchId = uploaded.getBody().path("data").path("id").asText();
        assertEquals("READY", uploaded.getBody().path("data").path("status").asText());
        JsonNode batchStatus = invokeOk(token, run, "get_ad_import_status",
                Map.of("batch_id", batchId), key("t24a-batch"));
        assertEquals("READY", batchStatus.path("data").path("data").path("status").asText());

        JsonNode imported = invokeOk(token, run, "import_ads_csv",
                TestHttpSupport.map("batch_id", batchId, "import_mode", "APPEND_NEW_ONLY"),
                key("t24a-import"));
        assertEquals("WAITING_HUMAN", imported.path("data").path("status").asText());
        String importApproval = imported.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                importApproval));
        assertEquals("CONFIRM_PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_import_batches WHERE id = ?", String.class, batchId));
        assertEquals(0, countRows("SELECT COUNT(*) FROM ad_metrics_daily WHERE store_id = ? "
                + "AND stat_date = '2026-12-22'", store));
        assertEquals("EXECUTED", confirm(store, admin, importApproval, key("t24a-import-cf"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("APPLIED", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_import_batches WHERE id = ?", String.class, batchId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM ad_metrics_daily WHERE store_id = ? "
                + "AND stat_date = '2026-12-22'", store));

        JsonNode pause = invokeOk(token, run, "propose_campaign_pause",
                Map.of("campaign_id", campaignId), key("t24a-pause"));
        assertEquals("WAITING_HUMAN", pause.path("data").path("status").asText());
        String pauseApproval = pause.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                pauseApproval));
        assertEquals("ACTIVE", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_campaigns WHERE id = ?", String.class, campaignId));
        assertEquals("EXECUTED", approve(store, approver, pauseApproval, key("t24a-pause-ap"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("PAUSED", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_campaigns WHERE id = ?", String.class, campaignId));

        JsonNode budget = invokeOk(token, run, "propose_campaign_budget_change",
                TestHttpSupport.map("campaign_id", campaignId, "new_budget_cents", 25000),
                key("t24a-budget"));
        assertEquals("WAITING_HUMAN", budget.path("data").path("status").asText());
        String budgetApproval = budget.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                budgetApproval));
        assertEquals(10000L, jdbcTemplate.queryForObject(
                "SELECT budget_cents FROM ad_campaigns WHERE id = ?", Long.class, campaignId));
        assertEquals("EXECUTED", approve(store, approver, budgetApproval, key("t24a-budget-ap"), null)
                .getBody().path("data").path("status").asText());
        assertEquals(25000L, jdbcTemplate.queryForObject(
                "SELECT budget_cents FROM ad_campaigns WHERE id = ?", Long.class, campaignId));
        assertEquals("PAUSED", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_campaigns WHERE id = ?", String.class, campaignId));

        JsonNode resume = invokeOk(token, run, "resume_ad_campaign",
                Map.of("campaign_id", campaignId), key("t24a-resume"));
        assertEquals("WAITING_HUMAN", resume.path("data").path("status").asText());
        String resumeApproval = resume.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                resumeApproval));
        assertEquals("PAUSED", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_campaigns WHERE id = ?", String.class, campaignId));
        assertEquals("EXECUTED", confirm(store, admin, resumeApproval, key("t24a-resume-cf"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("ACTIVE", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_campaigns WHERE id = ?", String.class, campaignId));

        TestUser otherAdmin = newDirectUser("t24a_other", "他店管理员");
        String otherStore = newStore(otherAdmin, "T24 Other Ads Store");
        String otherRun = UuidV7.nextString();
        String otherToken = delegate(otherAdmin, otherStore, otherRun);
        JsonNode cross = invokeOk(otherToken, otherRun, "propose_campaign_pause",
                Map.of("campaign_id", campaignId), key("t24a-cross"));
        assertEquals("REJECTED", cross.path("data").path("status").asText());
        assertEquals("CROSS_STORE_ACCESS", cross.path("data").path("error_code").asText());
    }

    @Test
    void anomalyWorkflowToolsScanPlanVerifyAndConfirmationActions() {
        TestUser admin = newDirectUser("t24n_admin", "管理员");
        String store = newStore(admin, "T24 Anomaly Store");
        TestUser ops = newMember(store, "t24n_ops", "OPS", "运营");
        TestUser buyer = newDirectUser("t24n_buyer", "买家");
        String categoryId = newCategory("t24ncat");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_t24n_" + suffix(),
                "T24异常商品", 1000, 400);
        setInventoryDirect(store, product.skuId(), 50, 0, 0);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        OrderItemFixture lateOrder = insertPaidOrderItem(store, buyer.id(), product.productId(),
                product.skuId(), 1, 1000, now.minusDays(10));
        String run = UuidV7.nextString();
        String token = delegate(ops, store, run);

        JsonNode scan = invokeOk(token, run, "scan_order_anomalies",
                Map.of("scope", "ORDER"), key("t24n-scan"));
        assertEquals("OK", scan.path("data").path("status").asText());
        JsonNode ticketList = invokeOk(token, run, "list_anomaly_tickets",
                TestHttpSupport.map("status", "OPEN", "anomaly_type", "LATE_SHIPMENT"),
                key("t24n-list"));
        assertTrue(ticketList.path("data").path("data").path("total").asInt() >= 1);
        String anomalyId = jdbcTemplate.queryForObject(
                "SELECT id FROM anomaly_tickets WHERE store_id = ? AND order_id = ? "
                        + "AND anomaly_type = 'LATE_SHIPMENT'", String.class, store,
                lateOrder.orderId());
        JsonNode context = invokeOk(token, run, "get_anomaly_context",
                Map.of("anomaly_id", anomalyId), key("t24n-ctx"));
        assertEquals(anomalyId, context.path("data").path("data").path("anomaly_id").asText());
        assertEquals(lateOrder.orderId(), context.path("data").path("data").path("order_id").asText());
        JsonNode verify = invokeOk(token, run, "verify_anomaly_result",
                Map.of("anomaly_id", anomalyId), key("t24n-verify"));
        assertEquals(false, verify.path("data").path("data").path("verified").asBoolean());
        assertEquals(true, verify.path("data").path("data").path("condition_active").asBoolean());

        Map<String, Object> plan = TestHttpSupport.map("steps", List.of(TestHttpSupport.map(
                "action_type", "EXPEDITE_WAREHOUSE", "params", Map.of(), "reason", "催仓")));
        JsonNode saved = invokeOk(token, run, "save_anomaly_plan",
                TestHttpSupport.map("anomaly_id", anomalyId, "plan_json", plan), key("t24n-plan"));
        assertEquals("OK", saved.path("data").path("status").asText());
        String savedPlan = jdbcTemplate.queryForObject(
                "SELECT plan_json FROM anomaly_tickets WHERE id = ?", String.class, anomalyId);
        assertTrue(savedPlan.contains("EXPEDITE_WAREHOUSE"));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ANOMALY_PLAN_SAVED' AND biz_id = ?", store, anomalyId));

        JsonNode expedite = invokeOk(token, run, "expedite_warehouse",
                TestHttpSupport.map("order_id", lateOrder.orderId(), "anomaly_id", anomalyId,
                        "reason", "尽快发货"), key("t24n-expedite"));
        assertEquals("WAITING_HUMAN", expedite.path("data").path("status").asText());
        String expediteApproval = expedite.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                expediteApproval));
        assertEquals(0, countRows("SELECT COUNT(*) FROM notifications WHERE store_id = ? "
                + "AND notification_type = 'EXPEDITE_WAREHOUSE'", store));
        assertEquals("EXECUTED", confirm(store, admin, expediteApproval, key("t24n-exp-cf"), null)
                .getBody().path("data").path("status").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM notifications WHERE store_id = ? "
                + "AND notification_type = 'EXPEDITE_WAREHOUSE'", store));
        assertEquals(1, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ? "
                + "AND action_type = 'EXPEDITE_WAREHOUSE' AND status = 'EXECUTED'", anomalyId));

        JsonNode contact = invokeOk(token, run, "contact_customer",
                TestHttpSupport.map("order_id", lateOrder.orderId(), "anomaly_id", anomalyId,
                        "content", "您好，您的订单正在加急处理"), key("t24n-contact"));
        assertEquals("WAITING_HUMAN", contact.path("data").path("status").asText());
        String contactApproval = contact.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                contactApproval));
        assertEquals(0, countRows("SELECT COUNT(*) FROM notifications WHERE store_id = ? "
                + "AND notification_type = 'CUSTOMER_CONTACT'", store));
        assertEquals("EXECUTED", confirm(store, admin, contactApproval, key("t24n-con-cf"), null)
                .getBody().path("data").path("status").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM notifications WHERE store_id = ? "
                + "AND notification_type = 'CUSTOMER_CONTACT'", store));
        assertEquals(1, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ? "
                + "AND action_type = 'CONTACT_CUSTOMER' AND status = 'EXECUTED'", anomalyId));

        JsonNode risk = invokeOk(token, run, "mark_order_risk",
                TestHttpSupport.map("order_id", lateOrder.orderId(), "risk_level", "HIGH",
                        "reason", "异常订单风险"), key("t24n-risk"));
        assertEquals("WAITING_HUMAN", risk.path("data").path("status").asText());
        String riskApproval = risk.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                riskApproval));
        assertEquals("NONE", jdbcTemplate.queryForObject(
                "SELECT risk_level FROM orders WHERE id = ?", String.class, lateOrder.orderId()));
        assertEquals("EXECUTED", confirm(store, admin, riskApproval, key("t24n-risk-cf"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("HIGH", jdbcTemplate.queryForObject(
                "SELECT risk_level FROM orders WHERE id = ?", String.class, lateOrder.orderId()));
        assertEquals(1, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ? "
                + "AND action_type = 'MARK_ORDER_RISK' AND status = 'EXECUTED'", anomalyId));

        JsonNode closed = invokeOk(token, run, "close_anomaly",
                TestHttpSupport.map("anomaly_id", anomalyId, "reason", "人工确认处理完毕"),
                key("t24n-close"));
        assertEquals("CLOSED", closed.path("data").path("data").path("status").asText());
        Map<String, Object> ticketRow = jdbcTemplate.queryForMap(
                "SELECT status, closed_at, close_reason, plan_json FROM anomaly_tickets WHERE id = ?",
                anomalyId);
        assertEquals("CLOSED", ticketRow.get("status"));
        assertNotNull(ticketRow.get("closed_at"));
        assertEquals("人工确认处理完毕", ticketRow.get("close_reason"));
        assertTrue(String.valueOf(ticketRow.get("plan_json")).contains("EXPEDITE_WAREHOUSE"));
    }

    @Test
    void marketingWorkflowToolsCreatePlansPublishAndRunTransitions() {
        TestUser admin = newDirectUser("t24m_admin", "管理员");
        String store = newStore(admin, "T24 Marketing Store");
        TestUser ops = newMember(store, "t24m_ops", "OPS", "运营");
        TestUser approver = newMember(store, "t24m_appr", "APPROVER", "审批人");
        String categoryId = newCategory("t24mcat");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_t24m_" + suffix(),
                "T24营销商品", 1000, 400);
        jdbcTemplate.update("UPDATE products SET status = 'ONLINE' WHERE id = ?",
                product.productId());
        setInventoryDirect(store, product.skuId(), 100, 0, 0);
        String run = UuidV7.nextString();
        String token = delegate(ops, store, run);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);

        Map<String, Object> flashArgs = new LinkedHashMap<>();
        flashArgs.put("name", "T24秒杀活动");
        flashArgs.put("start_at", now.plusHours(1).toInstant(ZoneOffset.UTC).toString());
        flashArgs.put("end_at", now.plusHours(3).toInstant(ZoneOffset.UTC).toString());
        flashArgs.put("items", List.of(TestHttpSupport.map("sku_id", product.skuId(),
                "sale_price_cents", 800, "activity_stock", 5, "per_user_limit", 1,
                "allow_coupon", true)));
        String flashIdemKey = key("t24m-flash");
        JsonNode flash = invokeOk(token, run, "create_flash_sale_plan", flashArgs, flashIdemKey);
        String activityId = flash.path("data").path("data").path("id").asText();
        assertEquals("DRAFT", flash.path("data").path("data").path("status").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'FLASH_SALE_CREATED' AND biz_id = ?", store, activityId));
        String activityItemId = jdbcTemplate.queryForObject(
                "SELECT id FROM flash_sale_items WHERE activity_id = ?", String.class, activityId);
        JsonNode flashReplay = invokeOk(token, run, "create_flash_sale_plan", flashArgs,
                flashIdemKey);
        assertEquals(activityId, flashReplay.path("data").path("data").path("id").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM flash_sale_activities WHERE store_id = ?",
                store));

        JsonNode candidates = invokeOk(token, run, "list_flash_sale_candidates",
                TestHttpSupport.map("keyword", "T24营销商品"), key("t24m-cand"));
        boolean foundCandidate = false;
        for (JsonNode item : candidates.path("data").path("data").path("items")) {
            if (product.productId().equals(item.path("product_id").asText())) {
                foundCandidate = true;
            }
        }
        assertTrue(foundCandidate, candidates.toString());
        JsonNode flashPerf = invokeOk(token, run, "get_flash_sale_performance",
                TestHttpSupport.map("activity_id", activityId,
                        "from", now.minusHours(1).toInstant(ZoneOffset.UTC).toString(),
                        "to", now.plusHours(4).toInstant(ZoneOffset.UTC).toString()),
                key("t24m-fperf"));
        assertEquals(activityId, flashPerf.path("data").path("data").path("activity_id").asText());
        assertTrue(flashPerf.path("data").path("data").has("range_statistics"));

        JsonNode flashPublish = invokeOk(token, run, "propose_flash_sale_publish",
                Map.of("activity_id", activityId), key("t24m-fpub"));
        assertEquals("WAITING_HUMAN", flashPublish.path("data").path("status").asText());
        String flashPublishApproval = flashPublish.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                flashPublishApproval));
        assertEquals("PENDING_REVIEW", jdbcTemplate.queryForObject(
                "SELECT status FROM flash_sale_activities WHERE id = ?", String.class, activityId));
        assertEquals("EXECUTED", approve(store, approver, flashPublishApproval,
                key("t24m-fpub-ap"), null).getBody().path("data").path("status").asText());
        assertEquals("SCHEDULED", jdbcTemplate.queryForObject(
                "SELECT status FROM flash_sale_activities WHERE id = ?", String.class, activityId));
        assertEquals(5L, jdbcTemplate.queryForObject(
                "SELECT locked FROM inventory WHERE store_id = ? AND sku_id = ?", Long.class,
                store, product.skuId()));

        JsonNode stockIncrease = invokeOk(token, run, "propose_flash_sale_stock_increase",
                TestHttpSupport.map("activity_id", activityId,
                        "items", List.of(TestHttpSupport.map("activity_item_id", activityItemId,
                                "delta", 2))), key("t24m-fstock"));
        assertEquals("WAITING_HUMAN", stockIncrease.path("data").path("status").asText());
        String stockApproval = stockIncrease.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                stockApproval));
        assertEquals(5, jdbcTemplate.queryForObject(
                "SELECT activity_stock FROM flash_sale_items WHERE id = ?", Integer.class,
                activityItemId));
        assertEquals("EXECUTED", approve(store, approver, stockApproval, key("t24m-fstock-ap"), null)
                .getBody().path("data").path("status").asText());
        assertEquals(7, jdbcTemplate.queryForObject(
                "SELECT activity_stock FROM flash_sale_items WHERE id = ?", Integer.class,
                activityItemId));
        assertEquals(7L, jdbcTemplate.queryForObject(
                "SELECT locked FROM inventory WHERE store_id = ? AND sku_id = ?", Long.class,
                store, product.skuId()));

        jdbcTemplate.update("UPDATE flash_sale_activities SET status = 'ACTIVE', "
                + "version = version + 1 WHERE id = ?", activityId);
        JsonNode pauseFlash = invokeOk(token, run, "pause_flash_sale",
                Map.of("activity_id", activityId), key("t24m-fpause"));
        assertEquals("WAITING_HUMAN", pauseFlash.path("data").path("status").asText());
        String pauseFlashApproval = pauseFlash.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                pauseFlashApproval));
        assertEquals("ACTIVE", jdbcTemplate.queryForObject(
                "SELECT status FROM flash_sale_activities WHERE id = ?", String.class, activityId));
        assertEquals("EXECUTED", confirm(store, admin, pauseFlashApproval, key("t24m-fpause-cf"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("PAUSED", jdbcTemplate.queryForObject(
                "SELECT status FROM flash_sale_activities WHERE id = ?", String.class, activityId));
        JsonNode resumeFlash = invokeOk(token, run, "resume_flash_sale",
                Map.of("activity_id", activityId), key("t24m-fresume"));
        assertEquals("WAITING_HUMAN", resumeFlash.path("data").path("status").asText());
        String resumeFlashApproval = resumeFlash.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                resumeFlashApproval));
        assertEquals("EXECUTED", confirm(store, admin, resumeFlashApproval,
                key("t24m-fresume-cf"), null).getBody().path("data").path("status").asText());
        assertEquals("ACTIVE", jdbcTemplate.queryForObject(
                "SELECT status FROM flash_sale_activities WHERE id = ?", String.class, activityId));
        JsonNode endFlash = invokeOk(token, run, "end_flash_sale",
                Map.of("activity_id", activityId), key("t24m-fend"));
        assertEquals("WAITING_HUMAN", endFlash.path("data").path("status").asText());
        String endFlashApproval = endFlash.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                endFlashApproval));
        assertEquals("EXECUTED", confirm(store, admin, endFlashApproval, key("t24m-fend-cf"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("ENDED", jdbcTemplate.queryForObject(
                "SELECT status FROM flash_sale_activities WHERE id = ?", String.class, activityId));

        Map<String, Object> couponArgs = new LinkedHashMap<>();
        couponArgs.put("name", "T24优惠券");
        couponArgs.put("coupon_type", "AMOUNT_OFF");
        couponArgs.put("threshold_cents", 1000);
        couponArgs.put("discount_amount_cents", 100);
        couponArgs.put("scope_type", "ALL_STORE_PRODUCTS");
        couponArgs.put("total_quantity", 20);
        couponArgs.put("per_user_limit", 1);
        couponArgs.put("claim_start_at", now.minusHours(1).toInstant(ZoneOffset.UTC).toString());
        couponArgs.put("claim_end_at", now.plusDays(2).toInstant(ZoneOffset.UTC).toString());
        couponArgs.put("use_start_at", now.minusHours(1).toInstant(ZoneOffset.UTC).toString());
        couponArgs.put("use_end_at", now.plusDays(2).toInstant(ZoneOffset.UTC).toString());
        String couponIdemKey = key("t24m-coupon");
        JsonNode coupon = invokeOk(token, run, "create_coupon_plan", couponArgs, couponIdemKey);
        String couponId = coupon.path("data").path("data").path("id").asText();
        assertEquals("DRAFT", coupon.path("data").path("data").path("status").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'COUPON_CREATED' AND biz_id = ?", store, couponId));
        JsonNode couponReplay = invokeOk(token, run, "create_coupon_plan", couponArgs,
                couponIdemKey);
        assertEquals(couponId, couponReplay.path("data").path("data").path("id").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM coupons WHERE store_id = ?", store));
        JsonNode couponPerf = invokeOk(token, run, "analyze_coupon_performance",
                TestHttpSupport.map("coupon_id", couponId,
                        "from", now.minusDays(1).toInstant(ZoneOffset.UTC).toString(),
                        "to", now.plusDays(1).toInstant(ZoneOffset.UTC).toString()),
                key("t24m-cperf"));
        assertEquals(couponId, couponPerf.path("data").path("data").path("coupon_id").asText());
        assertTrue(couponPerf.path("data").path("data").has("range_statistics"));
        JsonNode risk = invokeOk(token, run, "check_promotion_risk",
                Map.of("coupon_id", couponId), key("t24m-risk"));
        assertEquals("OK", risk.path("data").path("status").asText());

        JsonNode couponPublish = invokeOk(token, run, "propose_coupon_publish",
                Map.of("coupon_id", couponId), key("t24m-cpub"));
        assertEquals("WAITING_HUMAN", couponPublish.path("data").path("status").asText());
        String couponPublishApproval = couponPublish.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                couponPublishApproval));
        assertEquals("PENDING_REVIEW", jdbcTemplate.queryForObject(
                "SELECT status FROM coupons WHERE id = ?", String.class, couponId));
        assertEquals("EXECUTED", approve(store, approver, couponPublishApproval,
                key("t24m-cpub-ap"), null).getBody().path("data").path("status").asText());
        assertEquals("ACTIVE", jdbcTemplate.queryForObject(
                "SELECT status FROM coupons WHERE id = ?", String.class, couponId));

        JsonNode qty = invokeOk(token, run, "propose_coupon_quantity_increase",
                TestHttpSupport.map("coupon_id", couponId, "delta", 5), key("t24m-qty"));
        assertEquals("WAITING_HUMAN", qty.path("data").path("status").asText());
        String qtyApproval = qty.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                qtyApproval));
        assertEquals(20, jdbcTemplate.queryForObject(
                "SELECT total_quantity FROM coupons WHERE id = ?", Integer.class, couponId));
        assertEquals("EXECUTED", approve(store, approver, qtyApproval, key("t24m-qty-ap"), null)
                .getBody().path("data").path("status").asText());
        assertEquals(25, jdbcTemplate.queryForObject(
                "SELECT total_quantity FROM coupons WHERE id = ?", Integer.class, couponId));

        JsonNode pauseCoupon = invokeOk(token, run, "pause_coupon",
                Map.of("coupon_id", couponId), key("t24m-cpause"));
        assertEquals("WAITING_HUMAN", pauseCoupon.path("data").path("status").asText());
        String pauseCouponApproval = pauseCoupon.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                pauseCouponApproval));
        assertEquals("EXECUTED", confirm(store, admin, pauseCouponApproval, key("t24m-cpause-cf"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("PAUSED", jdbcTemplate.queryForObject(
                "SELECT status FROM coupons WHERE id = ?", String.class, couponId));
        JsonNode resumeCoupon = invokeOk(token, run, "resume_coupon",
                Map.of("coupon_id", couponId), key("t24m-cresume"));
        assertEquals("WAITING_HUMAN", resumeCoupon.path("data").path("status").asText());
        String resumeCouponApproval = resumeCoupon.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                resumeCouponApproval));
        assertEquals("EXECUTED", confirm(store, admin, resumeCouponApproval,
                key("t24m-cresume-cf"), null).getBody().path("data").path("status").asText());
        assertEquals("ACTIVE", jdbcTemplate.queryForObject(
                "SELECT status FROM coupons WHERE id = ?", String.class, couponId));
        JsonNode endCoupon = invokeOk(token, run, "end_coupon",
                Map.of("coupon_id", couponId), key("t24m-cend"));
        assertEquals("WAITING_HUMAN", endCoupon.path("data").path("status").asText());
        String endCouponApproval = endCoupon.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                endCouponApproval));
        assertEquals("EXECUTED", confirm(store, admin, endCouponApproval, key("t24m-cend-cf"), null)
                .getBody().path("data").path("status").asText());
        assertEquals("ENDED", jdbcTemplate.queryForObject(
                "SELECT status FROM coupons WHERE id = ?", String.class, couponId));
    }

    private String delegate(TestUser user, String storeId, String runId) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        headers.setBearerAuth(user.token());
        headers.set("X-Service-Token", SERVICE_TOKEN);
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate,
                url("/api/internal/auth/delegation"),
                TestHttpSupport.map("store_id", storeId, "run_id", runId), headers);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        return response.getBody().path("data").path("delegation_token").asText();
    }

    private JsonNode invokeOk(String token, String runId, String tool, Map<String, Object> args,
                              String idemKey) {
        ResponseEntity<JsonNode> response = invokeRaw(token, runId, tool, args, idemKey);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertEquals("OK", response.getBody().path("code").asText(), String.valueOf(response.getBody()));
        return response.getBody();
    }

    private ResponseEntity<JsonNode> invokeRaw(String token, String runId, String tool,
                                               Map<String, Object> args, String idemKey) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        headers.setBearerAuth(token);
        headers.set("X-Service-Token", SERVICE_TOKEN);
        headers.set("X-Agent-Run-Id", runId);
        headers.set("X-Trace-Id", "trace-t24-" + suffix());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tool_name", tool);
        body.put("args", args);
        body.put("run_id", runId);
        body.put("step_id", "step-1");
        body.put("call_id", "call-" + suffix());
        body.put("idempotency_key", idemKey);
        return TestHttpSupport.post(restTemplate, url("/api/internal/tools/invoke"), body, headers);
    }

    private static String key(String prefix) {
        return prefix + "-" + suffix() + "-" + suffix();
    }

    private static String suffix() {
        return UuidV7.nextString().substring(0, 8);
    }
}
