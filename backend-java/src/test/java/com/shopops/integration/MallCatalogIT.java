package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.CatalogTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MallCatalogIT extends CatalogTestBase {
    private static final LocalDateTime BASE = LocalDateTime.now(ZoneOffset.UTC).minusHours(10).withNano(0);

    @Test
    void m01OnlyOnlineProducts() {
        String root = fixture.createCategory(UuidV7.nextString(), "测试根类目", null, 100, "ACTIVE");
        String leaf = fixture.createCategory(UuidV7.nextString(), "测试叶子", root, 101, "ACTIVE");
        String storeA = fixture.createStore(UuidV7.nextString(), "Mall Active Store", "DEMO",
                "ACTIVE", null, BASE.minusHours(2));
        String storeReal = fixture.createStore(UuidV7.nextString(), "Mall Real Store", "REAL",
                "ACTIVE", null, BASE.minusHours(3));
        String storeEval = fixture.createStore(UuidV7.nextString(), "Mall Eval Store", "EVAL",
                "ACTIVE", null, BASE.minusHours(1));
        String storeInactive = fixture.createStore(UuidV7.nextString(), "Mall Inactive Store", "DEMO",
                "INACTIVE", null, BASE.minusHours(1));
        String storeDeleted = fixture.createStore(UuidV7.nextString(), "Mall Deleted Store", "DEMO",
                "ACTIVE", BASE.minusHours(1), BASE.minusHours(1));

        String pOnline = fixture.createProduct(UuidV7.nextString(), storeA, leaf, "SPU-M01-1",
                "Online Shampoo", "BrandA", "desc online", "ONLINE", null, BASE);
        String skuA = fixture.createSku(UuidV7.nextString(), storeA, pOnline, "SKU-M01-1",
                "{\"size\":\"100ml\"}", 1200, 700, "ACTIVE", BASE);
        fixture.createInventory(skuA, storeA, 10, 2, 1);
        String skuB = fixture.createSku(UuidV7.nextString(), storeA, pOnline, "SKU-M01-2",
                "{\"size\":\"200ml\"}", 1000, 600, "ACTIVE", BASE);
        fixture.createInventory(skuB, storeA, 3, 0, 0);
        String skuDisabled = fixture.createSku(UuidV7.nextString(), storeA, pOnline, "SKU-M01-3",
                "{\"size\":\"50ml\"}", 500, 300, "DISABLED", BASE);
        fixture.createInventory(skuDisabled, storeA, 99, 0, 0);

        String pOnline2 = fixture.createProduct(UuidV7.nextString(), storeA, leaf, "SPU-M01-2",
                "Online Soap", "BrandB", "desc two", "ONLINE", null, BASE.plusMinutes(1));
        String skuC = fixture.createSku(UuidV7.nextString(), storeA, pOnline2, "SKU-M01-4",
                "{\"size\":\"1pcs\"}", 900, 400, "ACTIVE", BASE);
        fixture.createInventory(skuC, storeA, 5, 0, 0);

        String pOffline = fixture.createProduct(UuidV7.nextString(), storeA, leaf, "SPU-M01-OFF",
                "Offline Product", "BrandA", "offline", "OFFLINE", null, BASE);
        String pDraft = fixture.createProduct(UuidV7.nextString(), storeA, leaf, "SPU-M01-DRAFT",
                "Draft Product", "BrandA", "draft", "DRAFT", null, BASE);
        String pDeleted = fixture.createProduct(UuidV7.nextString(), storeA, leaf, "SPU-M01-DEL",
                "Deleted Product", "BrandA", "deleted", "ONLINE", BASE.minusMinutes(1), BASE);
        String pEval = fixture.createProduct(UuidV7.nextString(), storeEval, leaf, "SPU-M01-EVAL",
                "Eval Product", "BrandE", "eval", "ONLINE", null, BASE);
        String pInactiveStore = fixture.createProduct(UuidV7.nextString(), storeInactive, leaf,
                "SPU-M01-INA", "Inactive Store Product", "BrandI", "inactive", "ONLINE", null, BASE);
        String pStoreDeleted = fixture.createProduct(UuidV7.nextString(), storeDeleted, leaf,
                "SPU-M01-SDEL", "Deleted Store Product", "BrandD", "store deleted", "ONLINE", null, BASE);
        String pReal = fixture.createProduct(UuidV7.nextString(), storeReal, leaf, "SPU-M01-REAL",
                "Real Store Product", "BrandR", "real", "ONLINE", null, BASE.minusMinutes(2));
        String realSku = fixture.createSku(UuidV7.nextString(), storeReal, pReal, "SKU-M01-REAL",
                "{\"size\":\"1pcs\"}", 1500, 800, "ACTIVE", BASE);
        fixture.createInventory(realSku, storeReal, 4, 0, 0);

        ResponseEntity<JsonNode> response = get("/api/mall/products?store_id=" + storeA);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode data = response.getBody().path("data");
        assertEquals(2, data.path("total").asInt());
        assertEquals(1, data.path("page").asInt());
        assertEquals(20, data.path("page_size").asInt());
        assertTrue(ids(data.path("items")).contains(pOnline));
        assertTrue(ids(data.path("items")).contains(pOnline2));
        assertFalse(ids(data.path("items")).contains(pOffline));
        assertFalse(ids(data.path("items")).contains(pDraft));
        assertFalse(ids(data.path("items")).contains(pDeleted));

        JsonNode onlineItem = findById(data.path("items"), pOnline);
        assertNotNull(onlineItem);
        assertEquals("ONLINE", onlineItem.path("status").asText());
        assertEquals(1000, onlineItem.path("min_price_cents").asInt());
        assertEquals("BrandA", onlineItem.path("brand").asText());
        assertTrue(onlineItem.path("selling_points_json").isArray());
        assertTrue(onlineItem.path("images_json").isArray());
        assertFalse(onlineItem.has("cost_cents"));
        assertFalse(onlineItem.has("spu_code"));
        assertFalse(onlineItem.has("current_version_no"));
        assertFalse(onlineItem.has("compliance_status"));
        assertFalse(onlineItem.has("risk_level"));
        assertFalse(onlineItem.has("version"));
        String raw = response.getBody().toString();
        assertFalse(raw.contains("cost_cents"));
        assertFalse(raw.contains("SPU-M01-1"));

        ResponseEntity<JsonNode> all = get("/api/mall/products?page_size=100");
        assertEquals(200, all.getStatusCode().value());
        Set<String> allIds = ids(all.getBody().path("data").path("items"));
        assertTrue(allIds.contains(pOnline));
        assertTrue(allIds.contains(pReal));
        assertFalse(allIds.contains(pEval), "EVAL store product must not be public");
        assertFalse(allIds.contains(pInactiveStore));
        assertFalse(allIds.contains(pStoreDeleted));
        assertFalse(allIds.contains(pOffline));
        assertFalse(allIds.contains(pDraft));
        assertFalse(allIds.contains(pDeleted));

        ResponseEntity<JsonNode> ascPage1 = get("/api/mall/products?store_id=" + storeA
                + "&sort=created_at&page=1&page_size=1");
        assertEquals(200, ascPage1.getStatusCode().value());
        assertEquals(2, ascPage1.getBody().path("data").path("total").asInt());
        assertEquals(1, ascPage1.getBody().path("data").path("items").size());
        assertEquals(pOnline, ascPage1.getBody().path("data").path("items").get(0).path("id").asText());
        ResponseEntity<JsonNode> ascPage2 = get("/api/mall/products?store_id=" + storeA
                + "&sort=created_at&page=2&page_size=1");
        assertEquals(pOnline2, ascPage2.getBody().path("data").path("items").get(0).path("id").asText());
        ResponseEntity<JsonNode> desc = get("/api/mall/products?store_id=" + storeA
                + "&sort=-created_at&page_size=100");
        assertEquals(pOnline2, desc.getBody().path("data").path("items").get(0).path("id").asText());

        assertEquals(400, get("/api/mall/products?page_size=101").getStatusCode().value());
        assertEquals(400, get("/api/mall/products?page=0").getStatusCode().value());
        assertEquals(400, get("/api/mall/products?sort=updated_at").getStatusCode().value());
        assertEquals("VALIDATION_ERROR", get("/api/mall/products?store_id=not-a-uuid")
                .getBody().path("code").asText());
        assertEquals("VALIDATION_ERROR", get("/api/mall/products?category_id=bad")
                .getBody().path("code").asText());
    }

    @Test
    void m01OfflineCannotAddOrOrder() {
        String category = fixture.createCategory(UuidV7.nextString(), "Test Leaf", null, 110, "ACTIVE");
        String store = fixture.createStore(UuidV7.nextString(), "Visibility Store", "DEMO",
                "ACTIVE", null, BASE.minusHours(2));
        String evalStore = fixture.createStore(UuidV7.nextString(), "Hidden Eval", "EVAL",
                "ACTIVE", null, BASE.minusHours(2));
        String inactiveStore = fixture.createStore(UuidV7.nextString(), "Hidden Inactive", "DEMO",
                "INACTIVE", null, BASE.minusHours(2));

        String online = fixture.createProduct(UuidV7.nextString(), store, category, "SPU-V-1",
                "Visible Title", "BrandV", "visible", "ONLINE", null, BASE);
        String offline = fixture.createProduct(UuidV7.nextString(), store, category, "SPU-V-2",
                "Offline Secret Title", "BrandV", "hidden", "OFFLINE", null, BASE);
        String deleted = fixture.createProduct(UuidV7.nextString(), store, category, "SPU-V-3",
                "Deleted Secret Title", "BrandV", "hidden", "ONLINE", BASE.minusMinutes(1), BASE);
        String evalProduct = fixture.createProduct(UuidV7.nextString(), evalStore, category, "SPU-V-4",
                "Eval Secret Title", "BrandE", "hidden", "ONLINE", null, BASE);
        String inactiveProduct = fixture.createProduct(UuidV7.nextString(), inactiveStore, category,
                "SPU-V-5", "Inactive Secret Title", "BrandI", "hidden", "ONLINE", null, BASE);
        String sku = fixture.createSku(UuidV7.nextString(), store, online, "SKU-V-1",
                "{\"size\":\"1pcs\"}", 1000, 500, "ACTIVE", BASE);
        fixture.createInventory(sku, store, 5, 0, 0);

        ResponseEntity<JsonNode> ok = get("/api/mall/products/" + online);
        assertEquals(200, ok.getStatusCode().value());
        assertEquals("Visible Title", ok.getBody().path("data").path("title").asText());

        ResponseEntity<JsonNode> offlineResponse = get("/api/mall/products/" + offline);
        assertEquals(404, offlineResponse.getStatusCode().value());
        assertEquals("PRODUCT_NOT_ONLINE", offlineResponse.getBody().path("code").asText());
        assertFalse(offlineResponse.getBody().toString().contains("Offline Secret Title"));

        ResponseEntity<JsonNode> deletedResponse = get("/api/mall/products/" + deleted);
        assertEquals(404, deletedResponse.getStatusCode().value());
        assertEquals("PRODUCT_NOT_ONLINE", deletedResponse.getBody().path("code").asText());
        assertFalse(deletedResponse.getBody().toString().contains("Deleted Secret Title"));

        ResponseEntity<JsonNode> evalResponse = get("/api/mall/products/" + evalProduct);
        assertEquals(404, evalResponse.getStatusCode().value());
        assertEquals("NOT_FOUND", evalResponse.getBody().path("code").asText());

        ResponseEntity<JsonNode> inactiveResponse = get("/api/mall/products/" + inactiveProduct);
        assertEquals(404, inactiveResponse.getStatusCode().value());
        assertEquals("NOT_FOUND", inactiveResponse.getBody().path("code").asText());

        String missingId = UUID.randomUUID().toString();
        ResponseEntity<JsonNode> missingResponse = get("/api/mall/products/" + missingId);
        assertEquals(404, missingResponse.getStatusCode().value());
        assertEquals("NOT_FOUND", missingResponse.getBody().path("code").asText());

        ResponseEntity<JsonNode> malformed = get("/api/mall/products/not-a-uuid");
        assertEquals(404, malformed.getStatusCode().value());
        assertEquals("NOT_FOUND", malformed.getBody().path("code").asText());
    }

    @Test
    void m01SearchCategoryDetail() {
        String root = fixture.createCategory(UuidV7.nextString(), "Search Root", null, 120, "ACTIVE");
        String childA = fixture.createCategory(UuidV7.nextString(), "Search Child A", root, 121, "ACTIVE");
        String childB = fixture.createCategory(UuidV7.nextString(), "Search Child B", root, 122, "ACTIVE");
        String otherRoot = fixture.createCategory(UuidV7.nextString(), "Search Other Root", null, 130, "ACTIVE");
        String otherLeaf = fixture.createCategory(UuidV7.nextString(), "Search Other Leaf", otherRoot, 131, "ACTIVE");
        String inactiveCategory = fixture.createCategory(UuidV7.nextString(), "Inactive Category", root, 123, "INACTIVE");
        String store = fixture.createStore(UuidV7.nextString(), "Search Store", "DEMO",
                "ACTIVE", null, BASE.minusHours(2));

        String pA = fixture.createProduct(UuidV7.nextString(), store, childA, "SPU-S-A",
                "Alpha Shampoo", "BrandX", "gentle care for hair", "ONLINE", null, BASE);
        String pB = fixture.createProduct(UuidV7.nextString(), store, childB, "SPU-S-B",
                "Beta Cream", "BrandY", "daily cream", "ONLINE", null, BASE);
        String pC = fixture.createProduct(UuidV7.nextString(), store, otherLeaf, "SPU-S-C",
                "Gamma Phone", "BrandZ", "mobile device", "ONLINE", null, BASE);

        String sku1 = fixture.createSku(UuidV7.nextString(), store, pA, "SKU-S-A1",
                "{\"color\":\"red\"}", 2000, 900, "ACTIVE", BASE);
        fixture.createInventory(sku1, store, 10, 3, 2);
        fixture.createSku(UuidV7.nextString(), store, pA, "SKU-S-A2",
                "{\"color\":\"blue\"}", 1800, 800, "ACTIVE", BASE);
        fixture.createSku(UuidV7.nextString(), store, pA, "SKU-S-A3",
                "{\"color\":\"green\"}", 1000, 500, "DISABLED", BASE);
        String skuB = fixture.createSku(UuidV7.nextString(), store, pB, "SKU-S-B1",
                "{\"color\":\"white\"}", 1500, 700, "ACTIVE", BASE);
        fixture.createInventory(skuB, store, 8, 0, 0);
        String skuC = fixture.createSku(UuidV7.nextString(), store, pC, "SKU-S-C1",
                "{\"color\":\"black\"}", 999, 400, "ACTIVE", BASE);
        fixture.createInventory(skuC, store, 8, 0, 0);

        ResponseEntity<JsonNode> byParentCategory = get("/api/mall/products?category_id=" + root);
        assertEquals(200, byParentCategory.getStatusCode().value());
        Set<String> categoryIds = ids(byParentCategory.getBody().path("data").path("items"));
        assertEquals(Set.of(pA, pB), categoryIds);

        assertEquals(Set.of(pA), ids(get("/api/mall/products?keyword=BrandX").getBody().path("data").path("items")));
        assertEquals(Set.of(pA), ids(get("/api/mall/products?keyword=gentle").getBody().path("data").path("items")));
        assertEquals(Set.of(pA), ids(get("/api/mall/products?keyword=Alpha").getBody().path("data").path("items")));
        assertEquals(0, get("/api/mall/products?keyword=no-such-text-xyz").getBody().path("data").path("total").asInt());
        assertTrue(ids(get("/api/mall/products?keyword=%25").getBody().path("data").path("items")).isEmpty());
        assertEquals(Set.of(pC), ids(get("/api/mall/products?store_id=" + store
                + "&category_id=" + otherRoot).getBody().path("data").path("items")));

        ResponseEntity<JsonNode> detail = get("/api/mall/products/" + pA);
        assertEquals(200, detail.getStatusCode().value(), String.valueOf(detail.getBody()));
        JsonNode product = detail.getBody().path("data");
        assertEquals(pA, product.path("id").asText());
        assertEquals(store, product.path("store_id").asText());
        assertEquals(childA, product.path("category_id").asText());
        assertEquals(1800, product.path("min_price_cents").asInt());
        assertTrue(product.path("images_json").isArray());
        assertTrue(product.path("skus").isArray());
        assertEquals(2, product.path("skus").size());
        assertFalse(product.has("cost_cents"));
        assertFalse(product.has("spu_code"));
        assertFalse(product.has("version"));
        assertFalse(product.has("compliance_status"));
        assertFalse(detail.getBody().toString().contains("cost_cents"));

        JsonNode expensive = findSkuByPrice(product.path("skus"), 2000);
        assertNotNull(expensive);
        assertEquals(5, expensive.path("available").asInt());
        assertEquals("red", expensive.path("spec_json").path("color").asText());
        assertEquals("ACTIVE", expensive.path("status").asText());
        assertFalse(expensive.has("store_id"));
        assertFalse(expensive.has("cost_cents"));
        JsonNode noInventory = findSkuByPrice(product.path("skus"), 1800);
        assertNotNull(noInventory);
        assertEquals(0, noInventory.path("available").asInt());

        String imagePath = product.path("images_json").get(0).asText();
        assertTrue(imagePath.startsWith("/seed/placeholders/"));
        ResponseEntity<String> image = getRaw(imagePath);
        assertEquals(200, image.getStatusCode().value());
        assertNotNull(image.getHeaders().getContentType());
        assertTrue(image.getHeaders().getContentType().toString().contains("image/svg+xml"));
        assertTrue(image.getBody() != null && image.getBody().contains("<svg"));

        ResponseEntity<JsonNode> categories = get("/api/mall/categories");
        assertEquals(200, categories.getStatusCode().value());
        JsonNode catData = categories.getBody().path("data");
        assertTrue(catData.path("items").isArray());
        assertEquals(catData.path("items").size(), catData.path("total").asInt());
        assertTrue(ids(catData.path("items")).containsAll(List.of(root, childA, childB, otherRoot, otherLeaf)));
        assertFalse(ids(catData.path("items")).contains(inactiveCategory));
        JsonNode rootCat = findById(catData.path("items"), root);
        assertNotNull(rootCat);
        assertTrue(rootCat.has("parent_id"));
        assertTrue(rootCat.path("parent_id").isNull());
        assertFalse(rootCat.has("children"));
        int rootIndex = indexOf(catData.path("items"), root);
        int childAIndex = indexOf(catData.path("items"), childA);
        assertTrue(rootIndex < childAIndex, "categories must be sorted by sort_no ascending");

        String evalStore = fixture.createStore(UuidV7.nextString(), "Hidden Eval Store", "EVAL",
                "ACTIVE", null, BASE.minusHours(1));
        ResponseEntity<JsonNode> stores = get("/api/mall/stores?page=1&page_size=100");
        assertEquals(200, stores.getStatusCode().value());
        JsonNode storeItems = stores.getBody().path("data").path("items");
        Set<String> storeIds = ids(storeItems);
        assertTrue(storeIds.contains(store));
        assertFalse(storeIds.contains(evalStore));
        JsonNode storeItem = findById(storeItems, store);
        assertNotNull(storeItem);
        assertFalse(storeItem.has("owner_id"));
        assertFalse(storeItem.has("seed_version"));
        assertFalse(storeItem.has("eval_run_id"));
        assertEquals("DEMO", storeItem.path("store_type").asText());
        assertEquals(400, get("/api/mall/stores?page=0").getStatusCode().value());
    }

    private static Set<String> ids(JsonNode items) {
        Set<String> values = new HashSet<>();
        if (items != null && items.isArray()) {
            for (JsonNode item : items) {
                values.add(item.path("id").asText());
            }
        }
        return values;
    }

    private static JsonNode findById(JsonNode items, String id) {
        if (items != null && items.isArray()) {
            for (JsonNode item : items) {
                if (id.equals(item.path("id").asText())) {
                    return item;
                }
            }
        }
        return null;
    }

    private static int indexOf(JsonNode items, String id) {
        List<String> values = new ArrayList<>();
        items.forEach(node -> values.add(node.path("id").asText()));
        return values.indexOf(id);
    }

    private static JsonNode findSkuByPrice(JsonNode skus, long priceCents) {
        if (skus != null && skus.isArray()) {
            for (JsonNode sku : skus) {
                if (sku.path("price_cents").asLong() == priceCents) {
                    return sku;
                }
            }
        }
        return null;
    }
}
