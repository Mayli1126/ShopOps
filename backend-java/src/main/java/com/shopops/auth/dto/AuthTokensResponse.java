package com.shopops.auth.dto;

/** Response body only; refresh token travels solely via the HttpOnly cookie (D17). */
public record AuthTokensResponse(String accessToken, String tokenType, long expiresIn) {
}
