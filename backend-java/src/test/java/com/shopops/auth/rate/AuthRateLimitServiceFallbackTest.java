package com.shopops.auth.rate;

import com.shopops.common.config.AuthProperties;
import com.shopops.common.error.RateLimitExceededException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AuthRateLimitServiceFallbackTest {

    @Test
    void redisFailureUsesBoundedFallbackAndNeverFailsOpen() {
        AuthProperties properties = new AuthProperties();
        properties.setRedisUrl("redis://127.0.0.1:1/0");
        properties.getRateLimit().setLoginUsernameMaxFailures(2);
        properties.getRateLimit().setLoginIpMaxFailures(3);
        properties.getRateLimit().setRegisterIpMaxRequests(2);
        properties.getRateLimit().setRefreshIpMaxRequests(2);
        AuthRateLimitService service = new AuthRateLimitService(properties);

        String ip = "10.250.0.1";
        assertDoesNotThrow(() -> service.checkLoginAllowed("user", ip));
        service.recordLoginFailure("user", ip);
        assertDoesNotThrow(() -> service.checkLoginAllowed("user", ip));
        service.recordLoginFailure("user", ip);
        assertThrows(RateLimitExceededException.class, () -> service.checkLoginAllowed("user", ip));
        service.resetLoginUsername("user");
        assertDoesNotThrow(() -> service.checkLoginAllowed("user", ip));
        service.recordLoginFailure("other", ip);
        service.recordLoginFailure("another", ip);
        assertThrows(RateLimitExceededException.class, () -> service.checkLoginAllowed("fresh", ip));

        assertDoesNotThrow(() -> service.checkAndIncrementRegister("10.250.0.2"));
        assertDoesNotThrow(() -> service.checkAndIncrementRegister("10.250.0.2"));
        assertThrows(RateLimitExceededException.class, () -> service.checkAndIncrementRegister("10.250.0.2"));

        assertDoesNotThrow(() -> service.checkAndIncrementRefresh("10.250.0.3"));
        assertDoesNotThrow(() -> service.checkAndIncrementRefresh("10.250.0.3"));
        assertThrows(RateLimitExceededException.class, () -> service.checkAndIncrementRefresh("10.250.0.3"));
    }
}
