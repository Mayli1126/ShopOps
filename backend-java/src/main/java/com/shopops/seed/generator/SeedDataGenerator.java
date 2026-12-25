package com.shopops.seed.generator;

import com.shopops.seed.SeedPlan;
import com.shopops.seed.SeedRequest;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure deterministic generator for T05 base seed data. No database access.
 */
@Component
public class SeedDataGenerator {
    private static final List<String> DEFAULT_STORE_NAMES = List.of(
            "演示店铺 01 · 星河优选",
            "演示店铺 02 · 青禾生活",
            "演示店铺 03 · 云帆数码");
    private static final String TIMEZONE = "Asia/Shanghai";
    private static final String ACTIVE = "ACTIVE";
    private static final String STORE_TYPE_DEMO = "DEMO";
    private static final int MIN_ON_HAND = 20;
    private static final int MAX_ON_HAND = 200;
    private static final String SEED_SOURCE = "SEED";
    private static final String SEED_INIT = "SEED_INIT";

    public SeedPlan generate(SeedRequest request, SeedCatalog catalog) {
        List<SeedPlan.SeedUser> users = new ArrayList<>();
        List<SeedPlan.SeedStore> stores = new ArrayList<>();
        List<SeedPlan.SeedStoreMember> members = new ArrayList<>();

        users.add(new SeedPlan.SeedUser("platform_admin", "平台管理员（演示）", "PLATFORM_ADMIN", ACTIVE));
        for (int s = 0; s < request.storeCount(); s++) {
            int no = s + 1;
            String storeKey = storeKey(no);
            String admin = "demo_s" + no + "_admin";
            String ops = "demo_s" + no + "_ops";
            String cs = "demo_s" + no + "_cs";
            String approver = "demo_s" + no + "_approver";
            String consumer = "demo_s" + no + "_consumer";

            users.add(new SeedPlan.SeedUser(admin, "演示店铺" + pad2(no) + "管理员", "NONE", ACTIVE));
            users.add(new SeedPlan.SeedUser(ops, "演示店铺" + pad2(no) + "运营", "NONE", ACTIVE));
            users.add(new SeedPlan.SeedUser(cs, "演示店铺" + pad2(no) + "客服", "NONE", ACTIVE));
            users.add(new SeedPlan.SeedUser(approver, "演示店铺" + pad2(no) + "审批人", "NONE", ACTIVE));
            users.add(new SeedPlan.SeedUser(consumer, "演示店铺" + pad2(no) + "消费者", "NONE", ACTIVE));

            stores.add(new SeedPlan.SeedStore(
                    storeKey,
                    no <= DEFAULT_STORE_NAMES.size() ? DEFAULT_STORE_NAMES.get(no - 1) : "演示店铺 " + pad2(no) + " · 演示商城",
                    TIMEZONE,
                    ACTIVE,
                    STORE_TYPE_DEMO,
                    request.seedVersion(),
                    admin));

            members.add(new SeedPlan.SeedStoreMember(storeKey, admin, "STORE_ADMIN", ACTIVE));
            members.add(new SeedPlan.SeedStoreMember(storeKey, ops, "OPS", ACTIVE));
            members.add(new SeedPlan.SeedStoreMember(storeKey, cs, "CS", ACTIVE));
            members.add(new SeedPlan.SeedStoreMember(storeKey, approver, "APPROVER", ACTIVE));
        }

        List<SeedPlan.SeedCategory> categories = new ArrayList<>();
        for (SeedCatalog.CategoryDef def : catalog.categories()) {
            categories.add(new SeedPlan.SeedCategory(def.key(), def.name(), def.parentKey(), ACTIVE, def.sortNo()));
        }

        List<SeedCatalog.CategoryDef> leaves = catalog.leaves();
        Map<String, List<Map<String, String>>> combosByTemplate = new LinkedHashMap<>();
        List<SeedPlan.SeedProduct> products = new ArrayList<>();
        List<SeedPlan.SeedInventory> inventories = new ArrayList<>();
        List<SeedPlan.SeedInventoryLog> inventoryLogs = new ArrayList<>();
        List<SeedPlan.SeedInventoryPolicy> inventoryPolicies = new ArrayList<>();
        SeedCatalog.InventoryDefaults policyDefaults = catalog.inventoryDefaults();
        String traceId = "seed:" + request.seedVersion();

        for (int s = 0; s < request.storeCount(); s++) {
            int no = s + 1;
            String storeKey = storeKey(no);
            String opsUsername = "demo_s" + no + "_ops";
            List<Integer> skuCounts = buildSkuCounts(
                    request.productsPerStore(),
                    request.minSkusPerProduct(),
                    request.maxSkusPerProduct(),
                    DeterministicRandom.derive(request.randomSeed(), "sku-counts:" + storeKey));
            Map<String, Integer> occurrences = new LinkedHashMap<>();

            for (int p = 0; p < request.productsPerStore(); p++) {
                SeedCatalog.CategoryDef leaf = leaves.get((p + s * 3) % leaves.size());
                int occurrence = occurrences.merge(leaf.key(), 1, Integer::sum) - 1;
                List<SeedCatalog.TemplateDef> templates = catalog.templatesByCategory().get(leaf.key());
                SeedCatalog.TemplateDef template = templates.get(occurrence % templates.size());
                List<Map<String, String>> combos = combosByTemplate.computeIfAbsent(
                        template.templateKey(), ignored -> buildSpecCombinations(template));

                long variantIndex = occurrence + s * 13L;
                String variantWord = template.specOptions().values().iterator().next()
                        .get((int) Math.floorMod(variantIndex, template.specOptions().values().iterator().next().size()));
                String title = template.titleBase() + " " + variantWord;
                if (title.codePointCount(0, title.length()) > catalog.titleMaxChars()) {
                    title = template.titleBase();
                }

                String spuCode = "DEMO-S" + no + "-P" + String.format("%03d", p + 1);
                DeterministicRandom priceRng = new DeterministicRandom(
                        DeterministicRandom.derive(request.randomSeed(), "product:" + storeKey + ":" + spuCode));
                long basePrice = choosePrice(template, priceRng);
                double costRatio = 0.50d + priceRng.nextDouble() * 0.25d;

                int skuCount = skuCounts.get(p);
                List<SeedPlan.SeedSku> skus = new ArrayList<>();
                for (int k = 0; k < skuCount; k++) {
                    Map<String, String> spec = new LinkedHashMap<>(
                            combos.get((int) Math.floorMod(variantIndex + k, combos.size())));
                    String skuCode = spuCode + "-S" + (k + 1);
                    long skuPrice = Math.max(1L, basePrice * (100L + 5L * k) / 100L);
                    long skuCost = Math.max(1L, Math.round(skuPrice * costRatio));
                    if (skuCost > skuPrice) {
                        skuCost = skuPrice;
                    }
                    skus.add(new SeedPlan.SeedSku(storeKey, spuCode, skuCode, spec, skuPrice, skuCost, ACTIVE));

                    long onHand = MIN_ON_HAND + new DeterministicRandom(
                            DeterministicRandom.derive(request.randomSeed(), "inventory:" + skuCode))
                            .nextInt(MAX_ON_HAND - MIN_ON_HAND + 1);
                    inventories.add(new SeedPlan.SeedInventory(storeKey, skuCode, onHand, 0L, 0L));
                    inventoryLogs.add(new SeedPlan.SeedInventoryLog(
                            storeKey, skuCode, SEED_INIT,
                            onHand, 0L, 0L,
                            0L, 0L, 0L,
                            onHand, 0L, 0L,
                            SEED_INIT, SEED_SOURCE, traceId, opsUsername));
                    inventoryPolicies.add(new SeedPlan.SeedInventoryPolicy(
                            storeKey,
                            skuCode,
                            policyDefaults.safetyStock(),
                            policyDefaults.leadTimeDays(),
                            policyDefaults.safetyCoverDays(),
                            policyDefaults.nearStockoutDays(),
                            policyDefaults.slowMovingDays(),
                            policyDefaults.slowMovingMinAvailable()));
                }

                products.add(new SeedPlan.SeedProduct(
                        storeKey,
                        spuCode,
                        leaf.key(),
                        title,
                        template.brand(),
                        template.description() + "（合成演示数据，非真实商品）",
                        template.sellingPoints(),
                        List.of("/seed/placeholders/" + leaf.key().toLowerCase() + ".svg"),
                        "ONLINE",
                        1,
                        "PASS",
                        "NONE",
                        opsUsername,
                        template.templateKey(),
                        template.source(),
                        request.seedVersion(),
                        List.copyOf(skus)));
            }
        }

        List<SeedPlan.SeedStoreConfig> storeConfigs = new ArrayList<>();
        for (int s = 0; s < request.storeCount(); s++) {
            int no = s + 1;
            String storeKey = storeKey(no);
            String admin = "demo_s" + no + "_admin";
            for (Map.Entry<String, String> entry : catalog.configJsonByType().entrySet()) {
                storeConfigs.add(new SeedPlan.SeedStoreConfig(
                        storeKey, entry.getKey(), entry.getValue(), admin));
            }
        }

        return new SeedPlan(
                request.seedVersion(),
                request.randomSeed(),
                request.storeCount(),
                request.productsPerStore(),
                request.minSkusPerProduct(),
                request.maxSkusPerProduct(),
                List.copyOf(users),
                List.copyOf(stores),
                List.copyOf(members),
                List.copyOf(categories),
                List.copyOf(products),
                List.copyOf(inventories),
                List.copyOf(inventoryLogs),
                List.copyOf(inventoryPolicies),
                List.copyOf(storeConfigs));
    }

    private static String storeKey(int no) {
        return "demo_s" + no;
    }

    private static String pad2(int no) {
        return String.format("%02d", no);
    }

    private static List<Integer> buildSkuCounts(int productCount, int minSkus, int maxSkus, long seed) {
        int range = maxSkus - minSkus + 1;
        int base = productCount / range;
        int remainder = productCount % range;
        List<Integer> counts = new ArrayList<>(productCount);
        for (int c = minSkus; c <= maxSkus; c++) {
            int n = base + ((c - minSkus) < remainder ? 1 : 0);
            for (int i = 0; i < n; i++) {
                counts.add(c);
            }
        }
        if (counts.size() != productCount) {
            throw new IllegalStateException("SKU count distribution mismatch: " + counts.size());
        }
        DeterministicRandom rng = new DeterministicRandom(seed);
        for (int i = counts.size() - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            Integer tmp = counts.get(i);
            counts.set(i, counts.get(j));
            counts.set(j, tmp);
        }
        return counts;
    }

    private static List<Map<String, String>> buildSpecCombinations(SeedCatalog.TemplateDef template) {
        List<Map<String, String>> combos = new ArrayList<>();
        combos.add(new LinkedHashMap<>());
        for (Map.Entry<String, List<String>> option : template.specOptions().entrySet()) {
            List<Map<String, String>> next = new ArrayList<>();
            for (Map<String, String> current : combos) {
                for (String value : option.getValue()) {
                    Map<String, String> copy = new LinkedHashMap<>(current);
                    copy.put(option.getKey(), value);
                    next.add(copy);
                }
            }
            combos = next;
        }
        return combos;
    }

    private static long choosePrice(SeedCatalog.TemplateDef template, DeterministicRandom rng) {
        long min = template.priceMinCents();
        long max = template.priceMaxCents();
        long raw = min + rng.nextLong(max - min + 1);
        long rounded = (raw / 100L) * 100L + 90L;
        return rounded >= min && rounded <= max ? rounded : raw;
    }
}
