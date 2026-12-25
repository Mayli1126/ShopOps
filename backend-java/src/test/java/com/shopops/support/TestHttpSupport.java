package com.shopops.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Small HTTP/cookie/JWT helpers for T06 integration tests. */
public final class TestHttpSupport {
    private static final AtomicLong IP_COUNTER = new AtomicLong(10);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private TestHttpSupport() {
    }

    public static String uniqueUsername(String prefix) {
        return prefix + "_" + Long.toHexString(System.nanoTime());
    }

    public static String uniqueIp() {
        long n = IP_COUNTER.incrementAndGet();
        return "10.20." + ((n / 250) % 250) + "." + (n % 250 + 1);
    }

    public static HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    public static HttpHeaders headers(String ip, String bearer, String origin, String storeId) {
        HttpHeaders headers = jsonHeaders();
        if (ip != null) {
            headers.set("X-Forwarded-For", ip);
        }
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        if (origin != null) {
            headers.set("Origin", origin);
        }
        if (storeId != null) {
            headers.set("X-Store-Id", storeId);
        }
        return headers;
    }

    public static HttpHeaders copy(HttpHeaders base) {
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(base);
        return headers;
    }

    public static ResponseEntity<JsonNode> post(RestTemplate template, String url, Object body,
                                                HttpHeaders headers) {
        return template.exchange(url, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    public static ResponseEntity<JsonNode> get(RestTemplate template, String url, HttpHeaders headers) {
        return template.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    public static ResponseEntity<JsonNode> patch(RestTemplate template, String url, Object body,
                                                 HttpHeaders headers) {
        return template.exchange(url, HttpMethod.PATCH, new HttpEntity<>(body, headers), JsonNode.class);
    }

    public static ResponseEntity<JsonNode> delete(RestTemplate template, String url, HttpHeaders headers) {
        return template.exchange(url, HttpMethod.DELETE, new HttpEntity<>(headers), JsonNode.class);
    }

    public static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    public static String setCookie(ResponseEntity<?> response) {
        return response.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
    }

    public static CookieInfo parseCookie(String setCookieHeader) {
        if (setCookieHeader == null || setCookieHeader.isBlank()) {
            return null;
        }
        String[] parts = setCookieHeader.split(";");
        String first = parts[0].trim();
        int eq = first.indexOf('=');
        if (eq <= 0) {
            return null;
        }
        String name = first.substring(0, eq).trim();
        String value = first.substring(eq + 1).trim();
        Map<String, String> attributes = new LinkedHashMap<>();
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i].trim();
            if (part.isEmpty()) {
                continue;
            }
            int idx = part.indexOf('=');
            if (idx >= 0) {
                attributes.put(part.substring(0, idx).trim().toLowerCase(),
                        part.substring(idx + 1).trim());
            } else {
                attributes.put(part.toLowerCase(), "");
            }
        }
        return new CookieInfo(name, value, attributes);
    }

    public static String cookieHeader(CookieInfo cookie) {
        return cookie.name() + "=" + cookie.value();
    }

    public static String rawCookieValue(ResponseEntity<?> response) {
        CookieInfo cookie = parseCookie(setCookie(response));
        return cookie == null ? null : cookie.value();
    }

    public static JsonNode body(ResponseEntity<JsonNode> response) {
        return response.getBody();
    }

    public static String code(ResponseEntity<JsonNode> response) {
        return response.getBody() == null ? null : response.getBody().path("code").asText();
    }

    public static JsonNode decodeJwtPart(String jwt, int part) {
        try {
            String[] segments = jwt.split("\\.");
            byte[] bytes = Base64.getUrlDecoder().decode(segments[part]);
            return MAPPER.readTree(new String(bytes, StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new AssertionError("Invalid JWT segment", ex);
        }
    }

    public record CookieInfo(String name, String value, Map<String, String> attributes) {
        public String attribute(String name) {
            return attributes.get(name.toLowerCase());
        }

        public boolean hasFlag(String name) {
            return attributes.containsKey(name.toLowerCase());
        }
    }
}
