package com.shopops.seed;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * T05 base-seed configuration bound from SHOPOPS_SEED_* environment variables or defaults.
 * The password value is never logged or exposed in summaries.
 */
@Component
@ConfigurationProperties(prefix = "shopops.seed")
public class SeedProperties {
    private String version = "t05-base-v1";
    private long randomSeed = 20261225L;
    private int storeCount = 3;
    private int productsPerStore = 100;
    private int minSkusPerProduct = 1;
    private int maxSkusPerProduct = 5;
    private int bcryptCost = 12;
    private String password = "";

    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }

    public long getRandomSeed() { return randomSeed; }
    public void setRandomSeed(long randomSeed) { this.randomSeed = randomSeed; }

    public int getStoreCount() { return storeCount; }
    public void setStoreCount(int storeCount) { this.storeCount = storeCount; }

    public int getProductsPerStore() { return productsPerStore; }
    public void setProductsPerStore(int productsPerStore) { this.productsPerStore = productsPerStore; }

    public int getMinSkusPerProduct() { return minSkusPerProduct; }
    public void setMinSkusPerProduct(int minSkusPerProduct) { this.minSkusPerProduct = minSkusPerProduct; }

    public int getMaxSkusPerProduct() { return maxSkusPerProduct; }
    public void setMaxSkusPerProduct(int maxSkusPerProduct) { this.maxSkusPerProduct = maxSkusPerProduct; }

    public int getBcryptCost() { return bcryptCost; }
    public void setBcryptCost(int bcryptCost) { this.bcryptCost = bcryptCost; }

    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }

    @Override
    public String toString() {
        return "SeedProperties{version='" + version + "', randomSeed=" + randomSeed
                + ", storeCount=" + storeCount + ", productsPerStore=" + productsPerStore
                + ", minSkusPerProduct=" + minSkusPerProduct + ", maxSkusPerProduct=" + maxSkusPerProduct
                + ", bcryptCost=" + bcryptCost + ", password='***'}";
    }
}
