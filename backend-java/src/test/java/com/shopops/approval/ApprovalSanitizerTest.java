package com.shopops.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.approval.service.ApprovalSanitizer;
import com.shopops.common.json.JsonCanonicalizer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ApprovalSanitizerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ApprovalSanitizer sanitizer = new ApprovalSanitizer(mapper);

    @Test
    void masksSecretsPhonesEmailsAndRecipientsRecursively() throws Exception {
        JsonNode input = mapper.readTree("""
                {"phone":"13800138000","email":"alice@example.com",
                 "recipient":"张三","address":"科技园路1号","id_card":"440300199001011234",
                 "api_key":"k-123","password":"p","nested":{"token":"abc","amount_cents":1999},
                 "items":[{"mobile":"13900139000","ok":true}]}
                """);
        JsonNode output = sanitizer.sanitizeJson(input);
        assertEquals("138****8000", output.path("phone").asText());
        assertEquals("a***@example.com", output.path("email").asText());
        assertEquals("***", output.path("recipient").asText());
        assertEquals("***", output.path("address").asText());
        assertEquals("***", output.path("id_card").asText());
        assertEquals("***", output.path("api_key").asText());
        assertEquals("***", output.path("password").asText());
        assertEquals("***", output.path("nested").path("token").asText());
        assertEquals(1999, output.path("nested").path("amount_cents").asInt());
        assertEquals("139****9000", output.path("items").get(0).path("mobile").asText());
        assertFalse(output.toString().contains("13800138000"));
        assertFalse(output.toString().contains("alice@example.com"));
    }

    @Test
    void sanitizesTextAndErrors() {
        String text = "失败 for 13800138000 / bob@example.com\n\tat com.shopops.Foo.bar(Foo.java:1)";
        String cleaned = sanitizer.sanitizeText(text);
        assertFalse(cleaned.contains("13800138000"));
        assertFalse(cleaned.contains("bob@example.com"));
        assertFalse(cleaned.contains("com.shopops.Foo.bar"));
        assertEquals("138****8000", sanitizer.maskPhone("13800138000"));
        assertEquals("a***@example.com", sanitizer.maskEmail("alice@example.com"));
    }

    @Test
    void hashesRawParamsBeforeSanitization() throws Exception {
        JsonNode input = mapper.readTree("{\"phone\":\"13800138000\"}");
        String hash = JsonCanonicalizer.sha256Hex(input);
        assertEquals(64, hash.length());
        assertEquals(hash, JsonCanonicalizer.sha256Hex(JsonCanonicalizer.canonicalize(input)));
    }
}
