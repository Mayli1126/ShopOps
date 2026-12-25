package com.shopops.seed;

/**
 * Validated input for one seed execution. Password is used only in-process for BCrypt hashing
 * of newly created users and must never be included in summaries or logs.
 */
public record SeedRequest(
        String seedVersion,
        long randomSeed,
        int storeCount,
        int productsPerStore,
        int minSkusPerProduct,
        int maxSkusPerProduct,
        int bcryptCost,
        String seedPassword,
        String shopopsEnv) {

    public static SeedRequest fromProperties(SeedProperties properties, String shopopsEnv) {
        return new SeedRequest(
                properties.getVersion(),
                properties.getRandomSeed(),
                properties.getStoreCount(),
                properties.getProductsPerStore(),
                properties.getMinSkusPerProduct(),
                properties.getMaxSkusPerProduct(),
                properties.getBcryptCost(),
                properties.getPassword(),
                shopopsEnv);
    }
}
