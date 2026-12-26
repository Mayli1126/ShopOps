package com.shopops.catalog.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** Builds/parses immutable product_versions snapshots used by DRAFT_EDIT/SUBMIT/PRICE_CHANGE/ROLLBACK. */
@Component
public class ProductSnapshotSupport {
    private final ObjectMapper objectMapper;

    public ProductSnapshotSupport(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public ObjectNode build(Subject subject) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("spu_code", subject.spuCode());
        root.put("category_id", subject.categoryId());
        root.put("title", subject.title());
        if (subject.brand() == null) {
            root.putNull("brand");
        } else {
            root.put("brand", subject.brand());
        }
        if (subject.description() == null) {
            root.putNull("description");
        } else {
            root.put("description", subject.description());
        }
        root.set("selling_points", subject.sellingPoints() == null
                ? objectMapper.nullNode() : subject.sellingPoints());
        root.set("images", subject.images() == null ? objectMapper.nullNode() : subject.images());
        ArrayNode skus = root.putArray("skus");
        for (SkuSubject sku : subject.skus()) {
            ObjectNode node = skus.addObject();
            if (sku.id() != null) {
                node.put("id", sku.id());
            }
            node.put("sku_code", sku.skuCode());
            if (sku.spec() == null) {
                node.putNull("spec");
            } else {
                node.set("spec", sku.spec());
            }
            node.put("price_cents", sku.priceCents());
            node.put("cost_cents", sku.costCents());
            node.put("active", "ACTIVE".equals(sku.status()) || sku.status() == null);
        }
        return root;
    }

    public Subject fromProduct(OpsProductRow product, List<OpsSkuRow> skus) {
        List<SkuSubject> skuSubjects = new ArrayList<>();
        for (OpsSkuRow sku : skus) {
            skuSubjects.add(new SkuSubject(sku.id(), sku.skuCode(), readObject(sku.specJson()),
                    sku.priceCents(), sku.costCents(), sku.status()));
        }
        return new Subject(product.id(), product.storeId(), product.spuCode(), product.categoryId(),
                product.title(), product.brand(), product.description(),
                readArray(product.sellingPointsJson()), readArray(product.imagesJson()),
                List.copyOf(skuSubjects));
    }

    public Subject fromSnapshot(String productId, String storeId, JsonNode snapshot) {
        JsonNode node = snapshot == null || !snapshot.isObject() ? objectMapper.createObjectNode()
                : snapshot;
        String spuCode = text(node, "spu_code");
        String categoryId = text(node, "category_id");
        String title = text(node, "title");
        String brand = text(node, "brand");
        String description = text(node, "description");
        JsonNode selling = node.has("selling_points") ? node.get("selling_points")
                : node.get("selling_points_json");
        JsonNode images = node.has("images") ? node.get("images") : node.get("images_json");
        List<SkuSubject> skus = new ArrayList<>();
        JsonNode skuArray = node.get("skus");
        if (skuArray != null && skuArray.isArray()) {
            for (JsonNode sku : skuArray) {
                if (!sku.isObject()) {
                    continue;
                }
                String id = text(sku, "id");
                String skuCode = text(sku, "sku_code");
                if (skuCode == null && id == null) {
                    continue;
                }
                JsonNode spec = sku.has("spec") ? sku.get("spec")
                        : sku.has("spec_json") ? sku.get("spec_json") : null;
                long price = sku.path("price_cents").asLong(0L);
                long cost = sku.path("cost_cents").asLong(0L);
                String status;
                if (sku.has("status") && sku.get("status").isTextual()) {
                    status = sku.get("status").asText();
                } else if (sku.has("active")) {
                    status = sku.get("active").asBoolean(true) ? "ACTIVE" : "INACTIVE";
                } else {
                    status = "ACTIVE";
                }
                skus.add(new SkuSubject(id, skuCode, spec == null || spec.isNull() ? null
                        : spec.deepCopy(), price, cost, status));
            }
        }
        return new Subject(productId, storeId, spuCode, categoryId, title, brand, description,
                selling == null || selling.isNull() ? null : selling.deepCopy(),
                images == null || images.isNull() ? null : images.deepCopy(),
                List.copyOf(skus));
    }

    public JsonNode readObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    public JsonNode readArray(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isArray() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    public String toJson(JsonNode node) {
        try {
            return node == null ? null : objectMapper.writeValueAsString(node);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize product JSON");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return value.isTextual() ? value.asText() : null;
    }

    public record Subject(String productId, String storeId, String spuCode, String categoryId,
                          String title, String brand, String description, JsonNode sellingPoints,
                          JsonNode images, List<SkuSubject> skus) {
    }

    public record SkuSubject(String id, String skuCode, JsonNode spec, long priceCents,
                             long costCents, String status) {
    }
}
