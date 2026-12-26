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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "shopops.test.mock-action-handlers=false")
class ProductOpsIT extends OpsTestBase {

    @Test
    void createUpdateVersionsComplianceAndPermissions() {
        TestUser admin = newDirectUser("prod_admin", "管理员");
        String store = newStore(admin, "Product Ops Store");
        TestUser ops = newMember(store, "prod_ops", "OPS", "运营");
        TestUser cs = newMember(store, "prod_cs", "CS", "客服");
        TestUser approver = newMember(store, "prod_appr", "APPROVER", "审批人");
        String categoryId = newCategory("product");

        ResponseEntity<JsonNode> forbidden = opsPost(store, cs, "/api/ops/products",
                productBody(categoryId, "spu_cs", "客服不可创建", 1000, 400));
        assertEquals(403, forbidden.getStatusCode().value(), String.valueOf(forbidden.getBody()));

        ProductFixture fixture = createProduct(store, ops, categoryId, "spu_t13_1",
                "测试商品一", 1000, 400);
        JsonNode created = opsGet(store, ops, "/api/ops/products/" + fixture.productId())
                .getBody().path("data");
        assertEquals("DRAFT", created.path("status").asText());
        assertEquals(1, created.path("current_version_no").asInt());
        assertEquals(1, created.path("skus").size());
        assertEquals("ACTIVE", created.path("skus").get(0).path("status").asText());
        assertTrue(created.path("compliance").isNull() || created.path("compliance").isMissingNode());
        assertTrue(created.path("current_approval").isNull()
                || created.path("current_approval").isMissingNode());
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory WHERE store_id = ? AND sku_id = ?",
                store, fixture.skuId()));
        assertEquals("CREATE", jdbcTemplate.queryForObject(
                "SELECT source FROM product_versions WHERE store_id = ? AND product_id = ? "
                        + "AND version_no = 1", String.class, store, fixture.productId()));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'PRODUCT_CREATED' AND biz_id = ?", store, fixture.productId()));

        ResponseEntity<JsonNode> compliance = opsPost(store, ops,
                "/api/ops/products/" + fixture.productId() + "/compliance", null);
        assertEquals(200, compliance.getStatusCode().value(), String.valueOf(compliance.getBody()));
        assertEquals("PASS", compliance.getBody().path("data").path("status").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM product_compliance_checks WHERE store_id = ? "
                + "AND product_id = ? AND status = 'PASS'", store, fixture.productId()));

        ResponseEntity<JsonNode> badVersion = opsPut(store, ops,
                "/api/ops/products/" + fixture.productId(),
                TestHttpSupport.map("expected_version", 999, "title", "新标题"));
        assertEquals(409, badVersion.getStatusCode().value(), String.valueOf(badVersion.getBody()));
        assertEquals("PRODUCT_VERSION_CONFLICT", badVersion.getBody().path("code").asText());

        Map<String, Object> existingSku = new LinkedHashMap<>();
        existingSku.put("sku_id", fixture.skuId());
        existingSku.put("sku_code", fixture.skuCode());
        existingSku.put("spec", Map.of("color", "white"));
        existingSku.put("price_cents", 1200);
        existingSku.put("cost_cents", 400);
        existingSku.put("active", true);
        Map<String, Object> newSku = new LinkedHashMap<>();
        newSku.put("sku_code", "spu_t13_1-S2");
        newSku.put("spec", Map.of("color", "blue"));
        newSku.put("price_cents", 1500);
        newSku.put("cost_cents", 600);
        newSku.put("active", true);
        Map<String, Object> updateBody = new LinkedHashMap<>();
        updateBody.put("title", "测试商品一升级版");
        updateBody.put("selling_points", List.of("升级卖点"));
        updateBody.put("images", List.of("https://example.com/img/p1.jpg", "https://example.com/img/p2.jpg"));
        updateBody.put("skus", List.of(existingSku, newSku));
        updateBody.put("expected_version", created.path("version").asInt());
        ResponseEntity<JsonNode> updated = opsPut(store, ops,
                "/api/ops/products/" + fixture.productId(), updateBody);
        assertEquals(200, updated.getStatusCode().value(), String.valueOf(updated.getBody()));
        JsonNode updatedData = updated.getBody().path("data");
        assertEquals("DRAFT", updatedData.path("status").asText());
        assertEquals(2, updatedData.path("current_version_no").asInt());
        assertTrue(updatedData.path("compliance_status").isNull()
                || updatedData.path("compliance_status").isMissingNode());
        assertEquals(2, updatedData.path("skus").size());
        assertEquals(1, countRows("SELECT COUNT(*) FROM product_versions WHERE store_id = ? "
                + "AND product_id = ? AND source = 'DRAFT_EDIT'", store, fixture.productId()));
        assertEquals(1, countRows("SELECT COUNT(*) FROM product_skus WHERE id = ? "
                + "AND price_cents = 1200 AND spec_json IS NOT NULL", fixture.skuId()));

        // Omitting the first SKU in an update must not delete it; listed SKU is updated by sku_code.
        Map<String, Object> onlySecond = new LinkedHashMap<>();
        onlySecond.put("sku_code", "spu_t13_1-S2");
        onlySecond.put("spec", Map.of("color", "green"));
        onlySecond.put("price_cents", 1600);
        onlySecond.put("cost_cents", 600);
        onlySecond.put("active", true);
        ResponseEntity<JsonNode> secondUpdate = opsPut(store, ops,
                "/api/ops/products/" + fixture.productId(),
                TestHttpSupport.map("skus", List.of(onlySecond)));
        assertEquals(200, secondUpdate.getStatusCode().value(), String.valueOf(secondUpdate.getBody()));
        assertEquals(2, secondUpdate.getBody().path("data").path("skus").size());
        assertEquals(3, secondUpdate.getBody().path("data").path("current_version_no").asInt());

        ResponseEntity<JsonNode> versions = opsGet(store, ops,
                "/api/ops/products/" + fixture.productId() + "/versions?page=1&page_size=10");
        assertEquals(200, versions.getStatusCode().value());
        assertEquals(3, versions.getBody().path("data").path("total").asInt());
        assertEquals(3, versions.getBody().path("data").path("items").get(0)
                .path("version_no").asInt());
        assertEquals("DRAFT_EDIT", versions.getBody().path("data").path("items").get(0)
                .path("source").asText());

        ResponseEntity<JsonNode> banned = opsPut(store, ops,
                "/api/ops/products/" + fixture.productId(),
                TestHttpSupport.map("title", "违禁商品不可发布"));
        assertEquals(200, banned.getStatusCode().value(), String.valueOf(banned.getBody()));
        int checksBefore = countRows("SELECT COUNT(*) FROM product_compliance_checks WHERE store_id = ? "
                + "AND product_id = ?", store, fixture.productId());
        ResponseEntity<JsonNode> failCheck = opsPost(store, ops,
                "/api/ops/products/" + fixture.productId() + "/compliance", null);
        assertEquals(200, failCheck.getStatusCode().value(), String.valueOf(failCheck.getBody()));
        assertEquals("FAIL", failCheck.getBody().path("data").path("status").asText());
        assertTrue(failCheck.getBody().path("data").path("issues").toString().contains("BANNED_WORD"));
        assertEquals(checksBefore + 1, countRows("SELECT COUNT(*) FROM product_compliance_checks "
                + "WHERE store_id = ? AND product_id = ?", store, fixture.productId()));

        int beforePublishChecks = countRows("SELECT COUNT(*) FROM product_compliance_checks "
                + "WHERE store_id = ? AND product_id = ?", store, fixture.productId());
        ResponseEntity<JsonNode> publishFail = propose(store, ops, key("pubfail"),
                "PUBLISH_PRODUCT", "APPROVAL", Map.of("product_id", fixture.productId()), null, null);
        assertEquals(422, publishFail.getStatusCode().value(), String.valueOf(publishFail.getBody()));
        assertEquals("PRODUCT_COMPLIANCE_FAILED", publishFail.getBody().path("code").asText());
        assertTrue(countRows("SELECT COUNT(*) FROM product_compliance_checks WHERE store_id = ? "
                + "AND product_id = ?", store, fixture.productId()) > beforePublishChecks);
        assertEquals("DRAFT", jdbcTemplate.queryForObject(
                "SELECT status FROM products WHERE id = ?", String.class, fixture.productId()));

        TestUser otherAdmin = newDirectUser("prod_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Product Store");
        ResponseEntity<JsonNode> crossRead = opsGet(otherStore, otherAdmin,
                "/api/ops/products/" + fixture.productId());
        assertEquals(403, crossRead.getStatusCode().value(), String.valueOf(crossRead.getBody()));
        assertEquals("CROSS_STORE_ACCESS", crossRead.getBody().path("code").asText());
        ResponseEntity<JsonNode> crossWrite = opsPut(otherStore, otherAdmin,
                "/api/ops/products/" + fixture.productId(), TestHttpSupport.map("title", "越权"));
        assertEquals(403, crossWrite.getStatusCode().value(), String.valueOf(crossWrite.getBody()));
        assertEquals("CROSS_STORE_ACCESS", crossWrite.getBody().path("code").asText());
        assertTrue(countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store) >= 2);
        assertTrue(approver != null);
    }

    @Test
    void publishApprovalWritesSubmitVersionAndPendingEditCancelsApproval() {
        TestUser admin = newDirectUser("pub_admin", "管理员");
        String store = newStore(admin, "Publish Store");
        TestUser ops = newMember(store, "pub_ops", "OPS", "运营");
        TestUser approver = newMember(store, "pub_appr", "APPROVER", "审批人");
        String categoryId = newCategory("publish");

        ProductFixture first = createProduct(store, ops, categoryId, "spu_pub_1", "发布商品一", 1000, 400);
        ResponseEntity<JsonNode> proposal = publishProposal(store, ops, first.productId(), key("pubpro"));
        assertEquals(202, proposal.getStatusCode().value(), String.valueOf(proposal.getBody()));
        String approvalId = proposal.getBody().path("data").path("approval_id").asText();
        JsonNode pendingDetail = opsGet(store, ops, "/api/ops/products/" + first.productId())
                .getBody().path("data");
        assertEquals("PENDING_REVIEW", pendingDetail.path("status").asText());
        assertEquals(1, pendingDetail.path("current_version_no").asInt());
        assertEquals(approvalId, pendingDetail.path("current_approval").path("id").asText());
        assertEquals("PENDING", pendingDetail.path("current_approval").path("status").asText());
        assertEquals("PASS", pendingDetail.path("compliance").path("status").asText());

        ResponseEntity<JsonNode> approved = approve(store, approver, approvalId, key("pubapp"), "同意发布");
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        JsonNode afterPublish = opsGet(store, ops, "/api/ops/products/" + first.productId())
                .getBody().path("data");
        assertEquals("ONLINE", afterPublish.path("status").asText());
        assertEquals(2, afterPublish.path("current_version_no").asInt());
        assertTrue(afterPublish.path("current_approval").isNull()
                || afterPublish.path("current_approval").isMissingNode());
        JsonNode versions = opsGet(store, ops,
                "/api/ops/products/" + first.productId() + "/versions?page=1&page_size=10")
                .getBody().path("data");
        assertEquals(2, versions.path("total").asInt());
        assertEquals("SUBMIT", versions.path("items").get(0).path("source").asText());
        assertEquals(2, versions.path("items").get(0).path("version_no").asInt());
        assertTrue(countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'PRODUCT_PUBLISHED' AND biz_id = ?", store, first.productId()) == 1);
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'approval.executed' AND aggregate_id = ?", store, approvalId));

        JsonNode catalog = getCatalog(store, ops).getBody().path("data").path("actions");
        for (String action : List.of("PUBLISH_PRODUCT", "UPDATE_PRODUCT_PRICE", "OFFLINE_PRODUCT",
                "ROLLBACK_PRODUCT_VERSION", "CREATE_PURCHASE_ORDER", "ADJUST_INVENTORY")) {
            JsonNode item = findAction(catalog, action);
            assertTrue(item.path("executor_available").asBoolean(), action);
        }

        ProductFixture second = createProduct(store, ops, categoryId, "spu_pub_2", "待审批编辑商品", 900, 400);
        String secondApproval = approvalId(publishProposal(store, ops, second.productId(), key("pubpro2")));
        ResponseEntity<JsonNode> edit = opsPut(store, ops, "/api/ops/products/" + second.productId(),
                TestHttpSupport.map("title", "编辑后草稿"));
        assertEquals(200, edit.getStatusCode().value(), String.valueOf(edit.getBody()));
        assertEquals("DRAFT", edit.getBody().path("data").path("status").asText());
        assertEquals(2, edit.getBody().path("data").path("current_version_no").asInt());
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, secondApproval));
        assertTrue(countRows("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CANCELLED'", secondApproval) == 1);
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'approval.decided' AND aggregate_id = ? "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) = 'CANCELLED'",
                store, secondApproval));
        assertTrue(opsGet(store, ops, "/api/ops/products/" + second.productId())
                .getBody().path("data").path("current_approval").isNull()
                || opsGet(store, ops, "/api/ops/products/" + second.productId())
                .getBody().path("data").path("current_approval").isMissingNode());
        assertEquals(2, opsGet(store, ops,
                "/api/ops/products/" + second.productId() + "/versions?page=1&page_size=10")
                .getBody().path("data").path("total").asInt());
    }

    @Test
    void priceOfflineRollbackApprovalsAndVersionTamperRejected() {
        TestUser admin = newDirectUser("flow_admin", "管理员");
        String store = newStore(admin, "Flow Store");
        TestUser ops = newMember(store, "flow_ops", "OPS", "运营");
        TestUser approver = newMember(store, "flow_appr", "APPROVER", "审批人");
        String categoryId = newCategory("flow");
        ProductFixture fixture = createProduct(store, ops, categoryId, "spu_flow_1",
                "流程测试商品", 1000, 400);
        publishAndApprove(store, ops, approver, fixture.productId());

        ResponseEntity<JsonNode> priceProposal = propose(store, ops, key("price"),
                "UPDATE_PRODUCT_PRICE", "APPROVAL",
                Map.of("product_id", fixture.productId(),
                        "sku_prices", Map.of(fixture.skuId(), 1200)), "改价", null);
        assertEquals(202, priceProposal.getStatusCode().value(), String.valueOf(priceProposal.getBody()));
        String priceApproval = priceProposal.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> afterPrice = approve(store, approver, priceApproval, key("priceapp"), "同意改价");
        assertEquals(200, afterPrice.getStatusCode().value(), String.valueOf(afterPrice.getBody()));
        assertEquals("EXECUTED", afterPrice.getBody().path("data").path("status").asText());
        JsonNode productAfterPrice = opsGet(store, ops, "/api/ops/products/" + fixture.productId())
                .getBody().path("data");
        assertEquals(1200, productAfterPrice.path("skus").get(0).path("price_cents").asLong());
        assertEquals(3, productAfterPrice.path("current_version_no").asInt());
        assertEquals("PRICE_CHANGE", jdbcTemplate.queryForObject(
                "SELECT source FROM product_versions WHERE product_id = ? AND version_no = 3",
                String.class, fixture.productId()));

        ResponseEntity<JsonNode> offlineProposal = propose(store, ops, key("offline"),
                "OFFLINE_PRODUCT", "APPROVAL", Map.of("product_id", fixture.productId()),
                "下架", null);
        assertEquals(202, offlineProposal.getStatusCode().value(), String.valueOf(offlineProposal.getBody()));
        String offlineApproval = offlineProposal.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> offlineResult = approve(store, approver, offlineApproval,
                key("offlineapp"), "同意下架");
        assertEquals(200, offlineResult.getStatusCode().value(), String.valueOf(offlineResult.getBody()));
        JsonNode offlineProduct = opsGet(store, ops, "/api/ops/products/" + fixture.productId())
                .getBody().path("data");
        assertEquals("OFFLINE", offlineProduct.path("status").asText());

        ResponseEntity<JsonNode> rollbackProposal = propose(store, ops, key("rollback"),
                "ROLLBACK_PRODUCT_VERSION", "APPROVAL",
                Map.of("product_id", fixture.productId(), "target_version_no", 2),
                "回滚", null);
        assertEquals(202, rollbackProposal.getStatusCode().value(),
                String.valueOf(rollbackProposal.getBody()));
        String rollbackApproval = rollbackProposal.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> rollbackResult = approve(store, approver, rollbackApproval,
                key("rollbackapp"), "同意回滚");
        assertEquals(200, rollbackResult.getStatusCode().value(), String.valueOf(rollbackResult.getBody()));
        JsonNode rolledBack = opsGet(store, ops, "/api/ops/products/" + fixture.productId())
                .getBody().path("data");
        assertEquals("OFFLINE", rolledBack.path("status").asText());
        assertEquals(4, rolledBack.path("current_version_no").asInt());
        assertEquals(1000, rolledBack.path("skus").get(0).path("price_cents").asLong());
        JsonNode versions = opsGet(store, ops,
                "/api/ops/products/" + fixture.productId() + "/versions?page=1&page_size=10")
                .getBody().path("data");
        assertEquals(4, versions.path("total").asInt());
        assertEquals("ROLLBACK", versions.path("items").get(0).path("source").asText());
        assertEquals(1000, versions.path("items").get(0).path("snapshot_json")
                .path("skus").get(0).path("price_cents").asLong());
        assertEquals(1, countRows("SELECT COUNT(*) FROM product_versions WHERE product_id = ? "
                + "AND version_no = 3 AND source = 'PRICE_CHANGE'", fixture.productId()));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'PRODUCT_ROLLED_BACK'", store));

        // Tampered product version after proposal invalidates approval at decision time.
        ResponseEntity<JsonNode> tampered = propose(store, ops, key("tamper"),
                "ROLLBACK_PRODUCT_VERSION", "APPROVAL",
                Map.of("product_id", fixture.productId(), "target_version_no", 3), "回滚", null);
        assertEquals(202, tampered.getStatusCode().value(), String.valueOf(tampered.getBody()));
        String tamperedApproval = tampered.getBody().path("data").path("approval_id").asText();
        jdbcTemplate.update("UPDATE products SET version = version + 1 WHERE id = ?",
                fixture.productId());
        ResponseEntity<JsonNode> tamperedApprove = approve(store, approver, tamperedApproval,
                key("tamperapp"), "同意");
        assertEquals(409, tamperedApprove.getStatusCode().value(),
                String.valueOf(tamperedApprove.getBody()));
        assertEquals("VERSION_CONFLICT", tamperedApprove.getBody().path("code").asText());
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, tamperedApproval));
        assertEquals(1000, jdbcTemplate.queryForObject(
                "SELECT price_cents FROM product_skus WHERE id = ?", Long.class, fixture.skuId()));
    }

    private void publishAndApprove(String store, TestUser ops, TestUser approver, String productId) {
        String approvalId = approvalId(publishProposal(store, ops, productId, key("pub")));
        ResponseEntity<JsonNode> result = approve(store, approver, approvalId, key("pubappr"), "同意发布");
        assertEquals(200, result.getStatusCode().value(), String.valueOf(result.getBody()));
        assertEquals("EXECUTED", result.getBody().path("data").path("status").asText());
    }

    private static String key(String prefix) {
        return prefix + "-" + UuidV7.nextString();
    }

    private static JsonNode findAction(JsonNode actions, String actionType) {
        for (JsonNode action : actions) {
            if (actionType.equals(action.path("action_type").asText())) {
                return action;
            }
        }
        throw new AssertionError("missing action " + actionType);
    }
}
