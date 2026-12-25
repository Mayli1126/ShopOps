package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.security.JwtKeyProvider;
import com.shopops.support.AuthTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JwtSecurityIntegrationTest extends AuthTestBase {
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    @Autowired
    private JwtKeyProvider jwtKeyProvider;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void rejectsExpiredWrongClaimsWrongKidNoneAlgAndMissingJti() throws Exception {
        RegisteredUser user = register("jwttest", PASSWORD);

        assertEquals(200, callWith(customToken(user.id(), Instant.now().getEpochSecond() + 300,
                "shopops", "shopops-api", jwtKeyProvider.kid(), true)).getStatusCode().value());
        assertEquals(401, callWith(customToken(user.id(), Instant.now().getEpochSecond() - 10,
                "shopops", "shopops-api", jwtKeyProvider.kid(), true)).getStatusCode().value());
        assertEquals(401, callWith(customToken(user.id(), Instant.now().getEpochSecond() + 300,
                "other", "shopops-api", jwtKeyProvider.kid(), true)).getStatusCode().value());
        assertEquals(401, callWith(customToken(user.id(), Instant.now().getEpochSecond() + 300,
                "shopops", "other-audience", jwtKeyProvider.kid(), true)).getStatusCode().value());
        assertEquals(401, callWith(customToken(user.id(), Instant.now().getEpochSecond() + 300,
                "shopops", "shopops-api", "wrong-kid", true)).getStatusCode().value());
        assertEquals(401, callWith(customToken(user.id(), Instant.now().getEpochSecond() + 300,
                "shopops", "shopops-api", jwtKeyProvider.kid(), false)).getStatusCode().value());

        String noneAlgHeader = B64.encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}"
                .getBytes(StandardCharsets.UTF_8));
        Map<String, Object> claims = claims(user.id(), Instant.now().getEpochSecond() + 300,
                "shopops", "shopops-api");
        String noneToken = noneAlgHeader + "." + B64.encodeToString(objectMapper.writeValueAsBytes(claims)) + ".";
        assertEquals(401, callWith(noneToken).getStatusCode().value());
    }

    private ResponseEntity<JsonNode> callWith(String token) {
        return TestHttpSupport.get(restTemplate, url("/api/auth/me"),
                headers(TestHttpSupport.uniqueIp(), token));
    }

    private String customToken(String userId, long exp, String issuer, String audience,
                               String kid, boolean includeJti) throws Exception {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", "RS256");
        header.put("typ", "JWT");
        header.put("kid", kid);
        Map<String, Object> claims = claims(userId, exp, issuer, audience);
        if (!includeJti) {
            claims.remove("jti");
        }
        String signingInput = B64.encodeToString(objectMapper.writeValueAsBytes(header))
                + "." + B64.encodeToString(objectMapper.writeValueAsBytes(claims));
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(jwtKeyProvider.privateKey());
        signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput + "." + B64.encodeToString(signature.sign());
    }

    private static Map<String, Object> claims(String userId, long exp, String issuer, String audience) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", issuer);
        claims.put("aud", audience);
        claims.put("sub", userId);
        claims.put("jti", java.util.UUID.randomUUID().toString());
        claims.put("platform_role", "NONE");
        claims.put("exp", exp);
        return claims;
    }
}
