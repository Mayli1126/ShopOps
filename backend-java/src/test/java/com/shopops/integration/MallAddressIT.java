package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.support.OrderTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MallAddressIT extends OrderTestBase {

    @Test
    void addressCrudOwnershipDefaultPaginationAndAuditMasking() {
        TestUser user = newUser("addr_user");
        TestUser other = newUser("addr_other");

        JsonNode empty = listAddresses(user, null, null);
        assertEquals(0, empty.path("items").size());
        assertEquals(0, empty.path("total").asInt());

        ResponseEntity<JsonNode> created1 = TestHttpSupport.post(restTemplate, url("/api/mall/addresses"),
                TestHttpSupport.map("recipient", "张三", "phone", "13800138000",
                        "province", "广东省", "city", "深圳市", "district", "南山区", "detail", "科技园路1号"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(201, created1.getStatusCode().value(), String.valueOf(created1.getBody()));
        JsonNode addr1 = created1.getBody().path("data");
        String addr1Id = addr1.path("id").asText();
        assertEquals(user.id(), addr1.path("user_id").asText());
        assertEquals("张三", addr1.path("recipient").asText());
        assertEquals("13800138000", addr1.path("phone").asText());
        assertEquals("科技园路1号", addr1.path("detail").asText());
        assertTrue(addr1.path("is_default").asBoolean(), "first address must become default");
        assertFalse(addr1.path("created_at").asText().isBlank());

        ResponseEntity<JsonNode> created2 = TestHttpSupport.post(restTemplate, url("/api/mall/addresses"),
                TestHttpSupport.map("recipient", "李四", "phone", "13900139000", "province", "广东省",
                        "city", "广州市", "detail", "天河路2号", "is_default", true),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(201, created2.getStatusCode().value());
        String addr2Id = created2.getBody().path("data").path("id").asText();
        assertTrue(created2.getBody().path("data").path("is_default").asBoolean());

        JsonNode listed = listAddresses(user, null, null);
        assertEquals(2, listed.path("total").asInt());
        assertEquals(addr2Id, listed.path("items").get(0).path("id").asText());
        assertEquals(addr1Id, listed.path("items").get(1).path("id").asText());
        assertFalse(listed.path("items").get(1).path("is_default").asBoolean());

       JsonNode page1 = listAddresses(user, 1, 1);
        assertEquals(2, page1.path("total").asInt());
        assertEquals(1, page1.path("items").size());
        assertEquals(addr2Id, page1.path("items").get(0).path("id").asText());
        JsonNode page2 = listAddresses(user, 2, 1);
        assertEquals(addr1Id, page2.path("items").get(0).path("id").asText());

        ResponseEntity<JsonNode> patchDefault = TestHttpSupport.patch(restTemplate,
                url("/api/mall/addresses/" + addr1Id),
                TestHttpSupport.map("is_default", true, "detail", "新地址99号"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, patchDefault.getStatusCode().value(), String.valueOf(patchDefault.getBody()));
        assertTrue(patchDefault.getBody().path("data").path("is_default").asBoolean());
        assertEquals("新地址99号", patchDefault.getBody().path("data").path("detail").asText());
        assertEquals("13800138000", patchDefault.getBody().path("data").path("phone").asText());
        listed = listAddresses(user, null, null);
        assertEquals(addr1Id, listed.path("items").get(0).path("id").asText());
        assertFalse(listed.path("items").get(1).path("is_default").asBoolean());

        ResponseEntity<JsonNode> setDefault = TestHttpSupport.post(restTemplate,
                url("/api/mall/addresses/" + addr2Id + "/default"), null,
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, setDefault.getStatusCode().value());
        assertTrue(setDefault.getBody().path("data").path("is_default").asBoolean());
        listed = listAddresses(user, null, null);
        assertEquals(addr2Id, listed.path("items").get(0).path("id").asText());
        assertFalse(listed.path("items").get(1).path("is_default").asBoolean());

        ResponseEntity<JsonNode> deleted = TestHttpSupport.delete(restTemplate,
                url("/api/mall/addresses/" + addr2Id),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, deleted.getStatusCode().value());
        assertEquals("DELETED", deleted.getBody().path("data").path("status").asText());
        listed = listAddresses(user, null, null);
        assertEquals(1, listed.path("total").asInt());
        assertFalse(listed.path("items").get(0).path("is_default").asBoolean(),
                "deleting default must not auto-promote another address");
        Integer deletedAt = jdbcTemplate.queryForObject(
                "SELECT CASE WHEN deleted_at IS NULL THEN 0 ELSE 1 END FROM user_addresses WHERE id = ?",
                Integer.class, addr2Id);
        assertEquals(1, deletedAt);

        assertEquals(404, TestHttpSupport.patch(restTemplate, url("/api/mall/addresses/" + addr1Id),
                TestHttpSupport.map("city", "北京市"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), other.token(), null, null)).getStatusCode().value());
        assertEquals(404, TestHttpSupport.delete(restTemplate, url("/api/mall/addresses/" + addr1Id),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), other.token(), null, null)).getStatusCode().value());
        assertEquals(404, TestHttpSupport.post(restTemplate, url("/api/mall/addresses/" + addr1Id + "/default"),
                null, TestHttpSupport.headers(TestHttpSupport.uniqueIp(), other.token(), null, null))
                .getStatusCode().value());
        assertEquals(0, listAddresses(other, null, null).path("items").size());

        ResponseEntity<JsonNode> badPhone = TestHttpSupport.post(restTemplate, url("/api/mall/addresses"),
                TestHttpSupport.map("recipient", "王五", "phone", "12345", "province", "广东省",
                        "city", "深圳市", "detail", "无效手机号"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(400, badPhone.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", badPhone.getBody().path("code").asText());
        assertEquals("phone", badPhone.getBody().path("details").path("field").asText());
        ResponseEntity<JsonNode> missingRecipient = TestHttpSupport.post(restTemplate, url("/api/mall/addresses"),
                TestHttpSupport.map("recipient", "", "phone", "13800138000", "province", "广东省",
                        "city", "深圳市", "detail", "缺少收件人"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(400, missingRecipient.getStatusCode().value());
        assertEquals("recipient", missingRecipient.getBody().path("details").path("field").asText());

        List<Map<String, Object>> audits = jdbcTemplate.queryForList(
                "SELECT store_id, action, before_json, after_json FROM audit_logs WHERE biz_type = 'USER_ADDRESS'");
        assertFalse(audits.isEmpty());
        for (Map<String, Object> row : audits) {
            assertEquals(SecurityAuditService.GLOBAL_AUDIT_STORE_ID, row.get("store_id"));
            String payload = String.valueOf(row.get("before_json")) + String.valueOf(row.get("after_json"));
            assertFalse(payload.contains("13800138000"), "full phone must be masked in audit");
            assertFalse(payload.contains("13900139000"), "full phone must be masked in audit");
            assertFalse(payload.contains("科技园路1号"), "full address detail must not enter audit");
            assertFalse(payload.contains("新地址99号"));
        }
    }

    private JsonNode listAddresses(TestUser user, Integer page, Integer pageSize) {
        String query = "";
        if (page != null || pageSize != null) {
            query = "?page=" + (page == null ? 1 : page) + "&page_size=" + (pageSize == null ? 20 : pageSize);
        }
        ResponseEntity<JsonNode> response = TestHttpSupport.get(restTemplate,
                url("/api/mall/addresses" + query),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        return response.getBody().path("data");
    }
}
