package com.shopops.internal.service;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Constant-time X-Service-Token verification for internal endpoints. */
@Component
public class InternalAuthSupport {
    private final String serviceToken;

    public InternalAuthSupport(@Value("${shopops.service-token:}") String serviceToken) {
        this.serviceToken = serviceToken;
    }

    public void verifyServiceToken(String providedToken) {
        if (serviceToken == null || serviceToken.isBlank()
                || providedToken == null || providedToken.isBlank()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        boolean matches = MessageDigest.isEqual(
                serviceToken.getBytes(StandardCharsets.UTF_8),
                providedToken.getBytes(StandardCharsets.UTF_8));
        if (!matches) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
    }
}
