package com.shopops.seed;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Safe execution summary: counts only, never passwords or password hashes.
 */
public record SeedSummary(
        String seedVersion,
        long randomSeed,
        int storeCount,
        int productsPerStore,
        int minSkusPerProduct,
        int maxSkusPerProduct,
        String environment,
        Map<String, EntityCount> counts,
        boolean validationPassed,
        long elapsedMillis) {

    public SeedSummary {
        counts = Collections.unmodifiableMap(new LinkedHashMap<>(counts));
    }

    public record EntityCount(long created, long existing) {
        public long total() {
            return created + existing;
        }
    }

    public String toDisplayString() {
        StringBuilder builder = new StringBuilder();
        builder.append("[seed] version=").append(seedVersion)
                .append(" random_seed=").append(randomSeed)
                .append(" env=").append(environment).append('\n');
        for (Map.Entry<String, EntityCount> entry : counts.entrySet()) {
            builder.append("[seed] ").append(entry.getKey())
                    .append(": created=").append(entry.getValue().created())
                    .append(" existing=").append(entry.getValue().existing()).append('\n');
        }
        builder.append("[seed] validation=").append(validationPassed ? "PASS" : "FAIL").append('\n');
        builder.append("[seed] elapsed_ms=").append(elapsedMillis);
        return builder.toString();
    }
}
