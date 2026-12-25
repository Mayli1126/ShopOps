package com.shopops.seed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.seed.catalog.SeedCatalog;
import com.shopops.seed.generator.SeedDataGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeedDataGeneratorTest {
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    private final ObjectMapper objectMapper = new ObjectMapper();

    private SeedRequest defaultRequest() {
        return new SeedRequest("t05-base-v1", 20261225L, 3, 100, 1, 5, 12,
                "test-only-password-123", "test");
    }

    @Test
    void sameParametersProduceIdenticalBusinessDistribution() throws Exception {
        SeedCatalog catalog = new SeedCatalog(objectMapper);
        SeedDataGenerator generator = new SeedDataGenerator();
        SeedPlan first = generator.generate(defaultRequest(), catalog);
        SeedPlan second = generator.generate(defaultRequest(), catalog);
        assertEquals(objectMapper.writeValueAsString(first), objectMapper.writeValueAsString(second));

        SeedRequest differentSeed = new SeedRequest("t05-base-v1", 20261226L, 3, 100, 1, 5, 12,
                "test-only-password-123", "test");
        SeedPlan third = generator.generate(differentSeed, catalog);
        assertNotEquals(objectMapper.writeValueAsString(first), objectMapper.writeValueAsString(third));
    }

    @Test
    void defaultScopeMatchesDocumentedCountsAndInvariants() throws Exception {
        SeedCatalog catalog = new SeedCatalog(objectMapper);
        SeedPlan plan = new SeedDataGenerator().generate(defaultRequest(), catalog);

        assertEquals(3, plan.stores().size());
        assertEquals(16, plan.users().size());
        assertEquals(12, plan.storeMembers().size());
        assertEquals(30, plan.categories().size());
        assertEquals(6, catalog.roots().size());
        assertEquals(24, catalog.leaves().size());
        assertEquals(300, plan.products().size());
        assertEquals(39, plan.storeConfigs().size());
        assertEquals(66, catalog.defaultsByKey().size());
        assertEquals(13, catalog.configJsonByType().size());

        assertEquals(1, plan.users().stream().filter(u -> "PLATFORM_ADMIN".equals(u.platformRole())).count());
        List<SeedPlan.SeedUser> consumers = plan.users().stream()
                .filter(u -> u.username().endsWith("_consumer")).toList();
        assertEquals(3, consumers.size());

        Set<String> consumerNames = new HashSet<>();
        consumers.forEach(c -> consumerNames.add(c.username()));
        assertTrue(plan.storeMembers().stream().noneMatch(m -> consumerNames.contains(m.username())),
                "consumers must not have store_members records");
        for (SeedPlan.SeedStore store : plan.stores()) {
            Set<String> roles = new HashSet<>();
            for (SeedPlan.SeedStoreMember member : plan.storeMembers()) {
                if (member.storeKey().equals(store.storeKey())) {
                    roles.add(member.role());
                }
            }
            assertEquals(Set.of("STORE_ADMIN", "OPS", "CS", "APPROVER"), roles);
        }

        long skuTotal = 0;
        long inventoryTotal = 0;
        Set<String> skuCodes = new HashSet<>();
        for (SeedPlan.SeedProduct product : plan.products()) {
            assertTrue(product.skus().size() >= 1 && product.skus().size() <= 5);
            assertTrue(product.title().codePointCount(0, product.title().length()) <= catalog.titleMaxChars());
            assertEquals("ONLINE", product.status());
            assertEquals("PASS", product.complianceStatus());
            assertEquals("NONE", product.riskLevel());
            assertEquals(1, product.currentVersionNo());
            assertFalse(product.images().isEmpty());
            for (String image : product.images()) {
                assertTrue(image.startsWith("/seed/placeholders/"));
                assertTrue(new ClassPathResource("static" + image).exists(), "missing placeholder " + image);
            }
            Set<String> specKeys = new HashSet<>();
            for (SeedPlan.SeedSku sku : product.skus()) {
                skuTotal++;
                assertTrue(skuCodes.add(sku.skuCode()));
                assertTrue(sku.priceCents() > 0);
                assertTrue(sku.costCents() >= 0);
                assertTrue(sku.priceCents() >= sku.costCents());
                assertTrue(specKeys.add(sku.spec().toString()), "duplicate spec in product " + product.spuCode());
            }
            assertNotNull(product.templateSource());
            assertTrue(Set.of("DUMMYJSON_PATTERN", "SYNTHETIC").contains(product.templateSource()));
        }
        assertEquals(900, skuTotal);
        assertTrue(skuTotal >= 300 && skuTotal <= 1500);

        for (SeedPlan.SeedInventory inventory : plan.inventories()) {
            inventoryTotal++;
            assertTrue(inventory.onHand() >= 20 && inventory.onHand() <= 200);
            assertEquals(0, inventory.reserved());
            assertEquals(0, inventory.locked());
            assertTrue(inventory.onHand() - inventory.reserved() - inventory.locked() >= 0);
        }
        assertEquals(900, inventoryTotal);
        assertEquals(900, plan.inventoryLogs().size());
        assertTrue(plan.inventoryLogs().stream().allMatch(
                l -> "SEED_INIT".equals(l.changeType()) && "SEED_INIT".equals(l.bizType())
                        && "SEED".equals(l.source()) && l.deltaOnHand() == l.afterOnHand()));

        SeedCatalog.InventoryDefaults defaults = catalog.inventoryDefaults();
        assertEquals(900, plan.inventoryPolicies().size());
        for (SeedPlan.SeedInventoryPolicy policy : plan.inventoryPolicies()) {
            assertEquals(defaults.safetyStock(), policy.safetyStock());
            assertEquals(defaults.leadTimeDays(), policy.leadTimeDays());
            assertEquals(defaults.safetyCoverDays(), policy.safetyCoverDays());
            assertEquals(defaults.nearStockoutDays(), policy.nearStockoutDays());
            assertEquals(defaults.slowMovingDays(), policy.slowMovingDays());
            assertEquals(defaults.slowMovingMinAvailable(), policy.slowMovingMinAvailable());
        }

        for (SeedPlan.SeedStoreConfig config : plan.storeConfigs()) {
            JsonNode expected = objectMapper.readTree(catalog.configJsonByType().get(config.configType()));
            JsonNode actual = objectMapper.readTree(config.configJson());
            assertEquals(expected, actual);
        }

        for (SeedPlan.SeedUser user : plan.users()) {
            checkNoPii(user.username());
            checkNoPii(user.nickname());
        }
        for (SeedPlan.SeedProduct product : plan.products()) {
            checkNoPii(product.title());
            checkNoPii(product.brand());
            checkNoPii(product.description());
        }
    }

    private static void checkNoPii(String value) {
        assertFalse(EMAIL.matcher(value).find(), "email-like value: " + value);
        assertFalse(PHONE.matcher(value).find(), "phone-like value: " + value);
    }
}
