package com.shopops.common.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.config.AuthProperties;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Minimal RS256 JWT issuer/verifier. Access tokens carry only sub/jti/platform_role/iss/aud/exp
 * per IMP §2.3.1/§14.1; store roles are never embedded and are checked live from the database.
 */
@Service
public class JwtService {
    public static final String DELEGATION_SCOPE = "agent:tools";
    private static final Base64.Encoder B64URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64URL_DEC = Base64.getUrlDecoder();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private final JwtKeyProvider keyProvider;
    private final AuthProperties properties;
    private final ObjectMapper objectMapper;

    public JwtService(JwtKeyProvider keyProvider, AuthProperties properties, ObjectMapper objectMapper) {
        this.keyProvider = keyProvider;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public long accessTokenTtlSeconds() {
        return properties.getAccessTokenTtlSeconds();
    }

    public String issueAccessToken(String userId, String platformRole) {
        try {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("alg", "RS256");
            header.put("typ", "JWT");
            header.put("kid", keyProvider.kid());

            long now = Instant.now().getEpochSecond();
            long exp = now + properties.getAccessTokenTtlSeconds();
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", properties.getIssuer());
            claims.put("aud", properties.getAudience());
            claims.put("sub", userId);
            claims.put("jti", UuidV7.nextString());
            claims.put("platform_role", platformRole == null ? "NONE" : platformRole);
            claims.put("token_type", "access");
            claims.put("exp", exp);

            String signingInput = B64URL_ENC.encodeToString(objectMapper.writeValueAsBytes(header))
                    + "." + B64URL_ENC.encodeToString(objectMapper.writeValueAsBytes(claims));
            byte[] signature = sign(signingInput);
            return signingInput + "." + B64URL_ENC.encodeToString(signature);
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to issue access token");
        }
    }

    public String issueDelegationToken(String userId, String storeId, String runId,
                                       long ttlSeconds) {
        try {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("alg", "RS256");
            header.put("typ", "JWT");
            header.put("kid", keyProvider.kid());
            long now = Instant.now().getEpochSecond();
            long exp = now + ttlSeconds;
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", properties.getIssuer());
            claims.put("aud", properties.getAudience());
            claims.put("sub", userId);
            claims.put("store_id", storeId);
            claims.put("run_id", runId);
            claims.put("scope", DELEGATION_SCOPE);
            claims.put("token_type", "delegation");
            claims.put("jti", UuidV7.nextString());
            claims.put("iat", now);
            claims.put("exp", exp);
            String signingInput = B64URL_ENC.encodeToString(objectMapper.writeValueAsBytes(header))
                    + "." + B64URL_ENC.encodeToString(objectMapper.writeValueAsBytes(claims));
            byte[] signature = sign(signingInput);
            return signingInput + "." + B64URL_ENC.encodeToString(signature);
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to issue delegation token");
        }
    }

    public VerifiedDelegation verifyDelegationToken(String token) {
        Map<String, Object> claims = verifiedClaims(token);
        Object expValue = claims.get("exp");
        if (!(expValue instanceof Number expNumber)) {
            throw unauthorized();
        }
        long exp = expNumber.longValue();
        long now = Instant.now().getEpochSecond();
        if (exp <= now) {
            throw new ApiException(ErrorCode.DELEGATION_EXPIRED,
                    ErrorCode.DELEGATION_EXPIRED.description());
        }
        if (!"delegation".equals(claims.get("token_type"))
                || !DELEGATION_SCOPE.equals(claims.get("scope"))) {
            throw unauthorized();
        }
        String subject = stringClaim(claims, "sub");
        String jti = stringClaim(claims, "jti");
        String storeId = uuidClaim(claims, "store_id");
        String runId = uuidClaim(claims, "run_id");
        long iat = claims.get("iat") instanceof Number number ? number.longValue() : 0L;
        if (iat <= 0 || iat > now + 300) {
            throw unauthorized();
        }
        return new VerifiedDelegation(subject, storeId, runId, DELEGATION_SCOPE, jti,
                Instant.ofEpochSecond(iat), Instant.ofEpochSecond(exp));
    }

    public VerifiedJwt verifyAccessToken(String token) {
        if (token == null || token.isBlank()) {
            throw unauthorized();
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw unauthorized();
        }
        try {
            Map<String, Object> header = objectMapper.readValue(B64URL_DEC.decode(parts[0]), MAP_TYPE);
            if (!"RS256".equals(header.get("alg"))) {
                throw unauthorized();
            }
            Object kid = header.get("kid");
            if (!(kid instanceof String kidString) || !keyProvider.kid().equals(kidString)) {
                throw unauthorized();
            }
            byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
            byte[] signature = B64URL_DEC.decode(parts[2]);
            if (!verify(signingInput, signature)) {
                throw unauthorized();
            }
            Map<String, Object> claims = objectMapper.readValue(B64URL_DEC.decode(parts[1]), MAP_TYPE);
            String issuer = stringClaim(claims, "iss");
            if (!properties.getIssuer().equals(issuer)) {
                throw unauthorized();
            }
            if (!audienceMatches(claims.get("aud"))) {
                throw unauthorized();
            }
            String subject = stringClaim(claims, "sub");
            String jti = stringClaim(claims, "jti");
            if (subject.isBlank() || jti.isBlank()) {
                throw unauthorized();
            }
            if ("delegation".equals(claims.get("token_type")) || claims.containsKey("scope")
                    || claims.containsKey("run_id") || claims.containsKey("store_id")) {
                throw unauthorized();
            }
            Object expValue = claims.get("exp");
            if (!(expValue instanceof Number number)) {
                throw unauthorized();
            }
            long exp = number.longValue();
            if (exp <= Instant.now().getEpochSecond()) {
                throw unauthorized();
            }
            String platformRole = claims.get("platform_role") instanceof String value ? value : "NONE";
            return new VerifiedJwt(subject, jti, platformRole, Instant.ofEpochSecond(exp));
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw unauthorized();
        }
    }

    private byte[] sign(String signingInput) throws GeneralSecurityException {
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(keyProvider.privateKey());
        signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signature.sign();
    }

    private boolean verify(byte[] signingInput, byte[] signatureBytes) throws GeneralSecurityException {
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initVerify(keyProvider.publicKey());
        signature.update(signingInput);
        return signature.verify(signatureBytes);
    }

    private boolean audienceMatches(Object aud) {
        if (aud instanceof String value) {
            return properties.getAudience().equals(value);
        }
        if (aud instanceof List<?> values) {
            return values.stream().anyMatch(value -> properties.getAudience().equals(value));
        }
        return false;
    }

    private static String stringClaim(Map<String, Object> claims, String name) {
        Object value = claims.get(name);
        if (!(value instanceof String string) || string.isBlank()) {
            throw unauthorized();
        }
        return string;
    }

    private Map<String, Object> verifiedClaims(String token) {
        if (token == null || token.isBlank()) {
            throw unauthorized();
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw unauthorized();
        }
        try {
            Map<String, Object> header = objectMapper.readValue(B64URL_DEC.decode(parts[0]), MAP_TYPE);
            if (!"RS256".equals(header.get("alg"))) {
                throw unauthorized();
            }
            Object kid = header.get("kid");
            if (!(kid instanceof String kidString) || !keyProvider.kid().equals(kidString)) {
                throw unauthorized();
            }
            byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
            byte[] signature = B64URL_DEC.decode(parts[2]);
            if (!verify(signingInput, signature)) {
                throw unauthorized();
            }
            Map<String, Object> claims = objectMapper.readValue(B64URL_DEC.decode(parts[1]), MAP_TYPE);
            if (!properties.getIssuer().equals(stringClaim(claims, "iss"))) {
                throw unauthorized();
            }
            if (!audienceMatches(claims.get("aud"))) {
                throw unauthorized();
            }
            return claims;
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw unauthorized();
        }
    }

    private static String uuidClaim(Map<String, Object> claims, String name) {
        String value = stringClaim(claims, name);
        try {
            UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            throw unauthorized();
        }
        return value;
    }

    private static ApiException unauthorized() {
        return new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
    }

    public record VerifiedJwt(String userId, String jti, String platformRole, Instant expiresAt) {
    }

    public record VerifiedDelegation(String userId, String storeId, String runId, String scope,
                                     String jti, Instant issuedAt, Instant expiresAt) {
    }
}
