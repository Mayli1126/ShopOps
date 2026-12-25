package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.AuthTestBase;
import com.shopops.support.CatalogFixtureSupport;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpsProductReadIT extends AuthTestBase {
    private static final LocalDateTime BASE = LocalDateTime.now(ZoneOffset.UTC).minusHours(10).withNano(0);

    private CatalogFixtureSupport fixture;
    private final List<String> createdStoreIds = new ArrayList<>();

    @BeforeEach
    void setUpCatalogFixture() {
        fixture = new CatalogFixtureSupport(jdbcTemplate);
    }

    @AfterEach
    void cleanCatalogFixture() {
        if (fixture != null) {
            fixture.cleanup();
        }
        for (String storeId : createdStoreIds) {
            jdbcTemplate.update("DELETE FROM store_members WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM stores WHERE id = ?", storeId);
        }
        createdStoreIds.clear();
    }

    @Test
    void opsReadIsScopedToStoreAndAvailableToAllStoreRoles() {
        RegisteredUser owner = register("t07owner", PASSWORD);
        Session ownerSession = login(owner.username(), PASSWORD);
        String storeId = createStoreAndTrack(ownerSession.accessToken(), "T07 Ops Store");

        RegisteredUser ops = register("t07ops", PASSWORD);
        RegisteredUser cs = register("t07cs", PASSWORD);
        RegisteredUser approver = register("t07approver", PASSWORD);
        Session opsSession = login(ops.username(), PASSWORD);
        Session csSession = login(cs.username(), PASSWORD);
        Session approverSession = login(approver.username(), PASSWORD);
        assertEquals(201, addMember(ownerSession.accessToken(), storeId, ops.id(), "OPS")
                .getStatusCode().value());
        assertEquals(201, addMember(ownerSession.accessToken(), storeId, cs.id(), "CS")
                .getStatusCode().value());
        assertEquals(201, addMember(ownerSession.accessToken(), storeId, approver.id(), "APPROVER")
                .getStatusCode().value());

        String root = fixture.createCategory(UuidV7.nextString(), "Ops Root", null, 200, "ACTIVE");
        String leaf = fixture.createCategory(UuidV7.nextString(), "Ops Leaf", root, 201, "ACTIVE");
        String online = fixture.createProduct(UuidV7.nextString(), storeId, leaf, "SPU-OPS-ONLINE",
                "Ops Online Product", "OpsBrand", "ops description", "ONLINE", null, BASE);
        String draft = fixture.createProduct(UuidV7.nextString(), storeId, leaf, "SPU-OPS-DRAFT",
                "Ops Draft Product", "OpsBrand", "draft description", "DRAFT", null, BASE.plusMinutes(1));
        String offline = fixture.createProduct(UuidV7.nextString(), storeId, leaf, "SPU-OPS-OFFLINE",
                "Ops Offline Product", "OpsBrand", "offline description", "OFFLINE", null, BASE.plusMinutes(2));
        String deleted = fixture.createProduct(UuidV7.nextString(), storeId, leaf, "SPU-OPS-DELETED",
                "Ops Deleted Product", "OpsBrand", "deleted description", "ONLINE", BASE.minusMinutes(1), BASE);

        String sku1 = fixture.createSku(UuidV7.nextString(), storeId, online, "SKU-OPS-1",
                "{\"color\":\"red\"}", 1500, 800, "ACTIVE", BASE);
        fixture.createInventory(sku1, storeId, 10, 2, 1);
        String sku2 = fixture.createSku(UuidV7.nextString(), storeId, online, "SKU-OPS-2",
                "{\"color\":\"blue\"}", 1200, 700, "DISABLED", BASE);
        fixture.createInventory(sku2, storeId, 5, 0, 0);
        fixture.createVersion(UuidV7.nextString(), storeId, online, 1,
                "{\"title\":\"v1 snapshot\",\"skus\":[]}", null, owner.id(), "CREATE", BASE);
        fixture.createVersion(UuidV7.nextString(), storeId, online, 2,
                "{\"title\":\"v2 snapshot\",\"skus\":[]}", "{\"status\":\"PASS\"}", owner.id(), "DRAFT_EDIT",
                BASE.plusMinutes(5));
        fixture.createComplianceCheck(UuidV7.nextString(), storeId, online, 1, "PASS", "[]",
                "t07-checker", BASE.plusMinutes(2));

        List<Session> allRoles = List.of(ownerSession, opsSession, csSession, approverSession);
        for (Session session : allRoles) {
            ResponseEntity<JsonNode> list = TestHttpSupport.get(restTemplate,
                    url("/api/ops/products?page=1&page_size=100"),
                    TestHttpSupport.headers(TestHttpSupport.uniqueIp(), session.accessToken(), null, storeId));
            assertEquals(200, list.getStatusCode().value(), String.valueOf(list.getBody()));
            JsonNode data = list.getBody().path("data");
            assertEquals(3, data.path("total").asInt());
            Set<String> ids = ids(data.path("items"));
            assertTrue(ids.containsAll(Set.of(online, draft, offline)));
            assertFalse(ids.contains(deleted));
            JsonNode onlineSummary = findById(data.path("items"), online);
            assertNotNull(onlineSummary);
            assertEquals("SPU-OPS-ONLINE", onlineSummary.path("spu_code").asText());
            assertEquals("ONLINE", onlineSummary.path("status").asText());
            assertEquals(1500, onlineSummary.path("min_price_cents").asInt());
            assertTrue(onlineSummary.has("compliance_status"));
            assertTrue(onlineSummary.has("risk_level"));
            assertTrue(onlineSummary.has("version"));
            assertTrue(onlineSummary.has("current_version_no"));
            assertFalse(onlineSummary.has("cost_cents"));

            ResponseEntity<JsonNode> detail = TestHttpSupport.get(restTemplate,
                    url("/api/ops/products/" + online),
                    TestHttpSupport.headers(TestHttpSupport.uniqueIp(), session.accessToken(), null, storeId));
            assertEquals(200, detail.getStatusCode().value(), String.valueOf(detail.getBody()));
            JsonNode product = detail.getBody().path("data");
            assertEquals(online, product.path("id").asText());
            assertEquals(storeId, product.path("store_id").asText());
            assertEquals(1500, product.path("min_price_cents").asInt());
            assertTrue(product.has("compliance"));
            assertEquals("PASS", product.path("compliance").path("status").asText());
            assertEquals(1, product.path("compliance").path("version_no").asInt());
            assertTrue(product.has("current_approval"));
            assertTrue(product.path("current_approval").isNull());
            assertTrue(product.path("skus").isArray());
            assertEquals(2, product.path("skus").size());
            JsonNode sku1Node = findSkuByCode(product.path("skus"), "SKU-OPS-1");
            assertNotNull(sku1Node);
            assertEquals(800, sku1Node.path("cost_cents").asInt());
            assertEquals(7, sku1Node.path("available").asInt());
            JsonNode sku2Node = findSkuByCode(product.path("skus"), "SKU-OPS-2");
            assertNotNull(sku2Node);
            assertEquals("DISABLED", sku2Node.path("status").asText());
            assertEquals(5, sku2Node.path("available").asInt());
            assertTrue(detail.getBody().toString().contains("cost_cents"));
        }

        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), opsSession.accessToken(), null, storeId);
        ResponseEntity<JsonNode> offlineFilter = TestHttpSupport.get(restTemplate,
                url("/api/ops/products?status=OFFLINE"), headers);
        assertEquals(1, offlineFilter.getBody().path("data").path("total").asInt());
        assertEquals(offline, offlineFilter.getBody().path("data").path("items").get(0).path("id").asText());

        ResponseEntity<JsonNode> deletedFilter = TestHttpSupport.get(restTemplate,
                url("/api/ops/products?status=DELETED"), headers);
        assertEquals(0, deletedFilter.getBody().path("data").path("total").asInt());

        ResponseEntity<JsonNode> rootFilter = TestHttpSupport.get(restTemplate,
                url("/api/ops/products?category_id=" + root), headers);
        assertEquals(3, rootFilter.getBody().path("data").path("total").asInt());

        ResponseEntity<JsonNode> spuKeyword = TestHttpSupport.get(restTemplate,
                url("/api/ops/products?keyword=SPU-OPS-ONLINE"), headers);
        assertEquals(1, spuKeyword.getBody().path("data").path("total").asInt());
        assertEquals(online, spuKeyword.getBody().path("data").path("items").get(0).path("id").asText());

        ResponseEntity<JsonNode> invalidStatus = TestHttpSupport.get(restTemplate,
                url("/api/ops/products?status=NOT_A_STATUS"), headers);
        assertEquals(400, invalidStatus.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", invalidStatus.getBody().path("code").asText());
        assertEquals(400, TestHttpSupport.get(restTemplate,
                url("/api/ops/products?page_size=101"), headers).getStatusCode().value());
        assertEquals(400, TestHttpSupport.get(restTemplate,
                url("/api/ops/products?sort=updated_at"), headers).getStatusCode().value());

        ResponseEntity<JsonNode> ascPage = TestHttpSupport.get(restTemplate,
                url("/api/ops/products?sort=created_at&page=1&page_size=2"), headers);
        assertEquals(2, ascPage.getBody().path("data").path("items").size());
        assertEquals(online, ascPage.getBody().path("data").path("items").get(0).path("id").asText());
        assertEquals(draft, ascPage.getBody().path("data").path("items").get(1).path("id").asText());

        ResponseEntity<JsonNode> versions = TestHttpSupport.get(restTemplate,
                url("/api/ops/products/" + online + "/versions?page=1&page_size=1"), headers);
        assertEquals(200, versions.getStatusCode().value(), String.valueOf(versions.getBody()));
        JsonNode versionData = versions.getBody().path("data");
        assertEquals(2, versionData.path("total").asInt());
        assertEquals(1, versionData.path("items").size());
        JsonNode v2 = versionData.path("items").get(0);
        assertEquals(2, v2.path("version_no").asInt());
        assertTrue(v2.path("snapshot_json").isObject());
        assertEquals("v2 snapshot", v2.path("snapshot_json").path("title").asText());
        assertEquals("DRAFT_EDIT", v2.path("source").asText());
        ResponseEntity<JsonNode> versionsPage2 = TestHttpSupport.get(restTemplate,
                url("/api/ops/products/" + online + "/versions?page=2&page_size=1"), headers);
        assertEquals(1, versionsPage2.getBody().path("data").path("items").get(0).path("version_no").asInt());

        ResponseEntity<JsonNode> deletedDetail = TestHttpSupport.get(restTemplate,
                url("/api/ops/products/" + deleted), headers);
        assertEquals(404, deletedDetail.getStatusCode().value());
        assertEquals("NOT_FOUND", deletedDetail.getBody().path("code").asText());

        assertEquals(401, TestHttpSupport.get(restTemplate, url("/api/ops/products"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, storeId)).getStatusCode().value());
        ResponseEntity<JsonNode> missingStore = TestHttpSupport.get(restTemplate, url("/api/ops/products"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), opsSession.accessToken(), null, null));
        assertEquals(403, missingStore.getStatusCode().value());
        assertEquals("FORBIDDEN", missingStore.getBody().path("code").asText());

        RegisteredUser consumer = register("t07consumer", PASSWORD);
        Session consumerSession = login(consumer.username(), PASSWORD);
        ResponseEntity<JsonNode> consumerList = TestHttpSupport.get(restTemplate, url("/api/ops/products"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), consumerSession.accessToken(), null, storeId));
        assertEquals(403, consumerList.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", consumerList.getBody().path("code").asText());

        PlatformUser platformAdmin = insertPlatformAdmin();
        Session adminSession = login(platformAdmin.username(), platformAdmin.password());
        ResponseEntity<JsonNode> adminList = TestHttpSupport.get(restTemplate, url("/api/ops/products"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), adminSession.accessToken(), null, storeId));
        assertEquals(403, adminList.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", adminList.getBody().path("code").asText());
    }

    @Test
    void crossStoreProductReadIsDeniedAndAudited() {
        RegisteredUser owner1 = register("t07owner1", PASSWORD);
        Session owner1Session = login(owner1.username(), PASSWORD);
        String store1 = createStoreAndTrack(owner1Session.accessToken(), "T07 Store One");

        RegisteredUser owner2 = register("t07owner2", PASSWORD);
        Session owner2Session = login(owner2.username(), PASSWORD);
        String store2 = createStoreAndTrack(owner2Session.accessToken(), "T07 Store Two");

        String category = fixture.createCategory(UuidV7.nextString(), "Cross Store Leaf", null, 210, "ACTIVE");
        String foreignProduct = fixture.createProduct(UuidV7.nextString(), store2, category,
                "SPU-CROSS-1", "Foreign Product", "BrandF", "foreign", "ONLINE", null, BASE);
        fixture.createVersion(UuidV7.nextString(), store2, foreignProduct, 1,
                "{\"title\":\"foreign\"}", null, owner2.id(), "CREATE", BASE);

        HttpHeaders store1Headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(),
                owner1Session.accessToken(), null, store1);
        ResponseEntity<JsonNode> foreignDetail = TestHttpSupport.get(restTemplate,
                url("/api/ops/products/" + foreignProduct), store1Headers);
        assertEquals(403, foreignDetail.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", foreignDetail.getBody().path("code").asText());

        ResponseEntity<JsonNode> foreignVersions = TestHttpSupport.get(restTemplate,
                url("/api/ops/products/" + foreignProduct + "/versions"), store1Headers);
        assertEquals(403, foreignVersions.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", foreignVersions.getBody().path("code").asText());

        Integer audits = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE action = 'CROSS_STORE_ACCESS_DENIED' "
                        + "AND store_id = ? AND actor_id = ?", Integer.class, store2, owner1.id());
        assertTrue(audits != null && audits >= 2);

        ResponseEntity<JsonNode> ownList = TestHttpSupport.get(restTemplate, url("/api/ops/products?page_size=100"),
                store1Headers);
        assertEquals(200, ownList.getStatusCode().value());
        assertFalse(ids(ownList.getBody().path("data").path("items")).contains(foreignProduct));

        HttpHeaders store2Headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(),
                owner1Session.accessToken(), null, store2);
        ResponseEntity<JsonNode> crossStoreList = TestHttpSupport.get(restTemplate,
                url("/api/ops/products"), store2Headers);
        assertEquals(403, crossStoreList.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", crossStoreList.getBody().path("code").asText());
        Integer headerAudits = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE action = 'CROSS_STORE_ACCESS_DENIED' "
                        + "AND store_id = ? AND actor_id = ?", Integer.class, store2, owner1.id());
        assertTrue(headerAudits != null && headerAudits >= 3);

        ResponseEntity<JsonNode> missing = TestHttpSupport.get(restTemplate,
                url("/api/ops/products/" + UUID.randomUUID()), store1Headers);
        assertEquals(404, missing.getStatusCode().value());
        assertEquals("NOT_FOUND", missing.getBody().path("code").asText());

        ResponseEntity<JsonNode> malformed = TestHttpSupport.get(restTemplate,
                url("/api/ops/products/not-a-uuid"), store1Headers);
        assertEquals(404, malformed.getStatusCode().value());
        assertEquals("NOT_FOUND", malformed.getBody().path("code").asText());
    }

    private String createStoreAndTrack(String accessToken, String name) {
        String id = createStore(accessToken, name);
        createdStoreIds.add(id);
        return id;
    }

    private static Set<String> ids(JsonNode items) {
        Set<String> values = new HashSet<>();
        if (items != null && items.isArray()) {
            for (JsonNode item : items) {
                values.add(item.path("id").asText());
            }
        }
        return values;
    }

    private static JsonNode findById(JsonNode items, String id) {
        if (items != null && items.isArray()) {
            for (JsonNode item : items) {
                if (id.equals(item.path("id").asText())) {
                    return item;
                }
            }
        }
        return null;
    }

    private static JsonNode findSkuByCode(JsonNode skus, String skuCode) {
        if (skus != null && skus.isArray()) {
            for (JsonNode sku : skus) {
                if (skuCode.equals(sku.path("sku_code").asText())) {
                    return sku;
                }
            }
        }
        return null;
    }
}
