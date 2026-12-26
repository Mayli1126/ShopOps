package com.shopops.promotion.service;

import com.shopops.auth.rate.RedisMiniClient;
import com.shopops.common.config.AuthProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Redis helper for flash-sale/coupon rate limits and short-lived idempotency placeholders.
 * Redis failures always degrade to database-only processing (never business rejection).
 */
@Component
public class PromotionRedisGuard {
    private static final Logger log = LoggerFactory.getLogger(PromotionRedisGuard.class);
    private static final String INCR_SCRIPT =
            "local c = redis.call('INCR', KEYS[1]) "
                    + "if c == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end "
                    + "return c";

    private final RedisMiniClient redisClient;

    @Autowired
    public PromotionRedisGuard(AuthProperties authProperties) {
        this(new RedisMiniClient(authProperties.getRedisUrl()));
    }

    PromotionRedisGuard(RedisMiniClient redisClient) {
        this.redisClient = redisClient;
    }

    public Placeholder acquirePlaceholder(String key, int ttlSeconds) {
        try {
            Object result = redisClient.command(List.of("SET", key, "1", "NX", "EX",
                    String.valueOf(ttlSeconds)));
            if ("OK".equals(String.valueOf(result))) {
                return new Placeholder(true, true);
            }
            return new Placeholder(false, false);
        } catch (RuntimeException ex) {
            log.debug("Promotion Redis placeholder unavailable; falling back to DB");
            return new Placeholder(true, false);
        }
    }

    public void releasePlaceholder(String key, boolean acquired) {
        if (!acquired) {
            return;
        }
        try {
            redisClient.command(List.of("DEL", key));
        } catch (RuntimeException ex) {
            log.debug("Promotion Redis placeholder DEL failed; TTL will expire it");
        }
    }

    public boolean allowRate(String key, int maxRequests, int windowSeconds) {
        try {
            Object result = redisClient.command(List.of("EVAL", INCR_SCRIPT, "1", key,
                    String.valueOf(windowSeconds)));
            if (result instanceof Number number) {
                return number.longValue() <= maxRequests;
            }
            return true;
        } catch (RuntimeException ex) {
            log.debug("Promotion Redis rate limiter unavailable; allowing request");
            return true;
        }
    }

    public record Placeholder(boolean proceed, boolean acquired) {
    }
}
