package com.shopops.auth.rate;

import com.shopops.common.config.AuthProperties;
import com.shopops.common.error.RateLimitExceededException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Redis fixed-window auth rate limiter with a bounded in-memory fallback. Redis failures never
 * fail open: counts move to a conservative per-process fallback (and capacity exhaustion denies).
 * Keys contain only SHA-256 digests, never raw usernames or IPs.
 */
@Service
public class AuthRateLimitService {
    private static final Logger log = LoggerFactory.getLogger(AuthRateLimitService.class);
    private static final int MAX_FALLBACK_KEYS = 100_000;
    private static final String INCR_SCRIPT =
            "local c = redis.call('INCR', KEYS[1]) "
                    + "if c == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end "
                    + "return c";

    private final RedisMiniClient redisClient;
    private final AuthProperties properties;
    private final ConcurrentHashMap<String, FallbackCounter> fallback = new ConcurrentHashMap<>();
    private volatile boolean redisFailedLogged;

    @Autowired
    public AuthRateLimitService(AuthProperties properties) {
        this(new RedisMiniClient(properties.getRedisUrl()), properties);
    }

    AuthRateLimitService(RedisMiniClient redisClient, AuthProperties properties) {
        this.redisClient = redisClient;
        this.properties = properties;
    }

    public void checkLoginAllowed(String username, String ip) {
        AuthProperties.RateLimit rl = properties.getRateLimit();
        String userKey = key("login:user", normalizeUsername(username));
        String ipKey = key("login:ip", ip);
        if (count(userKey) >= rl.getLoginUsernameMaxFailures()) {
            throw new RateLimitExceededException(ttlSeconds(userKey, rl.getLoginUsernameWindowSeconds()));
        }
        if (count(ipKey) >= rl.getLoginIpMaxFailures()) {
            throw new RateLimitExceededException(ttlSeconds(ipKey, rl.getLoginIpWindowSeconds()));
        }
    }

    public void recordLoginFailure(String username, String ip) {
        AuthProperties.RateLimit rl = properties.getRateLimit();
        increment(key("login:user", normalizeUsername(username)), rl.getLoginUsernameWindowSeconds());
        increment(key("login:ip", ip), rl.getLoginIpWindowSeconds());
    }

    public void resetLoginUsername(String username) {
        String key = key("login:user", normalizeUsername(username));
        try {
            redisClient.command(List.of("DEL", key));
            markRedisOk();
        } catch (RuntimeException ex) {
            logRedisFallback(ex);
            fallback.remove(key);
        }
    }

    public void checkAndIncrementRegister(String ip) {
        AuthProperties.RateLimit rl = properties.getRateLimit();
        enforceIncrement(key("register:ip", ip), rl.getRegisterIpMaxRequests(),
                rl.getRegisterIpWindowSeconds());
    }

    public void checkAndIncrementRefresh(String ip) {
        AuthProperties.RateLimit rl = properties.getRateLimit();
        enforceIncrement(key("refresh:ip", ip), rl.getRefreshIpMaxRequests(),
                rl.getRefreshIpWindowSeconds());
    }

    private void enforceIncrement(String key, int max, int windowSeconds) {
        long count;
        try {
            count = incrementRedis(key, windowSeconds);
            markRedisOk();
        } catch (RuntimeException ex) {
            logRedisFallback(ex);
            count = incrementFallback(key, windowSeconds);
        }
        if (count > max) {
            throw new RateLimitExceededException(ttlSeconds(key, windowSeconds));
        }
    }

    private long count(String key) {
        try {
            Object value = redisClient.command(List.of("GET", key));
            markRedisOk();
            if (value == null) {
                return 0L;
            }
            return Long.parseLong(String.valueOf(value));
        } catch (RuntimeException ex) {
            logRedisFallback(ex);
            return fallbackCount(key);
        }
    }

    private long increment(String key, int windowSeconds) {
        try {
            long count = incrementRedis(key, windowSeconds);
            markRedisOk();
            return count;
        } catch (RuntimeException ex) {
            logRedisFallback(ex);
            return incrementFallback(key, windowSeconds);
        }
    }

    private long incrementRedis(String key, int windowSeconds) {
        Object result = redisClient.command(List.of("EVAL", INCR_SCRIPT, "1", key,
                String.valueOf(windowSeconds)));
        if (!(result instanceof Number number)) {
            throw new IllegalStateException("Redis rate-limit script returned invalid result");
        }
        return number.longValue();
    }

    private long ttlSeconds(String key, int windowSeconds) {
        try {
            Object value = redisClient.command(List.of("TTL", key));
            markRedisOk();
            if (value instanceof Number number && number.longValue() > 0) {
                return number.longValue();
            }
        } catch (RuntimeException ex) {
            logRedisFallback(ex);
        }
        FallbackCounter counter = fallback.get(key);
        if (counter != null) {
            long remaining = counter.expiresAtEpochMs - System.currentTimeMillis();
            return Math.max(1L, (remaining + 999) / 1000);
        }
        return Math.max(1L, windowSeconds);
    }

    private long fallbackCount(String key) {
        FallbackCounter counter = fallback.get(key);
        if (counter == null) {
            return 0L;
        }
        if (counter.expiresAtEpochMs <= System.currentTimeMillis()) {
            fallback.remove(key, counter);
            return 0L;
        }
        return counter.count;
    }

    private long incrementFallback(String key, int windowSeconds) {
        cleanupFallbackIfNeeded();
        long now = System.currentTimeMillis();
        FallbackCounter updated = fallback.compute(key, (k, existing) -> {
            if (existing == null || existing.expiresAtEpochMs <= now) {
                return new FallbackCounter(1L, now + windowSeconds * 1000L);
            }
            return new FallbackCounter(existing.count + 1L, existing.expiresAtEpochMs);
        });
        if (updated == null) {
            throw new RateLimitExceededException(windowSeconds);
        }
        return updated.count;
    }

    private void cleanupFallbackIfNeeded() {
        if (fallback.size() < MAX_FALLBACK_KEYS) {
            return;
        }
        long now = System.currentTimeMillis();
        fallback.entrySet().removeIf(entry -> entry.getValue().expiresAtEpochMs <= now);
        if (fallback.size() >= MAX_FALLBACK_KEYS) {
            // Fail closed rather than allow unlimited auth attempts.
            throw new RateLimitExceededException(60L);
        }
    }

    private void markRedisOk() {
        redisFailedLogged = false;
    }

    private void logRedisFallback(RuntimeException ex) {
        if (!redisFailedLogged) {
            redisFailedLogged = true;
            log.warn("Auth rate limiter Redis unavailable; using bounded in-memory fallback");
        }
    }

    private static String normalizeUsername(String username) {
        return username == null ? "" : username.trim().toLowerCase();
    }

    private static String key(String scope, String rawIdentifier) {
        return "shopops:auth:rl:" + scope + ":" + sha256(rawIdentifier == null ? "" : rawIdentifier);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private record FallbackCounter(long count, long expiresAtEpochMs) {
    }
}
