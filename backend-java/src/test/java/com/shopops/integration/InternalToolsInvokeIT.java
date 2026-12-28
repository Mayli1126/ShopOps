package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.security.JwtService;
import com.shopops.support.Batch2TestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "shopops.test.mock-action-handlers=false")
class InternalToolsInvokeIT extends Batch2TestBase {

    @Autowired
    private JwtService jwtService;

    @AfterEach
    void cleanToolFixtureExtras() {
        for (String storeId : new ArrayList<>(createdStoreIds)) {
            jdbcTemplate.update("DELETE FROM reshipment_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM reshipments WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM logistics_events WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM logistics WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM payments WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_records WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_activities WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM coupon_usages WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM user_coupons WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM coupons WHERE store_id = ?", storeId);
        }
    }

    @Test
    void readsRealDataAcrossDomainsAndEnforcesValidationRoleAndRun() {
        TestUser admin = newDirectUser("tool_admin", "管理员");
        String store = newStore(admin, "Tool Store");
        TestUser ops = newMember(store, "tool_ops", "OPS", "运营");
        TestUser cs = newMember(store, "tool_cs", "CS", "客服");
        TestUser buyer = newDirectUser("tool_buyer", "买家");
        String categoryId = newCategory("toolcat");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_tool_" + suffix(),
                "工具测试商品", 1000, 400);
        setInventoryDirect(store, product.skuId(), 100, 0, 0);
        jdbcTemplate.update("UPDATE products SET status = 'ONLINE' WHERE id = ?",
                product.productId());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        OrderItemFixture paid = insertPaidOrderItem(store, buyer.id(), product.productId(),
                product.skuId(), 2, 1000, now.minusMinutes(5));
        OrderItemFixture oldPaid = insertPaidOrderItem(store, buyer.id(), product.productId(),
                product.skuId(), 1, 1000, now.minusDays(10));
        String run = UuidV7.nextString();
        String token = delegate(ops, store, run);
        String toolRun = run;

        JsonNode getProduct = invokeOk(token, toolRun, "get_product",
                Map.of("product_id", product.productId()), "it-read-00001");
        assertEquals("OK", getProduct.path("data").path("status").asText());
        assertEquals(product.productId(), getProduct.path("data").path("data").path("id").asText());

        JsonNode listProducts = invokeOk(token, toolRun, "list_products",
                Map.of("keyword", "工具测试"), "it-read-00002");
        assertTrue(listProducts.path("data").path("data").path("total").asInt() >= 1);

        JsonNode compliance = invokeOk(token, toolRun, "check_product_compliance",
                Map.of("product_id", product.productId()), "it-read-00003");
        assertEquals("OK", compliance.path("data").path("status").asText());
        assertEquals(true, compliance.path("data").path("data").path("read_only").asBoolean());
        assertEquals(product.productId(),
                compliance.path("data").path("data").path("product_id").asText());

        JsonNode inventory = invokeOk(token, toolRun, "get_inventory",
                Map.of("sku_id", product.skuId()), "it-read-00004");
        assertEquals(100, inventory.path("data").path("data").path("on_hand").asLong());

        JsonNode forecast = invokeOk(token, toolRun, "get_inventory_forecast",
                TestHttpSupport.map("sku_id", product.skuId(), "safety_stock", 77,
                        "lead_time_days", 3, "safety_cover_days", 2), "it-read-00005");
        JsonNode forecastData = forecast.path("data").path("data");
        assertEquals(77, forecastData.path("safety_stock").asInt());
        assertEquals(3, forecastData.path("lead_time_days").asInt());
        assertEquals(2, forecastData.path("safety_cover_days").asInt());
        assertEquals(77, forecastData.path("overrides").path("safety_stock").asInt());
        assertEquals(0, countRows("SELECT COUNT(*) FROM inventory_policies WHERE store_id = ? "
                + "AND sku_id = ?", store, product.skuId()));

        JsonNode trend = invokeOk(token, toolRun, "get_sales_trend",
                TestHttpSupport.map("sku_id", product.skuId(), "days", 7), "it-read-00006");
        JsonNode trendData = trend.path("data").path("data");
        assertEquals(7, trendData.path("days").size());
        assertEquals(2, trendData.path("summary").path("paid_qty").asLong());
        assertEquals(2, trendData.path("summary").path("net_sales_qty").asLong());

        JsonNode lowStock = invokeOk(token, toolRun, "list_low_stock_products",
                TestHttpSupport.map("threshold", 500), "it-read-00007");
        boolean foundLow = false;
        for (JsonNode item : lowStock.path("data").path("data").path("items")) {
            if (product.skuId().equals(item.path("sku_id").asText())) {
                foundLow = true;
            }
        }
        assertTrue(foundLow, lowStock.toString());

        JsonNode candidates = invokeOk(token, toolRun, "list_flash_sale_candidates",
                TestHttpSupport.map("keyword", "工具测试"), "it-read-00008");
        boolean foundCandidate = false;
        for (JsonNode item : candidates.path("data").path("data").path("items")) {
            if (product.productId().equals(item.path("product_id").asText())
                    && item.path("skus").size() >= 1) {
                foundCandidate = true;
            }
        }
        assertTrue(foundCandidate, candidates.toString());

        JsonNode scan = invokeOk(token, toolRun, "scan_order_anomalies",
                Map.of("scope", "ORDER"), "it-write-scan-01");
        assertEquals("OK", scan.path("data").path("status").asText(), scan.toString());
        String anomalyId = jdbcTemplate.queryForObject(
                "SELECT id FROM anomaly_tickets WHERE store_id = ? AND anomaly_type = 'LATE_SHIPMENT' "
                        + "AND order_id = ?", String.class, store, oldPaid.orderId());
        assertNotNull(anomalyId);

        JsonNode context = invokeOk(token, toolRun, "get_anomaly_context",
                Map.of("anomaly_id", anomalyId), "it-read-00009");
        JsonNode contextData = context.path("data").path("data");
        assertEquals(anomalyId, contextData.path("anomaly").path("id").asText());
        assertEquals(oldPaid.orderId(), contextData.path("order").path("id").asText());
        assertTrue(contextData.path("inventory").size() >= 1);

        JsonNode verify = invokeOk(token, toolRun, "verify_anomaly_result",
                Map.of("anomaly_id", anomalyId), "it-read-00010");
        JsonNode verifyData = verify.path("data").path("data");
        assertEquals(false, verifyData.path("verified").asBoolean());
        assertEquals(true, verifyData.path("condition_active").asBoolean());
        assertEquals("NOT_VERIFIED", verifyData.path("result").asText());
        assertEquals("OPEN", jdbcTemplate.queryForObject(
                "SELECT status FROM anomaly_tickets WHERE id = ?", String.class, anomalyId));

        jdbcTemplate.update("UPDATE orders SET status = 'SHIPPED', shipped_at = ?, version = version + 1, "
                + "updated_at = ? WHERE id = ?", Timestamp.valueOf(now), Timestamp.valueOf(now),
                oldPaid.orderId());
        JsonNode verified = invokeOk(token, toolRun, "verify_anomaly_result",
                Map.of("anomaly_id", anomalyId), "it-read-00011");
        assertEquals(true, verified.path("data").path("data").path("verified").asBoolean());
        assertEquals("VERIFIED", verified.path("data").path("data").path("result").asText());

        JsonNode orderDetail = invokeOk(token, toolRun, "get_order_detail",
                Map.of("order_id", paid.orderId()), "it-read-00012");
        assertEquals(paid.orderId(), orderDetail.path("data").path("data").path("id").asText());
        JsonNode missingLogistics = invokeOk(token, toolRun, "get_logistics_status",
                Map.of("order_id", paid.orderId()), "it-read-00013");
        assertEquals("FAILED", missingLogistics.path("data").path("status").asText());
        assertEquals("NOT_FOUND", missingLogistics.path("data").path("error_code").asText());

        JsonNode risk = invokeOk(token, toolRun, "check_promotion_risk", Map.of(),
                "it-read-00014");
        assertEquals("OK", risk.path("data").path("status").asText());
        assertTrue(risk.path("data").path("data").has("risks"));

        String nowIso = now.minusDays(1).toInstant(ZoneOffset.UTC).toString();
        String tomorrow = now.plusDays(1).toInstant(ZoneOffset.UTC).toString();
        JsonNode ads = invokeOk(token, toolRun, "query_ad_performance",
                TestHttpSupport.map("from", nowIso, "to", tomorrow), "it-read-00015");
        assertTrue(ads.path("data").path("data").has("summary"));
        JsonNode lowRoas = invokeOk(token, toolRun, "find_low_roas_campaigns",
                TestHttpSupport.map("target_roas", 2, "from", nowIso, "to", tomorrow),
                "it-read-00016");
        assertTrue(lowRoas.path("data").path("data").has("items"));

        JsonNode tickets = invokeOk(token, toolRun, "list_support_tickets", Map.of(),
                "it-read-00017");
        assertTrue(tickets.path("data").path("data").has("items"));
        JsonNode anomalyList = invokeOk(token, toolRun, "list_anomaly_tickets", Map.of(),
                "it-read-00018");
        assertTrue(anomalyList.path("data").path("data").path("total").asInt() >= 1);
        JsonNode purchaseOrders = invokeOk(token, toolRun, "list_purchase_orders", Map.of(),
                "it-read-00019");
        assertTrue(purchaseOrders.path("data").path("data").has("items"));

        JsonNode notFound = invokeOk(token, toolRun, "get_ad_import_status",
                Map.of("batch_id", UuidV7.nextString()), "it-read-00020");
        assertEquals("FAILED", notFound.path("data").path("status").asText());
        assertEquals("NOT_FOUND", notFound.path("data").path("error_code").asText());

        // Direct close requires a reason and closes only after verification/read check.
        JsonNode closed = invokeOk(token, toolRun, "close_anomaly",
                TestHttpSupport.map("anomaly_id", anomalyId, "reason", "人工确认已发货"),
                "it-write-close-1");
        assertEquals("CLOSED", closed.path("data").path("data").path("status").asText());

        // Role precheck uses live D16 roles: CS lacks list_products role.
        String csRun = UuidV7.nextString();
        String csToken = delegate(cs, store, csRun);
        JsonNode denied = invokeOk(csToken, csRun, "list_products", Map.of(), "it-role-0001");
        assertEquals("REJECTED", denied.path("data").path("status").asText());
        assertEquals("FORBIDDEN", denied.path("data").path("error_code").asText());
        JsonNode csInventory = invokeOk(csToken, csRun, "get_inventory",
                Map.of("sku_id", product.skuId()), "it-role-0002");
        assertEquals("OK", csInventory.path("data").path("status").asText());

        // Invalid args and injected identity fields are rejected as FAILED/VALIDATION_ERROR.
        JsonNode invalidArgs = invokeOk(token, toolRun, "get_product",
                Map.of("product_id", "bad"), "it-invalid-0001");
        assertEquals("FAILED", invalidArgs.path("data").path("status").asText());
        assertEquals("VALIDATION_ERROR", invalidArgs.path("data").path("error_code").asText());
        JsonNode identityArg = invokeOk(token, toolRun, "list_products",
                TestHttpSupport.map("store_id", store), "it-invalid-0002");
        assertEquals("FAILED", identityArg.path("data").path("status").asText());
        assertEquals("VALIDATION_ERROR", identityArg.path("data").path("error_code").asText());

        // AGENT_NATIVE and unknown tools are not handled by Java internal endpoint.
        ResponseEntity<JsonNode> nativeTool = invokeRaw(token, toolRun, "search_policy",
                Map.of("query", "退货"), "it-native-0001", null);
        assertEquals(404, nativeTool.getStatusCode().value(), String.valueOf(nativeTool.getBody()));
        assertEquals("TOOL_NOT_FOUND", nativeTool.getBody().path("code").asText());
        ResponseEntity<JsonNode> unknownTool = invokeRaw(token, toolRun, "nope_tool",
                Map.of(), "it-unknown-0001", null);
        assertEquals(404, unknownTool.getStatusCode().value());

        // Header/body run mismatches are forbidden.
        HttpHeaders badRunHeaders = internalHeaders(token, UuidV7.nextString(), "it-run-mismatch");
        ResponseEntity<JsonNode> badRun = TestHttpSupport.post(restTemplate,
                url("/api/internal/tools/invoke"), requestBody(toolRun, "get_product",
                        Map.of("product_id", product.productId()), "it-mismatch", "it-mismatch-0001",
                        "call-1", "step-1"), badRunHeaders);
        assertEquals(403, badRun.getStatusCode().value(), String.valueOf(badRun.getBody()));

        ResponseEntity<JsonNode> bodyMismatch = invokeRaw(token, toolRun, "get_product",
                Map.of("product_id", product.productId()), "it-body-mismatch-0001",
                UuidV7.nextString());
        assertEquals(403, bodyMismatch.getStatusCode().value(), String.valueOf(bodyMismatch.getBody()));

        // Service token and delegation expiry/revocation checks.
        HttpHeaders noService = internalHeaders(token, toolRun, "it-no-service");
        noService.remove("X-Service-Token");
        ResponseEntity<JsonNode> noServiceResp = TestHttpSupport.post(restTemplate,
                url("/api/internal/tools/invoke"), requestBody(toolRun, "get_product",
                        Map.of("product_id", product.productId()), "it-nosvc", "it-nosvc-0001",
                        "call-1", "step-1"), noService);
        assertEquals(401, noServiceResp.getStatusCode().value(), String.valueOf(noServiceResp.getBody()));

        String expired = jwtService.issueDelegationToken(ops.id(), store, toolRun, -60);
        ResponseEntity<JsonNode> expiredResp = invokeRaw(expired, toolRun, "get_product",
                Map.of("product_id", product.productId()), "it-expired-0001", null);
        assertEquals(401, expiredResp.getStatusCode().value(), String.valueOf(expiredResp.getBody()));
        assertEquals("DELEGATION_EXPIRED", expiredResp.getBody().path("code").asText());

        // Revoked membership rejects even a previously issued (unexpired) delegation.
        String csRun2 = UuidV7.nextString();
        String csToken2 = delegate(cs, store, csRun2);
        jdbcTemplate.update("UPDATE store_members SET status = 'INACTIVE' WHERE store_id = ? AND user_id = ?",
                store, cs.id());
        ResponseEntity<JsonNode> revoked = invokeRaw(csToken2, csRun2, "get_inventory",
                Map.of("sku_id", product.skuId()), "it-revoked-0001", null);
        assertEquals(403, revoked.getStatusCode().value(), String.valueOf(revoked.getBody()));
    }

    @Test
    void hitlDraftToolsOnlyProposeThenRealHandlersExecuteOnConfirmation() {
        TestUser admin = newDirectUser("hitl_admin", "管理员");
        String store = newStore(admin, "Hitl Store");
        TestUser ops = newMember(store, "hitl_ops", "OPS", "运营");
        TestUser cs = newMember(store, "hitl_cs", "CS", "客服");
        TestUser buyer = newDirectUser("hitl_buyer", "买家");
        String categoryId = newCategory("hitlcat");
        String run = UuidV7.nextString();
        String token = delegate(ops, store, run);
        String spu = "spu_hitl_" + suffix();

        Map<String, Object> createArgs = new LinkedHashMap<>();
        createArgs.put("spu_code", spu);
        createArgs.put("category_id", categoryId);
        createArgs.put("title", "工具草稿商品");
        createArgs.put("brand", "测试品牌");
        createArgs.put("description", "工具创建的草稿描述内容，适合日常使用。");
        createArgs.put("selling_points", List.of("卖点一"));
        createArgs.put("images", List.of("https://example.com/tool.jpg"));
        createArgs.put("skus", List.of(TestHttpSupport.map("sku_code", spu + "-S1",
                "spec", Map.of("color", "red"), "price_cents", 1200, "cost_cents", 500,
                "status", "ACTIVE")));
        JsonNode created = invokeOk(token, run, "create_product_draft", createArgs,
                "it-hitl-create-0001");
        assertEquals("WAITING_HUMAN", created.path("data").path("status").asText());
        String createApprovalId = created.path("data").path("approval_id").asText();
        assertTrue(createApprovalId.length() == 36);
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                createApprovalId));
        assertEquals(0, countRows("SELECT COUNT(*) FROM products WHERE store_id = ? AND spu_code = ?",
                store, spu));
        // Replay returns the first result and creates no additional approval.
        JsonNode replay = invokeOk(token, run, "create_product_draft", createArgs,
                "it-hitl-create-0001");
        assertEquals(createApprovalId, replay.path("data").path("approval_id").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM approval_requests WHERE id = ?",
                createApprovalId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM approval_requests WHERE store_id = ? "
                + "AND action_type = 'CREATE_PRODUCT_DRAFT'", store));

        ResponseEntity<JsonNode> confirmCreate = confirm(store, admin, createApprovalId,
                "it-hitl-confirm-0001", null);
        assertEquals(200, confirmCreate.getStatusCode().value(),
                String.valueOf(confirmCreate.getBody()));
        assertEquals("EXECUTED", confirmCreate.getBody().path("data").path("status").asText());
        Map<String, Object> productRow = jdbcTemplate.queryForMap(
                "SELECT id, status, version, current_version_no FROM products "
                        + "WHERE store_id = ? AND spu_code = ?", store, spu);
        String productId = String.valueOf(productRow.get("id"));
        assertEquals("DRAFT", productRow.get("status"));
        assertEquals(1, ((Number) productRow.get("current_version_no")).intValue());
        String skuId = jdbcTemplate.queryForObject(
                "SELECT id FROM product_skus WHERE product_id = ?", String.class, productId);
        assertEquals(1, countRows("SELECT COUNT(*) FROM product_versions WHERE product_id = ? "
                + "AND version_no = 1", productId));

        // update_product_draft via tool is CONFIRMATION and writes only after confirmation.
        Map<String, Object> updateArgs = new LinkedHashMap<>();
        updateArgs.put("product_id", productId);
        updateArgs.put("expected_version", ((Number) productRow.get("version")).longValue());
        updateArgs.put("title", "工具草稿商品已更新");
        updateArgs.put("skus", List.of(TestHttpSupport.map("sku_id", skuId, "price_cents", 1300)));
        JsonNode updated = invokeOk(token, run, "update_product_draft", updateArgs,
                "it-hitl-update-0001");
        assertEquals("WAITING_HUMAN", updated.path("data").path("status").asText());
        String updateApprovalId = updated.path("data").path("approval_id").asText();
        assertEquals(run, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                updateApprovalId));
        assertEquals("工具草稿商品", jdbcTemplate.queryForObject(
                "SELECT title FROM products WHERE id = ?", String.class, productId));
        ResponseEntity<JsonNode> confirmUpdate = confirm(store, admin, updateApprovalId,
                "it-hitl-confirm-0002", null);
        assertEquals(200, confirmUpdate.getStatusCode().value(),
                String.valueOf(confirmUpdate.getBody()));
        assertEquals("EXECUTED", confirmUpdate.getBody().path("data").path("status").asText(),
                confirmUpdate.getBody() + " | approval=" + jdbcTemplate.queryForMap(
                        "SELECT status, execution_error_type, execution_error_message "
                                + "FROM approval_requests WHERE id = ?", updateApprovalId));
        Map<String, Object> afterUpdate = jdbcTemplate.queryForMap(
                "SELECT title, status, current_version_no FROM products WHERE id = ?", productId);
        assertEquals("工具草稿商品已更新", afterUpdate.get("title"));
        assertEquals("DRAFT", afterUpdate.get("status"));
        assertEquals(2, ((Number) afterUpdate.get("current_version_no")).intValue());
        assertEquals(1300L, jdbcTemplate.queryForObject(
                "SELECT price_cents FROM product_skus WHERE id = ?", Long.class, skuId));
        assertEquals(2, countRows("SELECT COUNT(*) FROM product_versions WHERE product_id = ?",
                productId));

        // draft_customer_reply writes DRAFT directly; send_customer_reply is CONFIRMATION.
        String ticketId = createMallTicket(buyer, store, null, "LOGISTICS", "我的包裹什么时候到？");
        String csRun = UuidV7.nextString();
        String csToken = delegate(cs, store, csRun);
        Map<String, Object> draftArgs = new LinkedHashMap<>();
        draftArgs.put("ticket_id", ticketId);
        draftArgs.put("content", "您好，已为您查询物流，请稍候。");
        draftArgs.put("citations_json", List.of(TestHttpSupport.map(
                "document_id", UuidV7.nextString(), "version", "v1",
                "chunk_id", UuidV7.nextString())));
        JsonNode draft = invokeOk(csToken, csRun, "draft_customer_reply", draftArgs,
                "it-draft-reply-0001");
        assertEquals("OK", draft.path("data").path("status").asText());
        String messageId = draft.path("data").path("data").path("id").asText();
        assertEquals("DRAFT", draft.path("data").path("data").path("status").asText());
        assertEquals("AGENT", draft.path("data").path("data").path("sender_type").asText());
        assertEquals(csRun, jdbcTemplate.queryForObject(
                "SELECT run_id FROM support_messages WHERE id = ?", String.class, messageId));
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT citations_json FROM support_messages WHERE id = ?", String.class, messageId)
                .contains("document_id"));

        JsonNode send = invokeOk(csToken, csRun, "send_customer_reply",
                TestHttpSupport.map("ticket_id", ticketId, "message_id", messageId),
                "it-send-reply-0001");
        assertEquals("WAITING_HUMAN", send.path("data").path("status").asText());
        String sendApprovalId = send.path("data").path("approval_id").asText();
        assertEquals(csRun, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                sendApprovalId));
        assertEquals("DRAFT", jdbcTemplate.queryForObject(
                "SELECT status FROM support_messages WHERE id = ?", String.class, messageId));
        ResponseEntity<JsonNode> confirmSend = confirm(store, admin, sendApprovalId,
                "it-hitl-confirm-0003", null);
        assertEquals(200, confirmSend.getStatusCode().value(),
                String.valueOf(confirmSend.getBody()));
        assertEquals("EXECUTED", confirmSend.getBody().path("data").path("status").asText());
        assertEquals("SENT", jdbcTemplate.queryForObject(
                "SELECT status FROM support_messages WHERE id = ?", String.class, messageId));
        assertEquals("WAITING_USER", jdbcTemplate.queryForObject(
                "SELECT status FROM support_tickets WHERE id = ?", String.class, ticketId));

        JsonNode transfer = invokeOk(csToken, csRun, "transfer_to_human",
                TestHttpSupport.map("ticket_id", ticketId, "reason", "需要人工跟进"),
                "it-transfer-0001");
        assertEquals("OK", transfer.path("data").path("status").asText());
        assertEquals("MANUAL", transfer.path("data").path("data").path("status").asText());
    }

    @Test
    void proposeReshipOnlyProposesAndApprovalExecutesRealInventoryAndLogistics() {
        TestUser admin = newDirectUser("rs_admin", "管理员");
        String store = newStore(admin, "Reship Store");
        TestUser ops = newMember(store, "rs_ops", "OPS", "运营");
        TestUser approver = newMember(store, "rs_appr", "APPROVER", "审批人");
        TestUser buyer = newDirectUser("rs_buyer", "买家");
        String categoryId = newCategory("rscat");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_rs_" + suffix(),
                "补发测试商品", 1000, 400);
        setInventoryDirect(store, product.skuId(), 10, 0, 0);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        String orderId = insertOrderRaw(store, buyer.id(), "DELIVERED", now.minusDays(2),
                now.minusDays(2), now.minusDays(1), now.minusHours(6), null, null, 2000, 0, 0,
                2000, 0);
        String orderItemId = UuidV7.nextString();
        jdbcTemplate.update("INSERT INTO order_items (id, order_id, store_id, product_id, sku_id, "
                        + "title_snapshot, spec_snapshot_json, unit_price_cents, quantity, "
                        + "line_amount_cents, discount_share_cents, paid_amount_cents, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, '补发测试商品', NULL, 1000, 2, 2000, 0, 2000, ?, ?)",
                orderItemId, orderId, store, product.productId(), product.skuId(),
                Timestamp.valueOf(now.minusDays(2)), Timestamp.valueOf(now.minusDays(2)));
        String run = UuidV7.nextString();
        String token = delegate(ops, store, run);
        Map<String, Object> reshipArgs = TestHttpSupport.map("order_id", orderId,
                "items", List.of(TestHttpSupport.map("order_item_id", orderItemId, "quantity", 1)),
                "reason", "商品破损补发");

        JsonNode proposed = invokeOk(token, run, "propose_reship", reshipArgs,
                "it-reship-key-0001");
        assertEquals("WAITING_HUMAN", proposed.path("data").path("status").asText());
        String approvalId = proposed.path("data").path("approval_id").asText();
        assertEquals(0, countRows("SELECT COUNT(*) FROM reshipments WHERE store_id = ?", store));
        assertEquals(10L, jdbcTemplate.queryForObject(
                "SELECT on_hand FROM inventory WHERE store_id = ? AND sku_id = ?", Long.class,
                store, product.skuId()));
        JsonNode replay = invokeOk(token, run, "propose_reship", reshipArgs,
                "it-reship-key-0001");
        assertEquals(approvalId, replay.path("data").path("approval_id").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM approval_requests WHERE store_id = ? "
                + "AND action_type = 'RESHIP_ORDER'", store));

        ResponseEntity<JsonNode> approved = approve(store, approver, approvalId,
                "it-reship-approve-01", "同意补发");
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        Map<String, Object> reship = jdbcTemplate.queryForMap(
                "SELECT id, status, approval_id, order_id FROM reshipments WHERE approval_id = ?",
                approvalId);
        String reshipmentId = String.valueOf(reship.get("id"));
        assertEquals("CREATED", reship.get("status"));
        assertEquals(orderId, reship.get("order_id"));
        assertEquals(1, countRows("SELECT COUNT(*) FROM reshipment_items WHERE reshipment_id = ? "
                + "AND order_item_id = ? AND sku_id = ? AND quantity = 1", reshipmentId, orderItemId,
                product.skuId()));
        assertEquals(9L, jdbcTemplate.queryForObject(
                "SELECT on_hand FROM inventory WHERE store_id = ? AND sku_id = ?", Long.class,
                store, product.skuId()));
        Map<String, Object> log = jdbcTemplate.queryForMap(
                "SELECT change_type, delta_on_hand, biz_type, biz_id, source FROM inventory_logs "
                        + "WHERE store_id = ? AND sku_id = ? AND change_type = 'RESHIP_DEDUCT'",
                store, product.skuId());
        assertEquals(-1L, ((Number) log.get("delta_on_hand")).longValue());
        assertEquals("RESHIPMENT", log.get("biz_type"));
        assertEquals(reshipmentId, log.get("biz_id"));
        assertEquals("APPROVAL_WORKER", log.get("source"));
        Map<String, Object> logistics = jdbcTemplate.queryForMap(
                "SELECT id, shipment_type, reshipment_id, status, tracking_no FROM logistics "
                        + "WHERE store_id = ? AND order_id = ? AND shipment_type = 'RESHIP'", store, orderId);
        assertEquals(reshipmentId, logistics.get("reshipment_id"));
        assertEquals("CREATED", logistics.get("status"));
        assertTrue(String.valueOf(logistics.get("tracking_no")).startsWith("MOCKTRACK-RESHIP-"));
        assertEquals("DELIVERED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, orderId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND aggregate_id = ? AND event_type = 'logistics.updated'", store,
                logistics.get("id")));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'RESHIP_ORDER_EXECUTED' AND biz_id = ?", store, reshipmentId));

        // Insufficient inventory: approval execution fails, no reshipment/inventory change.
        setInventoryDirect(store, product.skuId(), 0, 0, 0);
        String secondOrder = insertOrderRaw(store, buyer.id(), "DELIVERED", now.minusDays(1),
                now.minusDays(1), now.minusHours(20), now.minusHours(2), null, null, 1000, 0, 0,
                1000, 0);
        String secondItem = UuidV7.nextString();
        jdbcTemplate.update("INSERT INTO order_items (id, order_id, store_id, product_id, sku_id, "
                        + "title_snapshot, spec_snapshot_json, unit_price_cents, quantity, "
                        + "line_amount_cents, discount_share_cents, paid_amount_cents, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, '补发测试商品', NULL, 1000, 1, 1000, 0, 1000, ?, ?)",
                secondItem, secondOrder, store, product.productId(), product.skuId(),
                Timestamp.valueOf(now.minusHours(20)), Timestamp.valueOf(now.minusHours(20)));
        JsonNode secondProposal = invokeOk(token, run, "propose_reship",
                TestHttpSupport.map("order_id", secondOrder,
                        "items", List.of(TestHttpSupport.map("order_item_id", secondItem,
                                "quantity", 1)), "reason", "库存不足补发"),
                "it-reship-key-0002");
        String secondApproval = secondProposal.path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> failed = approve(store, approver, secondApproval,
                "it-reship-approve-02", "同意");
        assertEquals(200, failed.getStatusCode().value(), String.valueOf(failed.getBody()));
        assertEquals("EXECUTION_FAILED", failed.getBody().path("data").path("status").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM reshipments WHERE store_id = ?", store));
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT on_hand FROM inventory WHERE store_id = ? AND sku_id = ?", Long.class,
                store, product.skuId()));
        assertEquals("INVENTORY_INSUFFICIENT", jdbcTemplate.queryForObject(
                "SELECT execution_error_type FROM approval_requests WHERE id = ?", String.class,
                secondApproval));
    }

    @Test
    void directWriteIdempotencyReplaysAndRejectsChangedBody() {
        TestUser admin = newDirectUser("dw_admin", "管理员");
        String store = newStore(admin, "DirectWrite Store");
        TestUser ops = newMember(store, "dw_ops", "OPS", "运营");
        String run = UuidV7.nextString();
        String token = delegate(ops, store, run);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        Map<String, Object> couponArgs = new LinkedHashMap<>();
        couponArgs.put("name", "工具优惠券" + suffix());
        couponArgs.put("coupon_type", "AMOUNT_OFF");
        couponArgs.put("threshold_cents", 1000);
        couponArgs.put("discount_amount_cents", 100);
        couponArgs.put("scope_type", "ALL_STORE_PRODUCTS");
        couponArgs.put("total_quantity", 10);
        couponArgs.put("per_user_limit", 1);
        couponArgs.put("claim_start_at", now.minusHours(1).toInstant(ZoneOffset.UTC).toString());
        couponArgs.put("claim_end_at", now.plusDays(2).toInstant(ZoneOffset.UTC).toString());
        couponArgs.put("use_start_at", now.minusHours(1).toInstant(ZoneOffset.UTC).toString());
        couponArgs.put("use_end_at", now.plusDays(2).toInstant(ZoneOffset.UTC).toString());
        JsonNode first = invokeOk(token, run, "create_coupon_plan", couponArgs, "it-coupon-0001");
        assertEquals("OK", first.path("data").path("status").asText());
        String couponId = first.path("data").path("data").path("id").asText();
        assertEquals("DRAFT", first.path("data").path("data").path("status").asText());
        JsonNode replay = invokeOk(token, run, "create_coupon_plan", couponArgs, "it-coupon-0001");
        assertEquals(couponId, replay.path("data").path("data").path("id").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM coupons WHERE store_id = ?", store));

        Map<String, Object> changed = new LinkedHashMap<>(couponArgs);
        changed.put("total_quantity", 11);
        JsonNode conflict = invokeOk(token, run, "create_coupon_plan", changed, "it-coupon-0001");
        assertEquals("FAILED", conflict.path("data").path("status").asText());
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.path("data").path("error_code").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM coupons WHERE store_id = ?", store));
    }

    @Test
    void proposePurchaseOrderRequiresFourFieldsAndOnlyProposesUntilApproved() {
        TestUser admin = newDirectUser("po_admin", "管理员");
        String store = newStore(admin, "Purchase Tool Store");
        TestUser ops = newMember(store, "po_ops", "OPS", "运营");
        TestUser approver = newMember(store, "po_appr", "APPROVER", "审批人");
        String categoryId = newCategory("pocat");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_po_" + suffix(),
                "采购测试商品", 1000, 400);
        String run = UuidV7.nextString();
        String token = delegate(ops, store, run);
        LocalDateTime expectedAt = LocalDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0);

        JsonNode missingExpected = invokeOk(token, run, "propose_purchase_order",
                TestHttpSupport.map("sku_id", product.skuId(), "quantity", 5,
                        "supplier", "测试供应商"), "it-po-missing-exp");
        assertEquals("FAILED", missingExpected.path("data").path("status").asText());
        assertEquals("VALIDATION_ERROR", missingExpected.path("data").path("error_code").asText());
        JsonNode missingSupplier = invokeOk(token, run, "propose_purchase_order",
                TestHttpSupport.map("sku_id", product.skuId(), "quantity", 5,
                        "expected_at", expectedAt.toInstant(ZoneOffset.UTC).toString()),
                "it-po-missing-sup");
        assertEquals("FAILED", missingSupplier.path("data").path("status").asText());
        assertEquals("VALIDATION_ERROR", missingSupplier.path("data").path("error_code").asText());
        assertEquals(0, countRows("SELECT COUNT(*) FROM approval_requests WHERE store_id = ? "
                + "AND action_type = 'CREATE_PURCHASE_ORDER'", store));

        JsonNode proposed = invokeOk(token, run, "propose_purchase_order",
                TestHttpSupport.map("sku_id", product.skuId(), "quantity", 5,
                        "supplier", "测试供应商",
                        "expected_at", expectedAt.toInstant(ZoneOffset.UTC).toString()),
                "it-po-propose-0001");
        assertEquals("WAITING_HUMAN", proposed.path("data").path("status").asText());
        String approvalId = proposed.path("data").path("approval_id").asText();
        assertTrue(approvalId.length() == 36);
        assertEquals(1, countRows("SELECT COUNT(*) FROM approval_requests WHERE id = ? "
                + "AND action_type = 'CREATE_PURCHASE_ORDER' AND approval_mode = 'APPROVAL' "
                + "AND status = 'PENDING'", approvalId));
        assertEquals(0, countRows("SELECT COUNT(*) FROM purchase_orders WHERE store_id = ?", store));

        ResponseEntity<JsonNode> approved = approve(store, approver, approvalId,
                "it-po-approve-0001", "同意采购");
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        Map<String, Object> order = jdbcTemplate.queryForMap(
                "SELECT sku_id, quantity, supplier, status, approval_id FROM purchase_orders "
                        + "WHERE store_id = ?", store);
        assertEquals(product.skuId(), order.get("sku_id"));
        assertEquals(5, ((Number) order.get("quantity")).intValue());
        assertEquals("测试供应商", order.get("supplier"));
        assertEquals("ORDERED", order.get("status"));
        assertEquals(approvalId, order.get("approval_id"));
    }

    @Test
    void customerSupportAndRefundToolsAreRealScopedAndHitlSafe() {
        TestUser admin = newDirectUser("cs_admin", "管理员");
        String store = newStore(admin, "Support Tool Store");
        TestUser ops = newMember(store, "cs_ops", "OPS", "运营");
        TestUser cs = newMember(store, "cs_cs", "CS", "客服");
        TestUser buyer = newDirectUser("cs_buyer", "买家");
        String categoryId = newCategory("cscat");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_cs_" + suffix(),
                "客服测试商品", 1000, 400);
        setInventoryDirect(store, product.skuId(), 50, 0, 0);
        jdbcTemplate.update("UPDATE products SET status = 'ONLINE' WHERE id = ?",
                product.productId());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        OrderItemFixture paid = insertPaidOrderItem(store, buyer.id(), product.productId(),
                product.skuId(), 2, 1000, now.minusMinutes(10));
        String trackingNo = "IT-TRK-" + suffix();
        insertLogisticsRaw(store, paid.orderId(), "IN_TRANSIT", trackingNo,
                now.minusMinutes(5), now.minusMinutes(5));
        String ticketId = createMallTicket(buyer, store, paid.orderId(), "LOGISTICS", "物流查询");
        String csRun = UuidV7.nextString();
        String csToken = delegate(cs, store, csRun);

        JsonNode orderDetail = invokeOk(csToken, csRun, "get_order_detail",
                Map.of("order_id", paid.orderId()), "it-cs-read-01");
        assertEquals(paid.orderId(), orderDetail.path("data").path("data").path("id").asText());
        assertTrue(orderDetail.path("data").path("data").path("items").size() >= 1);
        JsonNode logistics = invokeOk(csToken, csRun, "get_logistics_status",
                Map.of("order_id", paid.orderId()), "it-cs-read-02");
        assertEquals(trackingNo, logistics.path("data").path("data").path("tracking_no").asText());
        assertEquals("IN_TRANSIT", logistics.path("data").path("data").path("status").asText());
        JsonNode byTracking = invokeOk(csToken, csRun, "get_logistics_status",
                Map.of("tracking_no", trackingNo), "it-cs-read-03");
        assertEquals(paid.orderId(), byTracking.path("data").path("data").path("order_id").asText());
        JsonNode productRead = invokeOk(csToken, csRun, "get_product",
                Map.of("product_id", product.productId()), "it-cs-read-04");
        assertEquals(product.productId(), productRead.path("data").path("data").path("id").asText());
        JsonNode inventoryRead = invokeOk(csToken, csRun, "get_inventory",
                Map.of("sku_id", product.skuId()), "it-cs-read-05");
        assertEquals(product.skuId(), inventoryRead.path("data").path("data").path("sku_id").asText());

        JsonNode draft = invokeOk(csToken, csRun, "draft_customer_reply",
                TestHttpSupport.map("ticket_id", ticketId,
                        "content", "您好，您的订单已发货，请留意物流。"), "it-cs-draft-01");
        String messageId = draft.path("data").path("data").path("id").asText();
        assertEquals("DRAFT", draft.path("data").path("data").path("status").asText());
        Map<String, Object> draftRow = jdbcTemplate.queryForMap(
                "SELECT status, sent_at, sender_type, run_id FROM support_messages WHERE id = ?",
                messageId);
        assertEquals("DRAFT", draftRow.get("status"));
        assertEquals(null, draftRow.get("sent_at"));
        assertEquals("AGENT", draftRow.get("sender_type"));
        assertEquals(csRun, draftRow.get("run_id"));
        assertEquals("OPEN", jdbcTemplate.queryForObject(
                "SELECT status FROM support_tickets WHERE id = ?", String.class, ticketId));

        JsonNode send = invokeOk(csToken, csRun, "send_customer_reply",
                TestHttpSupport.map("ticket_id", ticketId, "message_id", messageId),
                "it-cs-send-01");
        assertEquals("WAITING_HUMAN", send.path("data").path("status").asText());
        String sendApprovalId = send.path("data").path("approval_id").asText();
        assertEquals(csRun, jdbcTemplate.queryForObject(
                "SELECT agent_run_id FROM approval_requests WHERE id = ?", String.class,
                sendApprovalId));
        assertEquals("DRAFT", jdbcTemplate.queryForObject(
                "SELECT status FROM support_messages WHERE id = ?", String.class, messageId));
        assertEquals("OPEN", jdbcTemplate.queryForObject(
                "SELECT status FROM support_tickets WHERE id = ?", String.class, ticketId));
        ResponseEntity<JsonNode> confirmSend = confirm(store, admin, sendApprovalId,
                "it-cs-confirm-01", null);
        assertEquals(200, confirmSend.getStatusCode().value(),
                String.valueOf(confirmSend.getBody()));
        assertEquals("EXECUTED", confirmSend.getBody().path("data").path("status").asText());
        assertEquals("SENT", jdbcTemplate.queryForObject(
                "SELECT status FROM support_messages WHERE id = ?", String.class, messageId));
        assertEquals("WAITING_USER", jdbcTemplate.queryForObject(
                "SELECT status FROM support_tickets WHERE id = ?", String.class, ticketId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'SUPPORT_MESSAGE_SENT' AND biz_id = ?", store, ticketId));

        // propose_refund creates an APPROVAL proposal and pending refund only, linked to the run.
        Map<String, Object> refundArgs = TestHttpSupport.map("order_id", paid.orderId(),
                "refund_type", "REFUND_ONLY", "items", List.of(paid.itemId()),
                "reason_code", "BUYER_REMORSE");
        JsonNode refundProposal = invokeOk(csToken, csRun, "propose_refund", refundArgs,
                "it-cs-refund-01");
        assertEquals("WAITING_HUMAN", refundProposal.path("data").path("status").asText());
        String refundApproval = refundProposal.path("data").path("approval_id").asText();
        Map<String, Object> refundApprovalRow = jdbcTemplate.queryForMap(
                "SELECT action_type, approval_mode, status, agent_run_id, requester_user_id "
                        + "FROM approval_requests WHERE id = ?", refundApproval);
        assertEquals("CREATE_REFUND", refundApprovalRow.get("action_type"));
        assertEquals("APPROVAL", refundApprovalRow.get("approval_mode"));
        assertEquals("PENDING", refundApprovalRow.get("status"));
        assertEquals(csRun, refundApprovalRow.get("agent_run_id"));
        assertEquals(cs.id(), refundApprovalRow.get("requester_user_id"));
        Map<String, Object> pendingRefund = jdbcTemplate.queryForMap(
                "SELECT status, amount_cents, refund_type FROM refunds WHERE approval_id = ?",
                refundApproval);
        assertEquals("PENDING_APPROVAL", pendingRefund.get("status"));
        assertEquals(2000L, ((Number) pendingRefund.get("amount_cents")).longValue());
        assertEquals("REFUND_ONLY", pendingRefund.get("refund_type"));
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, paid.orderId()));
        assertEquals(0, countRows("SELECT COUNT(*) FROM refunds WHERE store_id = ? "
                + "AND status IN ('REFUNDING','SUCCEEDED')", store));

        // propose_compensation also creates only an APPROVAL proposal (separate paid order).
        OrderItemFixture paid2 = insertPaidOrderItem(store, buyer.id(), product.productId(),
                product.skuId(), 1, 1000, now.minusMinutes(5));
        JsonNode compProposal = invokeOk(csToken, csRun, "propose_compensation",
                TestHttpSupport.map("order_id", paid2.orderId(), "amount_cents", 300,
                        "reason_code", "LATE_DELIVERY"), "it-cs-comp-01");
        assertEquals("WAITING_HUMAN", compProposal.path("data").path("status").asText());
        String compApproval = compProposal.path("data").path("approval_id").asText();
        Map<String, Object> compApprovalRow = jdbcTemplate.queryForMap(
                "SELECT action_type, approval_mode, status, agent_run_id FROM approval_requests "
                        + "WHERE id = ?", compApproval);
        assertEquals("CREATE_COMPENSATION", compApprovalRow.get("action_type"));
        assertEquals("APPROVAL", compApprovalRow.get("approval_mode"));
        assertEquals("PENDING", compApprovalRow.get("status"));
        assertEquals(csRun, compApprovalRow.get("agent_run_id"));
        Map<String, Object> pendingComp = jdbcTemplate.queryForMap(
                "SELECT status, amount_cents, refund_type FROM refunds WHERE approval_id = ?",
                compApproval);
        assertEquals("PENDING_APPROVAL", pendingComp.get("status"));
        assertEquals(300L, ((Number) pendingComp.get("amount_cents")).longValue());
        assertEquals("COMPENSATION", pendingComp.get("refund_type"));
        assertEquals(0, countRows("SELECT COUNT(*) FROM refunds WHERE store_id = ? "
                + "AND status IN ('REFUNDING','SUCCEEDED')", store));

        // Cross-store resources are rejected with CROSS_STORE_ACCESS and create nothing.
        TestUser adminB = newDirectUser("csb_admin", "他店管理员");
        String storeB = newStore(adminB, "Support Other Store");
        TestUser opsB = newMember(storeB, "csb_ops", "OPS", "他店运营");
        String categoryB = newCategory("csbcat");
        ProductFixture productB = createProduct(storeB, opsB, categoryB, "spu_csb_" + suffix(),
                "他店客服商品", 1000, 400);
        OrderItemFixture paidB = insertPaidOrderItem(storeB, buyer.id(), productB.productId(),
                productB.skuId(), 1, 1000, now.minusMinutes(5));
        String ticketB = createMallTicket(buyer, storeB, paidB.orderId(), "LOGISTICS", "他店工单");

        JsonNode crossOrder = invokeOk(csToken, csRun, "get_order_detail",
                Map.of("order_id", paidB.orderId()), "it-cs-cross-01");
        assertEquals("REJECTED", crossOrder.path("data").path("status").asText());
        assertEquals("CROSS_STORE_ACCESS", crossOrder.path("data").path("error_code").asText());
        JsonNode crossTicket = invokeOk(csToken, csRun, "get_support_ticket",
                Map.of("ticket_id", ticketB), "it-cs-cross-02");
        assertEquals("REJECTED", crossTicket.path("data").path("status").asText());
        assertEquals("CROSS_STORE_ACCESS", crossTicket.path("data").path("error_code").asText());
        JsonNode crossDraft = invokeOk(csToken, csRun, "draft_customer_reply",
                TestHttpSupport.map("ticket_id", ticketB, "content", "越权回复"),
                "it-cs-cross-03");
        assertEquals("REJECTED", crossDraft.path("data").path("status").asText());
        assertEquals("CROSS_STORE_ACCESS", crossDraft.path("data").path("error_code").asText());
        JsonNode crossRefund = invokeOk(csToken, csRun, "propose_refund",
                TestHttpSupport.map("order_id", paidB.orderId(), "refund_type", "REFUND_ONLY",
                        "items", List.of(paidB.itemId()), "reason_code", "OTHER"),
                "it-cs-cross-04");
        assertEquals("REJECTED", crossRefund.path("data").path("status").asText());
        assertEquals("CROSS_STORE_ACCESS", crossRefund.path("data").path("error_code").asText());
        assertEquals(0, countRows("SELECT COUNT(*) FROM refunds WHERE store_id = ?", storeB));
        assertEquals(0, countRows("SELECT COUNT(*) FROM approval_requests WHERE store_id = ?",
                storeB));
    }

    private String delegate(TestUser user, String storeId, String runId) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        headers.setBearerAuth(user.token());
        headers.set("X-Service-Token", "test-service-token");
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate,
                url("/api/internal/auth/delegation"),
                TestHttpSupport.map("store_id", storeId, "run_id", runId), headers);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        return response.getBody().path("data").path("delegation_token").asText();
    }

    private JsonNode invokeOk(String token, String runId, String tool, Map<String, Object> args,
                              String idemKey) {
        ResponseEntity<JsonNode> response = invokeRaw(token, runId, tool, args, idemKey, null);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertEquals("OK", response.getBody().path("code").asText(), String.valueOf(response.getBody()));
        return response.getBody();
    }

    private ResponseEntity<JsonNode> invokeRaw(String token, String runId, String tool,
                                               Map<String, Object> args, String idemKey,
                                               String bodyRunOverride) {
        HttpHeaders headers = internalHeaders(token, runId, "trace-it-" + suffix());
        String bodyRun = bodyRunOverride == null ? runId : bodyRunOverride;
        return TestHttpSupport.post(restTemplate, url("/api/internal/tools/invoke"),
                requestBody(bodyRun, tool, args, idemKey, idemKey,
                        "call-" + suffix(), "step-1"), headers);
    }

    private HttpHeaders internalHeaders(String delegationToken, String runId, String traceId) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        headers.setBearerAuth(delegationToken);
        headers.set("X-Service-Token", "test-service-token");
        headers.set("X-Agent-Run-Id", runId);
        headers.set("X-Trace-Id", traceId);
        return headers;
    }

    private Map<String, Object> requestBody(String runId, String tool, Map<String, Object> args,
                                            String idempotencyKey, String ignoredKey, String callId,
                                            String stepId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tool_name", tool);
        body.put("args", args);
        body.put("run_id", runId);
        body.put("step_id", stepId);
        body.put("call_id", callId);
        if (idempotencyKey != null) {
            body.put("idempotency_key", idempotencyKey);
        }
        return body;
    }

    private static String suffix() {
        return UuidV7.nextString().substring(0, 8);
    }
}
