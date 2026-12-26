package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.Batch2TestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "shopops.test.mock-action-handlers=false")
class AdsOpsIT extends Batch2TestBase {

    @Test
    void campaignCrudTargetResumePermissions() {
        TestUser admin = newDirectUser("adc_admin", "管理员");
        String store = newStore(admin, "Ads CRUD Store");
        TestUser ops = newMember(store, "adc_ops", "OPS", "运营");
        TestUser cs = newMember(store, "adc_cs", "CS", "客服");
        String categoryId = newCategory("adcrud");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_adc_1", "广告商品一", 1000, 400);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("product_id", product.productId());
        body.put("name", "冬季推广");
        body.put("budget_cents", 10000);
        body.put("target_roas", 2.5);
        body.put("start_at", "2026-12-26T00:00:00Z");
        body.put("end_at", "2027-01-10T00:00:00Z");
        ResponseEntity<JsonNode> created = opsPost(store, ops, "/api/ops/ad-campaigns", body);
        assertEquals(201, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode campaign = created.getBody().path("data");
        String campaignId = campaign.path("id").asText();
        assertEquals("DRAFT", campaign.path("status").asText());
        assertEquals(10000, campaign.path("budget_cents").asLong());
        assertEquals(2.5, campaign.path("target_roas").asDouble(), 0.0001);
        assertEquals(product.productId(), campaign.path("product_id").asText());
        assertEquals(0, campaign.path("version").asLong());
        assertEquals(403, opsPost(store, cs, "/api/ops/ad-campaigns", body).getStatusCode().value());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'AD_CAMPAIGN_CREATED' AND biz_id = ?", store, campaignId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'ad.campaign.changed' AND aggregate_id = ?", store, campaignId));

        JsonNode list = opsGet(store, cs, "/api/ops/ad-campaigns?status=DRAFT&product_id="
                + product.productId() + "&sort=-created_at").getBody().path("data");
        assertEquals(1, list.path("total").asInt());
        assertEquals(campaignId, list.path("items").get(0).path("id").asText());
        assertEquals(400, opsGet(store, ops, "/api/ops/ad-campaigns?status=BAD")
                .getStatusCode().value());
        JsonNode detail = opsGet(store, ops, "/api/ops/ad-campaigns/" + campaignId)
                .getBody().path("data");
        assertEquals("DRAFT", detail.path("status").asText());
        assertTrue(detail.path("metrics_summary").isObject());
        assertTrue(detail.path("anomalies").isArray());

        JsonNode target = opsGet(store, ops, "/api/ops/ad-campaigns/" + campaignId + "/target")
                .getBody().path("data");
        assertEquals(campaignId, target.path("campaign_id").asText());
        assertEquals(2.5, target.path("target_roas").asDouble(), 0.0001);
        assertEquals(2.5, target.path("effective_target_roas").asDouble(), 0.0001);
        assertEquals("CAMPAIGN", target.path("source").asText());
        assertEquals(0, target.path("version").asLong());

        Map<String, Object> noTarget = new LinkedHashMap<>(body);
        noTarget.remove("target_roas");
        noTarget.put("name", "默认目标活动");
        ResponseEntity<JsonNode> second = opsPost(store, ops, "/api/ops/ad-campaigns", noTarget);
        assertEquals(201, second.getStatusCode().value(), String.valueOf(second.getBody()));
        String secondId = second.getBody().path("data").path("id").asText();
        JsonNode defaultTarget = opsGet(store, ops, "/api/ops/ad-campaigns/" + secondId + "/target")
                .getBody().path("data");
        assertTrue(defaultTarget.path("target_roas").isNull());
        assertEquals(2.0, defaultTarget.path("effective_target_roas").asDouble(), 0.0001);
        assertEquals("STORE_DEFAULT", defaultTarget.path("source").asText());

        ResponseEntity<JsonNode> targetUpdated = opsPut(store, ops,
                "/api/ops/ad-campaigns/" + campaignId + "/target", Map.of("target_roas", 3.0));
        assertEquals(200, targetUpdated.getStatusCode().value(), String.valueOf(targetUpdated.getBody()));
        assertEquals(3.0, targetUpdated.getBody().path("data").path("target_roas").asDouble(), 0.0001);
        assertEquals(1, targetUpdated.getBody().path("data").path("version").asLong());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'AD_CAMPAIGN_TARGET_ROAS_UPDATED' AND biz_id = ?", store, campaignId));
        assertEquals(400, opsPut(store, ops, "/api/ops/ad-campaigns/" + campaignId + "/target",
                Map.of("target_roas", -1)).getStatusCode().value());
        assertEquals(403, opsPut(store, cs, "/api/ops/ad-campaigns/" + campaignId + "/target",
                Map.of("target_roas", 4.0)).getStatusCode().value());

        ResponseEntity<JsonNode> resumeDraft = opsPost(store, ops,
                "/api/ops/ad-campaigns/" + campaignId + "/resume", null);
        assertEquals(409, resumeDraft.getStatusCode().value(), String.valueOf(resumeDraft.getBody()));
        assertEquals("STATE_CONFLICT", resumeDraft.getBody().path("code").asText());
        jdbcTemplate.update("UPDATE ad_campaigns SET status = 'PAUSED' WHERE id = ?", campaignId);
        ResponseEntity<JsonNode> resumed = opsPost(store, ops,
                "/api/ops/ad-campaigns/" + campaignId + "/resume", null);
        assertEquals(200, resumed.getStatusCode().value(), String.valueOf(resumed.getBody()));
        assertEquals("ACTIVE", resumed.getBody().path("data").path("status").asText());
        assertEquals(10000, resumed.getBody().path("data").path("budget_cents").asLong());
        assertEquals(2, resumed.getBody().path("data").path("version").asLong());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'AD_CAMPAIGN_RESUMED' AND biz_id = ?", store, campaignId));

        TestUser otherAdmin = newDirectUser("adc_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Ads Store");
        assertEquals(403, opsGet(otherStore, otherAdmin,
                "/api/ops/ad-campaigns/" + campaignId).getStatusCode().value());
        assertEquals(403, opsGet(otherStore, otherAdmin,
                "/api/ops/ad-campaigns/" + campaignId + "/target").getStatusCode().value());
        assertEquals(403, opsPut(otherStore, otherAdmin,
                "/api/ops/ad-campaigns/" + campaignId + "/target",
                Map.of("target_roas", 5.0)).getStatusCode().value());
        assertEquals(403, opsPost(otherStore, otherAdmin,
                "/api/ops/ad-campaigns/" + campaignId + "/resume", null).getStatusCode().value());
        assertTrue(countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store) >= 4);
    }

    @Test
    void adActionApprovalsPauseBudgetResumeAndVersionConflict() {
        TestUser admin = newDirectUser("ada_admin", "管理员");
        String store = newStore(admin, "Ads Action Store");
        TestUser ops = newMember(store, "ada_ops", "OPS", "运营");
        TestUser approver = newMember(store, "ada_appr", "APPROVER", "审批人");
        String categoryId = newCategory("adaction");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_ada_1", "广告动作商品", 1000, 400);
        String campaignId = insertAdCampaignDirect(store, product.productId(), "动作活动", "ACTIVE", 10000);

        ResponseEntity<JsonNode> pauseProposal = propose(store, ops, key("pause"),
                "PAUSE_AD_CAMPAIGN", "APPROVAL", Map.of("campaign_id", campaignId), "暂停", null);
        assertEquals(202, pauseProposal.getStatusCode().value(), String.valueOf(pauseProposal.getBody()));
        String pauseApproval = pauseProposal.getBody().path("data").path("approval_id").asText();
        assertEquals("ACTIVE", campaignStatus(campaignId));
        ResponseEntity<JsonNode> paused = approve(store, approver, pauseApproval, key("pauseappr"), "同意暂停");
        assertEquals(200, paused.getStatusCode().value(), String.valueOf(paused.getBody()));
        assertEquals("EXECUTED", paused.getBody().path("data").path("status").asText());
        assertEquals("PAUSED", campaignStatus(campaignId));
        assertEquals(10000L, campaignBudget(campaignId));
        assertEquals(1L, campaignVersion(campaignId));
        assertEquals(pauseApproval, jdbcTemplate.queryForObject(
                "SELECT approval_id FROM ad_campaigns WHERE id = ?", String.class, campaignId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'AD_CAMPAIGN_PAUSED' AND biz_id = ?", store, campaignId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'ad.campaign.changed' AND aggregate_id = ? "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) = 'PAUSED'",
                store, campaignId));

        ResponseEntity<JsonNode> budgetProposal = propose(store, ops, key("budget"),
                "UPDATE_AD_CAMPAIGN_BUDGET", "APPROVAL",
                Map.of("campaign_id", campaignId, "new_budget_cents", 20000), "调预算", null);
        assertEquals(202, budgetProposal.getStatusCode().value(), String.valueOf(budgetProposal.getBody()));
        String budgetApproval = budgetProposal.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> budgetApplied = approve(store, approver, budgetApproval,
                key("budgetappr"), "同意调预算");
        assertEquals(200, budgetApplied.getStatusCode().value(), String.valueOf(budgetApplied.getBody()));
        assertEquals("PAUSED", campaignStatus(campaignId));
        assertEquals(20000L, campaignBudget(campaignId));
        assertEquals(2L, campaignVersion(campaignId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'AD_CAMPAIGN_BUDGET_UPDATED' AND biz_id = ?", store, campaignId));

        ResponseEntity<JsonNode> resumeProposal = propose(store, ops, key("resume"),
                "RESUME_AD_CAMPAIGN", "CONFIRMATION", Map.of("campaign_id", campaignId), "恢复", null);
        assertEquals(202, resumeProposal.getStatusCode().value(), String.valueOf(resumeProposal.getBody()));
        String resumeApproval = resumeProposal.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> resumed = confirm(store, approver, resumeApproval, key("resumeconf"), "确认恢复");
        assertEquals(200, resumed.getStatusCode().value(), String.valueOf(resumed.getBody()));
        assertEquals("EXECUTED", resumed.getBody().path("data").path("status").asText());
        assertEquals("ACTIVE", campaignStatus(campaignId));
        assertEquals(20000L, campaignBudget(campaignId));
        assertEquals(3L, campaignVersion(campaignId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'AD_CAMPAIGN_RESUMED' AND biz_id = ?", store, campaignId));

        ResponseEntity<JsonNode> conflictProposal = propose(store, ops, key("conflict"),
                "UPDATE_AD_CAMPAIGN_BUDGET", "APPROVAL",
                Map.of("campaign_id", campaignId, "new_budget_cents", 30000), "调预算", null);
        assertEquals(202, conflictProposal.getStatusCode().value());
        String conflictApproval = conflictProposal.getBody().path("data").path("approval_id").asText();
        jdbcTemplate.update("UPDATE ad_campaigns SET version = version + 1 WHERE id = ?", campaignId);
        ResponseEntity<JsonNode> conflictResult = approve(store, approver, conflictApproval,
                key("conflictappr"), "同意");
        assertEquals(409, conflictResult.getStatusCode().value(), String.valueOf(conflictResult.getBody()));
        assertEquals("VERSION_CONFLICT", conflictResult.getBody().path("code").asText());
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, conflictApproval));
        assertEquals(20000L, campaignBudget(campaignId));

        JsonNode catalog = getCatalog(store, ops).getBody().path("data").path("actions");
        for (String action : List.of("PAUSE_AD_CAMPAIGN", "UPDATE_AD_CAMPAIGN_BUDGET",
                "RESUME_AD_CAMPAIGN", "IMPORT_ADS_CSV")) {
            assertTrue(findAction(catalog, action).path("executor_available").asBoolean(), action);
        }
    }

    @Test
    void performanceMetricsFormulasAndZeroDenominators() {
        TestUser admin = newDirectUser("adp_admin", "管理员");
        String store = newStore(admin, "Ads Perf Store");
        TestUser ops = newMember(store, "adp_ops", "OPS", "运营");
        TestUser cs = newMember(store, "adp_cs", "CS", "客服");
        String categoryId = newCategory("adperf");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_adp_1", "广告指标商品", 1000, 400);
        String campaign1 = insertAdCampaignDirect(store, product.productId(), "指标活动一", "DRAFT", 10000);
        String campaign2 = insertAdCampaignDirect(store, product.productId(), "指标活动二", "DRAFT", 10000);
        insertAdMetric(store, campaign1, LocalDateTime.of(2026, 12, 20, 0, 0), 1000, 100, 10000, 10, 50000);
        insertAdMetric(store, campaign1, LocalDateTime.of(2026, 12, 21, 0, 0), 2000, 100, 20000, 10, 10000);
        insertAdMetric(store, campaign2, LocalDateTime.of(2026, 12, 21, 0, 0), 0, 0, 0, 0, 0);

        ResponseEntity<JsonNode> response = opsGet(store, cs,
                "/api/ops/ads/performance?from=2026-12-20&to=2026-12-21&campaign_id=" + campaign1
                        + "&metrics=ctr,cpc,cvr,roas");
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode data = response.getBody().path("data");
        assertEquals(2, data.path("items").size());
        JsonNode summary = data.path("summary");
        assertEquals(3000, summary.path("impressions").asLong());
        assertEquals(200, summary.path("clicks").asLong());
        assertEquals(30000, summary.path("spend_cents").asLong());
        assertEquals(20, summary.path("conversions").asLong());
        assertEquals(60000, summary.path("revenue_cents").asLong());
        assertEquals(200 / 3000.0, summary.path("ctr").asDouble(), 0.000001);
        assertEquals(150.0, summary.path("cpc").asDouble(), 0.000001);
        assertEquals(0.1, summary.path("cvr").asDouble(), 0.000001);
        assertEquals(2.0, summary.path("roas").asDouble(), 0.000001);
        assertEquals("PLATFORM_REPORTED", data.path("metric_scope").asText());
        assertFalse(data.path("reconciles_with_order_gmv").asBoolean());
        assertEquals(0, summary.path("flags").size());

        JsonNode zero = opsGet(store, ops,
                "/api/ops/ads/performance?campaign_id=" + campaign2).getBody().path("data");
        JsonNode zeroSummary = zero.path("summary");
        assertTrue(zeroSummary.path("ctr").isNull());
        assertTrue(zeroSummary.path("cpc").isNull());
        assertTrue(zeroSummary.path("cvr").isNull());
        assertTrue(zeroSummary.path("roas").isNull());
        assertTrue(zeroSummary.path("flags").toString().contains("NO_IMPRESSIONS"));
        assertTrue(zeroSummary.path("flags").toString().contains("NO_CLICKS"));
        assertTrue(zeroSummary.path("flags").toString().contains("NO_SPEND"));
        assertEquals("NO_IMPRESSIONS", zeroSummary.path("zero_denominator_flags")
                .path("ctr").asText());
        assertEquals("NO_CLICKS", zeroSummary.path("zero_denominator_flags")
                .path("cpc").asText());
        assertEquals("NO_SPEND", zeroSummary.path("zero_denominator_flags")
                .path("roas").asText());

        JsonNode byProduct = opsGet(store, ops,
                "/api/ops/ads/performance?product_id=" + product.productId()).getBody().path("data");
        assertEquals(3, byProduct.path("items").size());
        assertEquals(400, opsGet(store, ops, "/api/ops/ads/performance?metrics=bad")
                .getStatusCode().value());
        assertEquals(400, opsGet(store, ops, "/api/ops/ads/performance?campaign_id=bad")
                .getStatusCode().value());
    }

    @Test
    void adAnomalyFiveRulesDedupeAndMinSample() {
        TestUser admin = newDirectUser("adf_admin", "管理员");
        String store = newStore(admin, "Ads Finding Store");
        TestUser ops = newMember(store, "adf_ops", "OPS", "运营");
        String categoryId = newCategory("adfinding");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_adf_1", "异常广告商品", 1000, 400);
        String noConv = insertAdCampaignDirect(store, product.productId(), "无转化活动", "DRAFT", 10000);
        String lowRoas = insertAdCampaignDirect(store, product.productId(), "低ROAS活动", "DRAFT", 10000);
        String ctrDrop = insertAdCampaignDirect(store, product.productId(), "CTR活动", "DRAFT", 10000);
        String cpcSpike = insertAdCampaignDirect(store, product.productId(), "CPC活动", "DRAFT", 10000);
        String outStock = insertAdCampaignDirect(store, product.productId(), "缺货活动", "ACTIVE", 10000);
        String minSample = insertAdCampaignDirect(store, product.productId(), "小样本活动", "DRAFT", 10000);
        jdbcTemplate.update("UPDATE ad_campaigns SET target_roas = 0 WHERE id IN (?, ?, ?)",
                noConv, ctrDrop, cpcSpike);
        jdbcTemplate.update("UPDATE ad_campaigns SET target_roas = 2.0 WHERE id = ?", lowRoas);

        for (int i = 0; i < 3; i++) {
            insertAdMetric(store, noConv, LocalDateTime.of(2026, 12, 23 + i, 0, 0),
                    1000, 10, 20000, 0, 0);
        }
        for (int i = 0; i < 3; i++) {
            insertAdMetric(store, lowRoas, LocalDateTime.of(2026, 12, 23 + i, 0, 0),
                    1000, 10, 1000, 1, 1000);
        }
        for (int i = 0; i < 7; i++) {
            insertAdMetric(store, ctrDrop, LocalDateTime.of(2026, 12, 18 + i, 0, 0),
                    200, 20, 1000, 1, 0);
        }
        insertAdMetric(store, ctrDrop, LocalDateTime.of(2026, 12, 25, 0, 0), 1000, 30, 1000, 1, 0);
        for (int i = 0; i < 7; i++) {
            insertAdMetric(store, cpcSpike, LocalDateTime.of(2026, 12, 18 + i, 0, 0),
                    1000, 50, 5000, 1, 0);
        }
        insertAdMetric(store, cpcSpike, LocalDateTime.of(2026, 12, 25, 0, 0), 1000, 100, 20000, 1, 0);
        insertAdMetric(store, minSample, LocalDateTime.of(2026, 12, 25, 0, 0), 100, 0, 1000, 1, 0);

        JsonNode list = opsGet(store, ops,
                "/api/ops/ads/anomalies?page=1&page_size=100&sort=-created_at").getBody().path("data");
        assertEquals(5, list.path("total").asInt(), String.valueOf(list));
        assertEquals("NO_CONVERSION_SPEND", findingType(list, noConv));
        assertEquals("LOW_ROAS", findingType(list, lowRoas));
        assertEquals("CTR_DROP", findingType(list, ctrDrop));
        assertEquals("CPC_SPIKE", findingType(list, cpcSpike));
        assertEquals("OUT_OF_STOCK_AD", findingType(list, outStock));
        assertEquals(0, opsGet(store, ops,
                "/api/ops/ads/anomalies?campaign_id=" + minSample).getBody()
                .path("data").path("total").asInt());

        JsonNode noConvFinding = finding(list, noConv, "NO_CONVERSION_SPEND");
        JsonNode evidence = noConvFinding.path("evidence_json");
        assertEquals(3, evidence.path("days_count").asInt());
        assertTrue(evidence.path("spend_cents").asLong() >= 50000);
        assertTrue(evidence.path("calculated_at").isTextual());
        assertTrue(evidence.path("threshold_version").isTextual());
        assertTrue(evidence.has("current_value"));
        assertTrue(evidence.has("baseline_value"));
        assertTrue(evidence.has("sample_size"));
        assertEquals("HIGH", noConvFinding.path("severity").asText());
        JsonNode lowFinding = finding(list, lowRoas, "LOW_ROAS");
        assertEquals(2.0, lowFinding.path("evidence_json").path("effective_target_roas")
                .asDouble(), 0.0001);
        assertEquals(1.0, lowFinding.path("evidence_json").path("current_roas")
                .asDouble(), 0.0001);
        JsonNode ctrFinding = finding(list, ctrDrop, "CTR_DROP");
        assertTrue(ctrFinding.path("evidence_json").path("drop_ratio").asDouble() >= 0.5);
        JsonNode cpcFinding = finding(list, cpcSpike, "CPC_SPIKE");
        assertTrue(cpcFinding.path("evidence_json").path("spike_ratio").asDouble() >= 1.5);

        String noConvFindingId = noConvFinding.path("id").asText();
        JsonNode again = opsGet(store, ops, "/api/ops/ads/anomalies?campaign_id=" + noConv)
                .getBody().path("data");
        assertEquals(1, again.path("total").asInt());
        assertEquals(noConvFindingId, again.path("items").get(0).path("id").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM ad_anomaly_findings WHERE store_id = ? "
                + "AND campaign_id = ? AND anomaly_type = 'NO_CONVERSION_SPEND'", store, noConv));
        assertEquals(5, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'ad.anomaly.detected'", store));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'AD_ANOMALY_DETECTED' AND biz_id = ?", store, noConvFindingId));
        JsonNode filtered = opsGet(store, ops,
                "/api/ops/ads/anomalies?anomaly_type=LOW_ROAS&status=OPEN").getBody().path("data");
        assertEquals(1, filtered.path("total").asInt());
        assertEquals(400, opsGet(store, ops, "/api/ops/ads/anomalies?status=BAD")
                .getStatusCode().value());
    }

    @Test
    void adImportValidationModesIdempotencyRejectAndActionApproval() {
        TestUser admin = newDirectUser("adi_admin", "管理员");
        String store = newStore(admin, "Ads Import Store");
        TestUser ops = newMember(store, "adi_ops", "OPS", "运营");
        TestUser approver = newMember(store, "adi_appr", "APPROVER", "审批人");
        TestUser cs = newMember(store, "adi_cs", "CS", "客服");
        String categoryId = newCategory("adimport");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_adi_1", "导入广告商品", 1000, 400);
        String campaignId = insertAdCampaignDirect(store, product.productId(), "导入活动", "DRAFT", 10000);
        String header = "campaign_id,stat_date,impressions,clicks,spend_cents,conversions,revenue_cents\n";

        ResponseEntity<JsonNode> badHeader = uploadAdImport(store, ops, key("upbadhdr"),
                "bad.csv", "wrong,header\n1,2\n", "REJECT_DUPLICATE");
        assertEquals(422, badHeader.getStatusCode().value(), String.valueOf(badHeader.getBody()));
        assertEquals("FILE_INVALID", badHeader.getBody().path("code").asText());

        String invalidRows = header
                + "00000000-0000-0000-0000-000000000001,2026-12-20,100,10,1000,0,0\n"
                + campaignId + ",2026-12-20,100,200,1000,0,0\n";
        ResponseEntity<JsonNode> rejectedUpload = uploadAdImport(store, ops, key("upinvalid"),
                "invalid.csv", invalidRows, "REJECT_DUPLICATE");
        assertEquals(201, rejectedUpload.getStatusCode().value(), String.valueOf(rejectedUpload.getBody()));
        JsonNode rejectedBatch = rejectedUpload.getBody().path("data");
        assertEquals("REJECTED", rejectedBatch.path("status").asText());
        assertEquals(2, rejectedBatch.path("error_rows").asInt());
        assertEquals(2, rejectedBatch.path("errors").size());
        assertTrue(rejectedBatch.path("errors").toString().contains("CAMPAIGN_NOT_FOUND"));
        assertTrue(rejectedBatch.path("errors").toString().contains("CLICKS_EXCEED_IMPRESSIONS"));
        assertEquals(0, countRows("SELECT COUNT(*) FROM ad_metrics_daily WHERE store_id = ?", store));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'AD_IMPORT_BATCH_REJECTED' AND biz_id = ?", store,
                rejectedBatch.path("id").asText()));

        String valid1 = header
                + campaignId + ",2026-12-20,1000,100,10000,10,50000\n"
                + campaignId + ",2026-12-21,2000,200,20000,20,40000\n";
        ResponseEntity<JsonNode> upload1 = uploadAdImport(store, ops, key("up1"),
                "valid1.csv", valid1, "REJECT_DUPLICATE");
        assertEquals(201, upload1.getStatusCode().value(), String.valueOf(upload1.getBody()));
        JsonNode batch1 = upload1.getBody().path("data");
        String batch1Id = batch1.path("id").asText();
        assertEquals("READY", batch1.path("status").asText());
        assertEquals(2, batch1.path("total_rows").asInt());
        assertEquals(0, batch1.path("error_rows").asInt());
        assertEquals(0, countRows("SELECT COUNT(*) FROM ad_metrics_daily WHERE store_id = ?", store));
        ResponseEntity<JsonNode> sameFileAgain = uploadAdImport(store, ops, key("up1again"),
                "valid1.csv", valid1, "REJECT_DUPLICATE");
        assertEquals(201, sameFileAgain.getStatusCode().value());
        assertEquals(batch1Id, sameFileAgain.getBody().path("data").path("id").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM ad_import_batches WHERE store_id = ? "
                + "AND file_sha256 = (SELECT file_sha256 FROM ad_import_batches WHERE id = ?) "
                + "AND import_mode = 'REJECT_DUPLICATE'", store, batch1Id));
        assertEquals(400, opsGet(store, ops, "/api/ops/ads/imports?status=BAD")
                .getStatusCode().value());

        String applyPath1 = "/api/ops/ads/imports/" + batch1Id + "/apply";
        String applyKey1 = key("apply1");
        ResponseEntity<JsonNode> applied1 = opsPostKey(store, ops, applyPath1, null, applyKey1);
        assertEquals(200, applied1.getStatusCode().value(), String.valueOf(applied1.getBody()));
        assertEquals("APPLIED", applied1.getBody().path("data").path("status").asText());
        assertEquals(2, applied1.getBody().path("data").path("applied_rows").asInt());
        assertEquals(0, applied1.getBody().path("data").path("skipped_rows").asInt());
        assertFalse(applied1.getBody().path("data").path("finished_at").isNull());
        assertEquals(2, countRows("SELECT COUNT(*) FROM ad_metrics_daily WHERE store_id = ?", store));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'AD_IMPORT_APPLIED' AND biz_id = ?", store, batch1Id));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'ad.import.completed' AND aggregate_id = ?", store, batch1Id));
        ResponseEntity<JsonNode> replay = opsPostKey(store, ops, applyPath1, null, applyKey1);
        assertEquals(200, replay.getStatusCode().value());
        assertEquals("APPLIED", replay.getBody().path("data").path("status").asText());
        assertEquals(2, countRows("SELECT COUNT(*) FROM ad_metrics_daily WHERE store_id = ?", store));
        ResponseEntity<JsonNode> applyAgain = opsPostKey(store, ops, applyPath1, null, key("apply1b"));
        assertEquals(409, applyAgain.getStatusCode().value(), String.valueOf(applyAgain.getBody()));
        assertEquals("STATE_CONFLICT", applyAgain.getBody().path("code").asText());
        assertEquals(403, opsPostKey(store, cs, applyPath1, null, key("applycs"))
                .getStatusCode().value());

        String changed1 = header
                + campaignId + ",2026-12-20,1100,110,11000,11,55000\n"
                + campaignId + ",2026-12-21,2100,210,21000,21,42000\n";
        JsonNode overwriteBatch = uploadAdImport(store, ops, key("upover"),
                "overwrite.csv", changed1, "OVERWRITE").getBody().path("data");
        assertEquals("READY", overwriteBatch.path("status").asText());
        ResponseEntity<JsonNode> overwritten = opsPostKey(store, ops,
                "/api/ops/ads/imports/" + overwriteBatch.path("id").asText() + "/apply",
                null, key("applyover"));
        assertEquals(200, overwritten.getStatusCode().value(), String.valueOf(overwritten.getBody()));
        assertEquals("APPLIED", overwritten.getBody().path("data").path("status").asText());
        assertEquals(2, overwritten.getBody().path("data").path("applied_rows").asInt());
        assertEquals(1100L, jdbcTemplate.queryForObject(
                "SELECT impressions FROM ad_metrics_daily WHERE campaign_id = ? AND stat_date = '2026-12-20'",
                Long.class, campaignId));
        assertEquals(2, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'AD_METRIC_OVERWRITTEN'", store));

        JsonNode appendBatch = uploadAdImport(store, ops, key("upappend"),
                "append.csv", changed1, "APPEND_NEW_ONLY").getBody().path("data");
        ResponseEntity<JsonNode> appended = opsPostKey(store, ops,
                "/api/ops/ads/imports/" + appendBatch.path("id").asText() + "/apply",
                null, key("applyappend"));
        assertEquals(200, appended.getStatusCode().value(), String.valueOf(appended.getBody()));
        assertEquals("APPLIED", appended.getBody().path("data").path("status").asText());
        assertEquals(0, appended.getBody().path("data").path("applied_rows").asInt());
        assertEquals(2, appended.getBody().path("data").path("skipped_rows").asInt());

        String conflictCsv = header
                + campaignId + ",2026-12-20,1200,120,12000,12,60000\n";
        JsonNode conflictBatch = uploadAdImport(store, ops, key("upconflict"),
                "conflict.csv", conflictCsv, "REJECT_DUPLICATE").getBody().path("data");
        ResponseEntity<JsonNode> conflictApplied = opsPostKey(store, ops,
                "/api/ops/ads/imports/" + conflictBatch.path("id").asText() + "/apply",
                null, key("applyconflict"));
        assertEquals(200, conflictApplied.getStatusCode().value(),
                String.valueOf(conflictApplied.getBody()));
        assertEquals("REJECTED", conflictApplied.getBody().path("data").path("status").asText());
        assertEquals(1, conflictApplied.getBody().path("data").path("error_rows").asInt());
        assertEquals("DUPLICATE_ROW", conflictApplied.getBody().path("data").path("errors")
                .get(0).path("error_code").asText());
        assertEquals(1100L, jdbcTemplate.queryForObject(
                "SELECT impressions FROM ad_metrics_daily WHERE campaign_id = ? AND stat_date = '2026-12-20'",
                Long.class, campaignId));

        String rejectCsv = header
                + campaignId + ",2026-12-22,1000,100,10000,10,50000\n";
        JsonNode rejectBatch = uploadAdImport(store, ops, key("upreject"),
                "reject.csv", rejectCsv, "APPEND_NEW_ONLY").getBody().path("data");
        String rejectBatchId = rejectBatch.path("id").asText();
        assertEquals(400, opsPost(store, ops, "/api/ops/ads/imports/" + rejectBatchId + "/reject",
                Map.of("reason", " ")).getStatusCode().value());
        ResponseEntity<JsonNode> rejectedManual = opsPost(store, ops,
                "/api/ops/ads/imports/" + rejectBatchId + "/reject", Map.of("reason", "人工拒绝"));
        assertEquals(200, rejectedManual.getStatusCode().value(),
                String.valueOf(rejectedManual.getBody()));
        assertEquals("REJECTED", rejectedManual.getBody().path("data").path("status").asText());
        assertFalse(rejectedManual.getBody().path("data").path("finished_at").isNull());
        assertEquals(409, opsPost(store, ops,
                "/api/ops/ads/imports/" + rejectBatchId + "/reject",
                Map.of("reason", "重复拒绝")).getStatusCode().value());

        String actionCsv = header
                + campaignId + ",2026-12-23,1000,100,10000,10,50000\n";
        JsonNode actionBatch = uploadAdImport(store, ops, key("upaction"),
                "action.csv", actionCsv, "APPEND_NEW_ONLY").getBody().path("data");
        String actionBatchId = actionBatch.path("id").asText();
        ResponseEntity<JsonNode> proposal = propose(store, ops, key("impaction"),
                "IMPORT_ADS_CSV", "CONFIRMATION",
                Map.of("batch_id", actionBatchId, "import_mode", "APPEND_NEW_ONLY"), "导入CSV", null);
        assertEquals(202, proposal.getStatusCode().value(), String.valueOf(proposal.getBody()));
        String approvalId = proposal.getBody().path("data").path("approval_id").asText();
        assertEquals("CONFIRM_PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_import_batches WHERE id = ?", String.class, actionBatchId));
        assertEquals(0, countRows("SELECT COUNT(*) FROM ad_metrics_daily WHERE campaign_id = ? "
                + "AND stat_date = '2026-12-23'", campaignId));
        ResponseEntity<JsonNode> confirmed = confirm(store, approver, approvalId,
                key("impactionconf"), "确认导入");
        assertEquals(200, confirmed.getStatusCode().value(), String.valueOf(confirmed.getBody()));
        assertEquals("EXECUTED", confirmed.getBody().path("data").path("status").asText());
        assertEquals("APPLIED", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_import_batches WHERE id = ?", String.class, actionBatchId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM ad_metrics_daily WHERE campaign_id = ? "
                + "AND stat_date = '2026-12-23'", campaignId));

        String rejectActionCsv = header
                + campaignId + ",2026-12-24,1000,100,10000,10,50000\n";
        JsonNode rejectActionBatch = uploadAdImport(store, ops, key("upactrej"),
                "action_reject.csv", rejectActionCsv, "APPEND_NEW_ONLY").getBody().path("data");
        String rejectActionBatchId = rejectActionBatch.path("id").asText();
        String rejectApproval = propose(store, ops, key("impactionrej"), "IMPORT_ADS_CSV",
                "CONFIRMATION", Map.of("batch_id", rejectActionBatchId,
                        "import_mode", "APPEND_NEW_ONLY"), "导入CSV", null)
                .getBody().path("data").path("approval_id").asText();
        assertEquals("CONFIRM_PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_import_batches WHERE id = ?", String.class,
                rejectActionBatchId));
        ResponseEntity<JsonNode> rejectedDecision = reject(store, approver, rejectApproval,
                key("impactionrejdec"), "拒绝导入");
        assertEquals(200, rejectedDecision.getStatusCode().value(),
                String.valueOf(rejectedDecision.getBody()));
        assertEquals("READY", jdbcTemplate.queryForObject(
                "SELECT status FROM ad_import_batches WHERE id = ?", String.class,
                rejectActionBatchId));
        assertEquals(0, countRows("SELECT COUNT(*) FROM ad_metrics_daily WHERE campaign_id = ? "
                + "AND stat_date = '2026-12-24'", campaignId));

        TestUser otherAdmin = newDirectUser("adi_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Import Store");
        assertEquals(403, opsGet(otherStore, otherAdmin,
                "/api/ops/ads/imports/" + batch1Id).getStatusCode().value());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store));
    }

    private String campaignStatus(String campaignId) {
        return jdbcTemplate.queryForObject("SELECT status FROM ad_campaigns WHERE id = ?",
                String.class, campaignId);
    }

    private long campaignBudget(String campaignId) {
        Long value = jdbcTemplate.queryForObject("SELECT budget_cents FROM ad_campaigns WHERE id = ?",
                Long.class, campaignId);
        return value == null ? 0L : value;
    }

    private long campaignVersion(String campaignId) {
        Long value = jdbcTemplate.queryForObject("SELECT version FROM ad_campaigns WHERE id = ?",
                Long.class, campaignId);
        return value == null ? 0L : value;
    }

    private static JsonNode findAction(JsonNode actions, String actionType) {
        for (JsonNode action : actions) {
            if (actionType.equals(action.path("action_type").asText())) {
                return action;
            }
        }
        throw new AssertionError("missing action " + actionType);
    }

    private static String findingType(JsonNode list, String campaignId) {
        return finding(list, campaignId, null).path("anomaly_type").asText();
    }

    private static JsonNode finding(JsonNode list, String campaignId, String type) {
        for (JsonNode item : list.path("items")) {
            if (campaignId.equals(item.path("campaign_id").asText())
                    && (type == null || type.equals(item.path("anomaly_type").asText()))) {
                return item;
            }
        }
        throw new AssertionError("missing finding for " + campaignId + "/" + type);
    }

    private static String key(String prefix) {
        return prefix + "-" + UuidV7.nextString();
    }
}
