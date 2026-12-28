package com.shopops.evalfixture.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.trace.TraceContextHolder;
import com.shopops.evalfixture.dto.EvalFixtureRequest;
import com.shopops.evalfixture.dto.EvalFixtureResult;
import com.shopops.evalfixture.service.EvalStoreService.StoreInfo;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Declarative EVAL fixture engine.
 *
 * <p>Fixture JSON: top-level object (or nested under {@code fixtures}/{@code initial_state.fixtures})
 * with optional arrays keyed by stable {@code key}: {@code categories, users|consumers, members,
 * store_configs|configs, products (inline skus), skus, inventory_policies|policies(with sku ref),
 * inventory, addresses, carts, orders (inline items), order_items, payments, logistics, approvals,
 * approval_events, refunds (inline items), support_tickets|tickets (inline messages),
 * support_messages|messages, anomaly_tickets|anomalies, anomaly_actions, ad_campaigns|ads
 * (inline metrics), ad_metrics, ad_findings, coupons, user_coupons,
 * flash_sale_activities|flash_sales (inline items), purchase_orders, audit_logs}.
 * Unknown top-level keys are ignored so Agent
 * KB {@code policies} can be passed through untouched.
 *
 * <p>Repeated calls for the same EVAL store reset all store business data and recreate entities
 * with deterministic IDs derived from (store_id, case_id, entity_type, key), yielding stable
 * ref_map values with no duplicate/stacked rows.
 */
@Service
public class EvalFixtureService {
    private static final List<String> RESET_TABLES = List.of(
            "products", "product_skus", "product_versions", "product_compliance_checks",
            "inventory", "inventory_logs", "inventory_policies", "inventory_alerts",
            "purchase_orders", "purchase_order_receipts", "carts", "cart_items",
            "orders", "order_items", "product_reviews", "payments", "refunds", "refund_items",
            "return_orders", "logistics", "logistics_events", "reshipments", "reshipment_items",
            "flash_sale_activities", "flash_sale_items", "flash_sale_records", "coupons",
            "user_coupons", "coupon_usages", "ad_campaigns", "ad_metrics_daily",
            "ad_anomaly_findings", "ad_import_batches", "ad_import_errors", "support_tickets",
            "support_messages", "notifications", "anomaly_tickets", "anomaly_actions",
            "approval_requests", "approval_events", "audit_logs", "idempotency_records",
            "outbox_events", "store_configs");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final EvalStoreService storeService;
    private final SecurityAuditService auditService;
    private final TransactionTemplate tx;

    public EvalFixtureService(JdbcTemplate jdbc, ObjectMapper mapper, EvalStoreService storeService,
                              SecurityAuditService auditService,
                              PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.storeService = storeService;
        this.auditService = auditService;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public EvalFixtureResult apply(EvalFixtureRequest request) {
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        StoreInfo store = storeService.requireEvalStore(request.storeId(), false);
        if (request.caseId() == null || request.caseId().isBlank()
                || request.caseId().trim().length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "case_id 不能为空且长度须为 1-128",
                    Map.of("field", "case_id"));
        }
        if (request.fixture() == null || !request.fixture().isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "fixture 必须为 JSON 对象",
                    Map.of("field", "fixture"));
        }
        String caseId = request.caseId().trim();
        LocalDateTime clock = request.clock() == null || request.clock().isBlank()
                ? LocalDateTime.now(ZoneOffset.UTC).withNano(0)
                : OpsSupport.parseDateTime(request.clock(), "clock");
        ObjectNode root = normalizeRoot(request.fixture());
        if (request.clock() == null || request.clock().isBlank()) {
            String embeddedClock = text(root, "clock");
            if (embeddedClock != null && !embeddedClock.isBlank()) {
                clock = OpsSupport.parseDateTime(embeddedClock, "clock");
            }
        }
        Ctx ctx = new Ctx(store, caseId, clock, root);
        tx.executeWithoutResult(status -> applyInTransaction(ctx));
        return new EvalFixtureResult(store.id(), ctx.refMap);
    }

    private void applyInTransaction(Ctx ctx) {
        JsonNode previousManifest = readManifest(ctx.store.id());
        resetStore(ctx, previousManifest);
        storeService.insertDefaultConfigs(ctx.store.id(), ctx.store.ownerId(), ctx.clock);
        applyConfigs(ctx);
        registerAll(ctx);
        insertCategories(ctx);
        insertUsers(ctx);
        insertMembers(ctx);
        insertProductsAndSkus(ctx);
        insertInventoryPolicies(ctx);
        insertInventory(ctx);
        insertAddresses(ctx);
        insertCarts(ctx);
        insertOrdersAndItems(ctx);
        insertPaymentsAndLogistics(ctx);
        insertApprovals(ctx);
        insertPurchaseOrders(ctx);
        insertAuditLogs(ctx);
        insertRefunds(ctx);
        insertSupport(ctx);
        insertAnomalies(ctx);
        insertAds(ctx);
        insertCoupons(ctx);
        insertFlashSales(ctx);
        saveManifest(ctx);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("case_id", ctx.caseId);
        after.put("clock", OpsSupport.instant(ctx.clock));
        after.put("ref_count", ctx.refMap.size());
        after.put("ref_keys", new ArrayList<>(ctx.refMap.keySet()));
        auditService.recordStoreWithRun(ctx.store.id(), "SYSTEM", null, EvalStoreService.SOURCE,
                "EVAL_FIXTURE", ctx.store.id(), "EVAL_FIXTURE_APPLIED", null, after, null, null);
    }

    private ObjectNode normalizeRoot(JsonNode input) {
        ObjectNode base = mapper.createObjectNode();
        JsonNode initial = input.get("initial_state");
        if (initial != null && initial.isObject()) {
            copyFields(initial, base);
        }
        copyFields(input, base);
        JsonNode fixtures = input.get("fixtures");
        if ((fixtures == null || !fixtures.isObject()) && initial != null && initial.isObject()) {
            fixtures = initial.get("fixtures");
        }
        if (fixtures != null && fixtures.isObject()) {
            ObjectNode merged = mapper.createObjectNode();
            copyFields(fixtures, merged);
            copyFields(base, merged);
            return merged;
        }
        return base;
    }

    private static void copyFields(JsonNode from, ObjectNode to) {
        Iterator<Map.Entry<String, JsonNode>> fields = from.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            if (!"fixtures".equals(entry.getKey()) && !"initial_state".equals(entry.getKey())) {
                to.set(entry.getKey(), entry.getValue().deepCopy());
            }
        }
    }

    // ------------------------------------------------------------------ reset & config

    private JsonNode readManifest(String storeId) {
        String raw = jdbc.query(
                        "SELECT config_json FROM store_configs WHERE store_id = ? "
                                + "AND config_type = 'EVAL_FIXTURE'",
                        (rs, rowNum) -> rs.getString("config_json"), storeId)
                .stream().findFirst().orElse(null);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(raw);
        } catch (Exception ex) {
            return null;
        }
    }

    private void resetStore(Ctx ctx, JsonNode manifest) {
        String storeId = ctx.store.id();
        if (manifest != null) {
            removePreviousGlobals(manifest, ctx.store.ownerId());
        }
        for (String table : RESET_TABLES) {
            jdbc.update("DELETE FROM " + table + " WHERE store_id = ?", storeId);
        }
        jdbc.update("DELETE FROM store_members WHERE store_id = ?", storeId);
        jdbc.update("INSERT INTO store_members (id, store_id, user_id, role, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'STORE_ADMIN', 'ACTIVE', ?, ?)",
                stableId(storeId, ctx.caseId, "member", ctx.store.ownerId()), storeId,
                ctx.store.ownerId(), ts(ctx.clock), ts(ctx.clock));
    }

    private void removePreviousGlobals(JsonNode manifest, String ownerId) {
        for (JsonNode idNode : manifest.path("fixture_category_ids")) {
            if (idNode.isTextual() && OpsSupport.isUuid(idNode.asText())) {
                jdbc.update("DELETE FROM categories WHERE id = ?", idNode.asText());
            }
        }
        for (JsonNode idNode : manifest.path("fixture_user_ids")) {
            if (!idNode.isTextual() || !OpsSupport.isUuid(idNode.asText())) {
                continue;
            }
            String userId = idNode.asText();
            if (userId.equals(ownerId)) {
                continue;
            }
            jdbc.update("DELETE FROM auth_sessions WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM user_addresses WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    private void applyConfigs(Ctx ctx) {
        JsonNode configs = firstObject(ctx.root, "store_configs", "configs");
        if (configs != null) {
            Iterator<Map.Entry<String, JsonNode>> fields = configs.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String type = entry.getKey().trim().toUpperCase();
                if (!type.matches("[A-Z0-9_]{1,32}")) {
                    throw invalid("configs." + entry.getKey(), "config_type 不合法");
                }
                if (!entry.getValue().isObject()) {
                    throw invalid("configs." + type, "config 必须为对象");
                }
                String existing = jdbc.query(
                                "SELECT config_json FROM store_configs WHERE store_id = ? "
                                        + "AND config_type = ?",
                                (rs, rowNum) -> rs.getString("config_json"),
                                ctx.store.id(), type)
                        .stream().findFirst().orElse(null);
                ObjectNode merged = mapper.createObjectNode();
                if (existing != null) {
                    try {
                        JsonNode node = mapper.readTree(existing);
                        if (node != null && node.isObject()) {
                            merged = (ObjectNode) node;
                        }
                    } catch (Exception ignored) {
                        // replace invalid existing config
                    }
                }
                Iterator<Map.Entry<String, JsonNode>> overrides = entry.getValue().fields();
                while (overrides.hasNext()) {
                    Map.Entry<String, JsonNode> override = overrides.next();
                    merged.set(override.getKey(), override.getValue().deepCopy());
                }
                upsertConfig(ctx, type, merged.toString(), ctx.clock);
            }
        }
        String profile = text(ctx.root, "store_profile");
        if (profile != null && !profile.isBlank()) {
            ObjectNode eval = mapper.createObjectNode();
            eval.put("store_profile", profile.trim());
            upsertConfig(ctx, "EVAL", eval.toString(), ctx.clock);
        }
    }

    private void upsertConfig(Ctx ctx, String type, String json, LocalDateTime now) {
        jdbc.update("INSERT INTO store_configs (id, store_id, config_type, config_json, version, "
                        + "updated_by, created_at, updated_at) VALUES (?, ?, ?, ?, 0, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE config_json = VALUES(config_json), "
                        + "version = version + 1, updated_at = VALUES(updated_at)",
                UuidV7.nextString(), ctx.store.id(), type, json, ctx.store.ownerId(),
                ts(now), ts(now));
    }

    private void saveManifest(Ctx ctx) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("case_id", ctx.caseId);
        manifest.put("clock", OpsSupport.instant(ctx.clock));
        manifest.put("ref_map", ctx.refMap);
        manifest.put("fixture_category_ids", new ArrayList<>(ctx.categoryIds));
        manifest.put("fixture_user_ids", new ArrayList<>(ctx.userIds));
        try {
            upsertConfig(ctx, "EVAL_FIXTURE", mapper.writeValueAsString(manifest), ctx.clock);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "fixture manifest 序列化失败");
        }
    }

    // ------------------------------------------------------------------ identity / references

    private static String stableId(String storeId, String caseId, String type, String key) {
        String name = "shopops-eval|" + storeId + "|" + caseId + "|" + type + "|" + key;
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private void registerAll(Ctx ctx) {
        register(ctx, "category", list(ctx, "categories"));
        register(ctx, "user", list(ctx, "users", "consumers"));
        register(ctx, "member", list(ctx, "members"));
        register(ctx, "address", list(ctx, "addresses", "user_addresses"));
        register(ctx, "cart", list(ctx, "carts"));
        for (JsonNode product : list(ctx, "products")) {
            registerInline(ctx, "sku", product.get("skus"), keyOf(product, "product"));
        }
        register(ctx, "sku", list(ctx, "skus"));
        register(ctx, "policy", list(ctx, "inventory_policies"));
        register(ctx, "inventory", list(ctx, "inventory"));
        register(ctx, "product", list(ctx, "products"));
        register(ctx, "order", list(ctx, "orders"));
        for (JsonNode order : list(ctx, "orders")) {
            registerInline(ctx, "order_item", order.get("items"), keyOf(order, "order"));
        }
        register(ctx, "order_item", list(ctx, "order_items"));
        register(ctx, "payment", list(ctx, "payments"));
        register(ctx, "logistics", list(ctx, "logistics"));
        register(ctx, "approval", list(ctx, "approvals", "approval_requests"));
        register(ctx, "approval_event", list(ctx, "approval_events"));
        register(ctx, "purchase_order", list(ctx, "purchase_orders"));
        register(ctx, "audit", list(ctx, "audit_logs"));
        register(ctx, "refund", list(ctx, "refunds"));
        for (JsonNode refund : list(ctx, "refunds")) {
            registerInline(ctx, "refund_item", refund.get("items"), keyOf(refund, "refund"));
        }
        register(ctx, "refund_item", list(ctx, "refund_items"));
        for (JsonNode ticket : list(ctx, "support_tickets", "tickets")) {
            registerInline(ctx, "message", ticket.get("messages"), keyOf(ticket, "ticket"));
        }
        register(ctx, "ticket", list(ctx, "support_tickets", "tickets"));
        register(ctx, "message", list(ctx, "support_messages", "messages"));
        register(ctx, "anomaly", list(ctx, "anomaly_tickets", "anomalies"));
        register(ctx, "anomaly_action", list(ctx, "anomaly_actions"));
        for (JsonNode campaign : list(ctx, "ad_campaigns", "ads")) {
            registerInline(ctx, "ad_metric", campaign.get("metrics"), keyOf(campaign, "campaign"));
        }
        register(ctx, "campaign", list(ctx, "ad_campaigns", "ads"));
        register(ctx, "ad_metric", list(ctx, "ad_metrics"));
        register(ctx, "ad_finding", list(ctx, "ad_findings"));
        register(ctx, "coupon", list(ctx, "coupons"));
        register(ctx, "user_coupon", list(ctx, "user_coupons"));
        register(ctx, "flash", list(ctx, "flash_sale_activities", "flash_sales"));
        for (JsonNode activity : list(ctx, "flash_sale_activities", "flash_sales")) {
            registerInline(ctx, "flash_item", activity.get("items"), keyOf(activity, "activity"));
        }
    }

    private void register(Ctx ctx, String type, List<JsonNode> nodes) {
        int index = 0;
        for (JsonNode node : nodes) {
            if (ctx.nodeIds.containsKey(node)) {
                index++;
                continue;
            }
            String explicit = text(node, "key");
            String key = explicit != null && !explicit.isBlank() ? explicit.trim() : "auto_" + type + "_" + index;
            String id = text(node, "id") != null && OpsSupport.isUuid(text(node, "id"))
                    ? text(node, "id") : stableId(ctx.store.id(), ctx.caseId, type, key);
            if (explicit != null && !explicit.isBlank()) {
                if (ctx.usedKeys.contains(explicit)) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "fixture key 重复: " + explicit,
                            Map.of("field", "fixture." + explicit));
                }
                ctx.usedKeys.add(explicit);
                ctx.refMap.put(explicit, id);
            }
            ctx.nodeIds.put(node, id);
            index++;
        }
    }

    private void registerInline(Ctx ctx, String type, JsonNode array, String parentKey) {
        if (array == null || !array.isArray()) {
            return;
        }
        int index = 0;
        for (JsonNode node : array) {
            if (!node.isObject()) {
                throw invalid("fixture." + type, "数组元素必须为对象");
            }
            if (ctx.nodeIds.containsKey(node)) {
                index++;
                continue;
            }
            String explicit = text(node, "key");
            String key = explicit != null && !explicit.isBlank() ? explicit.trim()
                    : parentKey + ":" + type + ":" + index;
            String id = text(node, "id") != null && OpsSupport.isUuid(text(node, "id"))
                    ? text(node, "id") : stableId(ctx.store.id(), ctx.caseId, type, key);
            if (explicit != null && !explicit.isBlank()) {
                if (ctx.usedKeys.contains(explicit)) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "fixture key 重复: " + explicit,
                            Map.of("field", "fixture." + explicit));
                }
                ctx.usedKeys.add(explicit);
                ctx.refMap.put(explicit, id);
            }
            ctx.nodeIds.put(node, id);
            index++;
        }
    }

    // ------------------------------------------------------------------ entity writers

    private void insertCategories(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "categories")) {
            String id = idOf(ctx, node, "category", keyOf(node, "category") + ":" + index);
            String name = textOr(node, "name", "EVAL Category " + id.substring(0, 8));
            String parentId = null;
            JsonNode parent = node.get("parent_key");
            if (parent != null && !parent.isNull() && !parent.asText().isBlank()) {
                parentId = resolveRef(ctx, parent.asText(), "categories.parent_key");
            } else if (node.get("parent_id") != null && !node.get("parent_id").isNull()) {
                parentId = requireUuid(node.get("parent_id").asText(), "categories.parent_id");
            }
            String status = textOr(node, "status", "ACTIVE");
            int sortNo = intVal(node, "sort_no", index);
            jdbc.update("INSERT INTO categories (id, name, parent_id, status, sort_no, created_at, "
                            + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    id, name, parentId, status, sortNo, ts(ctx.clock), ts(ctx.clock));
            ctx.categoryIds.add(id);
            index++;
        }
    }

    private void insertUsers(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "users", "consumers")) {
            String id = idOf(ctx, node, "user", "user_" + index);
            String username = text(node, "username");
            if (username == null || username.isBlank()) {
                username = "eval_" + id.replace("-", "").substring(0, 20);
            }
            if (username.length() > 64) {
                throw invalid("users.username", "username 长度不能超过 64");
            }
            String nickname = textOr(node, "nickname", "EVAL User " + index);
            String status = textOr(node, "status", "ACTIVE");
            if (!Set.of("ACTIVE", "DISABLED", "LOCKED").contains(status)) {
                throw invalid("users.status", "status 不合法");
            }
            jdbc.update("DELETE FROM users WHERE id = ?", id);
            jdbc.update("INSERT INTO users (id, username, password_hash, nickname, status, platform_role, "
                            + "created_at, updated_at) VALUES (?, ?, '!eval-locked', ?, ?, 'NONE', ?, ?)",
                    id, username, nickname, status, ts(ctx.clock), ts(ctx.clock));
            ctx.userIds.add(id);
            index++;
        }
    }

    private void insertMembers(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "members")) {
            String userId = resolveOptionalRef(ctx, node, "user_key", "user_id");
            if (userId == null) {
                throw invalid("members.user_key", "member 需要 user_key 或 user_id");
            }
            String role = textOr(node, "role", "OPS").trim().toUpperCase();
            if (!Set.of("STORE_ADMIN", "OPS", "CS", "APPROVER").contains(role)) {
                throw invalid("members.role", "role 不合法");
            }
            String status = textOr(node, "status", "ACTIVE").trim().toUpperCase();
            String id = idOf(ctx, node, "member", "member_" + index);
            jdbc.update("INSERT INTO store_members (id, store_id, user_id, role, status, created_at, "
                            + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE "
                            + "role = VALUES(role), status = VALUES(status), updated_at = VALUES(updated_at)",
                    id, ctx.store.id(), userId, role, status, ts(ctx.clock), ts(ctx.clock));
            index++;
        }
    }

    private void insertProductsAndSkus(Ctx ctx) {
        Map<String, List<JsonNode>> skuByProduct = new LinkedHashMap<>();
        for (JsonNode sku : list(ctx, "skus")) {
            String productId = resolveOptionalRef(ctx, sku, "product_key", "product_id");
            if (productId == null) {
                throw invalid("skus.product_key", "sku 需要 product_key 或 product_id");
            }
            skuByProduct.computeIfAbsent(productId, ignored -> new ArrayList<>()).add(sku);
        }
        List<JsonNode> products = list(ctx, "products");
        Set<String> usedSpu = new HashSet<>();
        int productIndex = 0;
        String defaultCategoryId = null;
        for (JsonNode product : products) {
            String productKey = keyOf(product, "product_" + productIndex);
            String productId = idOf(ctx, product, "product", productKey);
            String categoryId = resolveOptionalRef(ctx, product, "category_key", "category_id");
            if (categoryId == null) {
                if (defaultCategoryId == null) {
                    defaultCategoryId = stableId(ctx.store.id(), ctx.caseId, "category", "__default__");
                    deleteCategoryIfExists(defaultCategoryId);
                    jdbc.update("INSERT INTO categories (id, name, parent_id, status, sort_no, created_at, "
                                    + "updated_at) VALUES (?, '评测默认分类', NULL, 'ACTIVE', 0, ?, ?)",
                            defaultCategoryId, ts(ctx.clock), ts(ctx.clock));
                    ctx.categoryIds.add(defaultCategoryId);
                }
                categoryId = defaultCategoryId;
            }
            String spu = text(product, "spu_code");
            if (spu == null || spu.isBlank()) {
                spu = "EVAL-" + productId.substring(0, 8);
            }
            if (spu.length() > 64 || !usedSpu.add(spu)) {
                throw invalid("products.spu_code", "spu_code 非法或重复");
            }
            String title = textOr(product, "title", "EVAL Product " + productKey);
            String brand = text(product, "brand");
            String description = text(product, "description");
            String status = textOr(product, "status", "ONLINE").trim().toUpperCase();
            if (!Set.of("DRAFT", "PENDING_REVIEW", "APPROVED", "REJECTED", "PUBLISHING",
                    "ONLINE", "PUBLISH_FAILED", "OFFLINE", "DELETED").contains(status)) {
                throw invalid("products.status", "status 不合法: " + status);
            }
            int versionNo = intVal(product, "current_version_no", 1);
            if (versionNo < 1) {
                throw invalid("products.current_version_no", "必须 >= 1");
            }
            String compliance = textOr(product, "compliance_status", "PASS");
            String risk = text(product, "risk_level");
            long version = longVal(product, "version", 0L);
            String sellingJson = jsonText(product.has("selling_points") ? product.get("selling_points")
                    : product.get("selling_points_json"), "[]");
            String imagesJson = jsonText(product.has("images") ? product.get("images")
                    : product.get("images_json"), "[]");
            jdbc.update("DELETE FROM products WHERE id = ?", productId);
            jdbc.update("INSERT INTO products (id, store_id, spu_code, category_id, title, brand, "
                            + "description, selling_points_json, images_json, status, current_version_no, "
                            + "compliance_status, risk_level, created_by, updated_by, version, created_at, "
                            + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    productId, ctx.store.id(), spu, categoryId, title, brand, description,
                    sellingJson, imagesJson, status, versionNo, compliance, risk,
                    ctx.store.ownerId(), ctx.store.ownerId(), version, ts(ctx.clock), ts(ctx.clock));

            List<JsonNode> allSkus = new ArrayList<>();
            if (product.has("skus") && product.get("skus").isArray()) {
                for (JsonNode sku : product.get("skus")) {
                    if (!sku.isObject()) {
                        throw invalid("products.skus", "sku 必须为对象");
                    }
                    allSkus.add(sku);
                }
            }
            allSkus.addAll(skuByProduct.getOrDefault(productId, List.of()));
            ArrayNode snapshotSkus = mapper.createArrayNode();
            Set<String> usedSkuCodes = new HashSet<>();
            if (allSkus.isEmpty()) {
                String skuId = stableId(ctx.store.id(), ctx.caseId, "sku", productKey + ":default");
                String skuCode = spu + "-S1";
                long price = longVal(product, "price_cents", 1000L);
                long cost = longVal(product, "cost_cents", 400L);
                String specJson = "{\"spec_name\":\"默认\",\"spec_value\":\"默认\"}";
                insertSku(ctx, productId, skuId, skuCode, specJson, price, cost, "ACTIVE", 0L);
                ctx.skuInfo.put(skuId, new SkuInfo(skuId, productId, spu, skuCode, specJson));
                snapshotSkus.add(skuSnapshot(skuId, skuCode, specJson, price, cost, true));
                usedSkuCodes.add(skuCode);
            } else {
                int skuIndex = 0;
                for (JsonNode sku : allSkus) {
                    String skuId = idOf(ctx, sku, "sku", productKey + ":sku:" + skuIndex);
                    String skuCode = text(sku, "sku_code");
                    if (skuCode == null || skuCode.isBlank()) {
                        skuCode = spu + "-S" + (skuIndex + 1);
                    }
                    if (skuCode.length() > 64 || !usedSkuCodes.add(skuCode)) {
                        throw invalid("skus.sku_code", "sku_code 非法或重复: " + skuCode);
                    }
                    String specJson = jsonText(sku.has("spec") ? sku.get("spec")
                            : sku.get("spec_json"), null);
                    long price = longVal(sku, "price_cents", longVal(product, "price_cents", 1000L));
                    long cost = longVal(sku, "cost_cents", longVal(product, "cost_cents", 400L));
                    String skuStatus = skuStatus(sku);
                    long skuVersion = longVal(sku, "version", 0L);
                    insertSku(ctx, productId, skuId, skuCode, specJson, price, cost, skuStatus,
                            skuVersion);
                    ctx.skuInfo.put(skuId, new SkuInfo(skuId, productId, spu, skuCode, specJson));
                    snapshotSkus.add(skuSnapshot(skuId, skuCode, specJson, price, cost,
                            "ACTIVE".equals(skuStatus)));
                    skuIndex++;
                }
            }
            ObjectNode snapshot = mapper.createObjectNode();
            snapshot.put("spu_code", spu);
            snapshot.put("category_id", categoryId);
            snapshot.put("title", title);
            snapshot.put("brand", brand);
            snapshot.put("description", description);
            snapshot.set("selling_points", parseJsonOr(sellingJson, "[]"));
            snapshot.set("images", parseJsonOr(imagesJson, "[]"));
            snapshot.set("skus", snapshotSkus);
            jdbc.update("DELETE FROM product_versions WHERE product_id = ?", productId);
            jdbc.update("INSERT INTO product_versions (id, store_id, product_id, version_no, "
                            + "snapshot_json, compliance_json, operator_id, source, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, NULL, ?, 'EVAL_FIXTURE', ?, ?)",
                    stableId(ctx.store.id(), ctx.caseId, "product_version", productKey + ":v1"),
                    ctx.store.id(), productId, versionNo, snapshot.toString(), ctx.store.ownerId(),
                    ts(ctx.clock), ts(ctx.clock));
            productIndex++;
        }
    }

    private void insertSku(Ctx ctx, String productId, String skuId, String skuCode, String specJson,
                           long price, long cost, String status, long version) {
        if (price < 0 || cost < 0) {
            throw invalid("skus", "price_cents/cost_cents 不能为负");
        }
        jdbc.update("DELETE FROM product_skus WHERE id = ?", skuId);
        jdbc.update("INSERT INTO product_skus (id, store_id, product_id, sku_code, spec_json, "
                        + "price_cents, cost_cents, status, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                skuId, ctx.store.id(), productId, skuCode, specJson, price, cost, status, version,
                ts(ctx.clock), ts(ctx.clock));
    }

    private ObjectNode skuSnapshot(String id, String skuCode, String specJson, long price, long cost,
                                   boolean active) {
        ObjectNode node = mapper.createObjectNode();
        node.put("id", id);
        node.put("sku_code", skuCode);
        if (specJson == null) {
            node.putNull("spec");
        } else {
            node.set("spec", parseJsonOr(specJson, "null"));
        }
        node.put("price_cents", price);
        node.put("cost_cents", cost);
        node.put("active", active);
        return node;
    }

    private void insertInventoryPolicies(Ctx ctx) {
        List<JsonNode> policies = new ArrayList<>(list(ctx, "inventory_policies"));
        for (JsonNode node : list(ctx, "policies")) {
            if (node.has("sku_key") || node.has("sku_id")) {
                policies.add(node);
            }
        }
        int index = 0;
        for (JsonNode node : policies) {
            String skuId = resolveSkuRef(ctx, node);
            String id = idOf(ctx, node, "policy", "policy:" + skuId + ":" + index);
            jdbc.update("DELETE FROM inventory_policies WHERE store_id = ? AND sku_id = ?",
                    ctx.store.id(), skuId);
            jdbc.update("INSERT INTO inventory_policies (id, store_id, sku_id, safety_stock, "
                            + "lead_time_days, safety_cover_days, near_stockout_days, slow_moving_days, "
                            + "slow_moving_min_available, version, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)",
                    id, ctx.store.id(), skuId,
                    intVal(node, "safety_stock", 10),
                    intVal(node, "lead_time_days", 3),
                    intVal(node, "safety_cover_days", 2),
                    intVal(node, "near_stockout_days", 3),
                    intVal(node, "slow_moving_days", 30),
                    intVal(node, "slow_moving_min_available", 10),
                    ts(ctx.clock), ts(ctx.clock));
            index++;
        }
    }

    private void insertInventory(Ctx ctx) {
        Set<String> writtenSkus = new HashSet<>();
        int index = 0;
        for (JsonNode node : list(ctx, "inventory")) {
            String skuId = resolveSkuRef(ctx, node);
            if (!writtenSkus.add(skuId)) {
                throw invalid("fixture.inventory", "同一 SKU 重复声明库存: " + skuId);
            }
            long onHand = longVal(node, "on_hand", 0L);
            long reserved = longVal(node, "reserved", 0L);
            long locked = longVal(node, "locked", 0L);
            if (onHand < 0 || reserved < 0 || locked < 0 || onHand - reserved - locked < 0) {
                throw invalid("fixture.inventory", "库存数量违反非负/可用约束");
            }
            String inventoryId = idOf(ctx, node, "inventory", "inventory:" + index);
            insertInventoryRow(ctx, skuId, inventoryId, onHand, reserved, locked,
                    longVal(node, "version", 0L));
            index++;
        }
        for (String skuId : ctx.skuInfo.keySet()) {
            if (writtenSkus.contains(skuId)) {
                continue;
            }
            insertInventoryRow(ctx, skuId, stableId(ctx.store.id(), ctx.caseId, "inventory", skuId),
                    0L, 0L, 0L, 0L);
        }
    }

    private void insertInventoryRow(Ctx ctx, String skuId, String id, long onHand, long reserved,
                                    long locked, long version) {
        jdbc.update("DELETE FROM inventory WHERE sku_id = ? OR id = ?", skuId, id);
        jdbc.update("INSERT INTO inventory (id, store_id, sku_id, on_hand, reserved, locked, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, ctx.store.id(), skuId, onHand, reserved, locked, version,
                ts(ctx.clock), ts(ctx.clock));
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("on_hand", 0L);
        before.put("reserved", 0L);
        before.put("locked", 0L);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("on_hand", onHand);
        after.put("reserved", reserved);
        after.put("locked", locked);
        String traceId = TraceContextHolder.current().map(TraceContext::traceId)
                .filter(idValue -> idValue.length() <= 64).orElse(null);
        jdbc.update("INSERT INTO inventory_logs (id, store_id, sku_id, change_type, delta_on_hand, "
                        + "delta_reserved, delta_locked, before_json, after_json, biz_type, biz_id, "
                        + "operator_id, source, trace_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'EVAL_FIXTURE_INIT', ?, ?, ?, ?, ?, 'EVAL_FIXTURE', ?, ?, "
                        + "'EVAL_FIXTURE', ?, ?, ?)",
                UuidV7.nextString(), ctx.store.id(), skuId, onHand, reserved, locked,
                json(before), json(after), ctx.store.id(), ctx.store.ownerId(), traceId,
                ts(ctx.clock), ts(ctx.clock));
    }

    private void insertAddresses(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "addresses", "user_addresses")) {
            String id = idOf(ctx, node, "address", "address_" + index);
            String userId = resolveOptionalRef(ctx, node, "user_key", "user_id");
            if (userId == null) {
                userId = ctx.store.ownerId();
            }
            jdbc.update("DELETE FROM user_addresses WHERE id = ?", id);
            jdbc.update("INSERT INTO user_addresses (id, user_id, recipient, phone, province, city, "
                            + "district, detail, is_default, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, userId, textOr(node, "recipient", "评测收货人"),
                    textOr(node, "phone", "13800000000"), textOr(node, "province", "测试省"),
                    textOr(node, "city", "测试市"), text(node, "district"),
                    textOr(node, "detail", "评测测试地址"), boolVal(node, "is_default", true),
                    ts(ctx.clock), ts(ctx.clock));
            index++;
        }
    }

    private void insertCarts(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "carts")) {
            String userId = resolveOptionalRef(ctx, node, "user_key", "user_id");
            if (userId == null) {
                throw invalid("carts.user_key", "cart 需要 user_key 或 user_id");
            }
            String cartId = idOf(ctx, node, "cart", "cart_" + index);
            jdbc.update("DELETE FROM carts WHERE store_id = ? AND user_id = ?", ctx.store.id(), userId);
            jdbc.update("DELETE FROM carts WHERE id = ?", cartId);
            jdbc.update("INSERT INTO carts (id, store_id, user_id, created_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?)", cartId, ctx.store.id(), userId, ts(ctx.clock), ts(ctx.clock));
            int itemIndex = 0;
            JsonNode items = node.get("items");
            if (items != null && items.isArray()) {
                for (JsonNode item : items) {
                    if (!item.isObject()) {
                        throw invalid("carts.items", "cart item 必须为对象");
                    }
                    String skuId = resolveSkuRef(ctx, item);
                    int quantity = intVal(item, "quantity", 1);
                    if (quantity <= 0) {
                        throw invalid("carts.items.quantity", "quantity 必须 > 0");
                    }
                    String itemId = stableId(ctx.store.id(), ctx.caseId, "cart_item",
                            cartId + ":" + itemIndex);
                    jdbc.update("INSERT INTO cart_items (id, cart_id, store_id, sku_id, quantity, "
                                    + "selected, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                            itemId, cartId, ctx.store.id(), skuId, quantity,
                            boolVal(item, "selected", true), ts(ctx.clock), ts(ctx.clock));
                    itemIndex++;
                }
            }
            index++;
        }
    }

    private void insertOrdersAndItems(Ctx ctx) {
        List<JsonNode> orderNodes = list(ctx, "orders");
        Map<String, JsonNode> orderById = new LinkedHashMap<>();
        Map<String, List<JsonNode>> itemsByOrder = new LinkedHashMap<>();
        for (JsonNode order : orderNodes) {
            String orderId = idOf(ctx, order, "order", keyOf(order, "order"));
            orderById.put(orderId, order);
            if (order.has("items") && order.get("items").isArray()) {
                for (JsonNode item : order.get("items")) {
                    if (!item.isObject()) {
                        throw invalid("orders.items", "order item 必须为对象");
                    }
                    itemsByOrder.computeIfAbsent(orderId, ignored -> new ArrayList<>()).add(item);
                }
            }
        }
        for (JsonNode item : list(ctx, "order_items")) {
            String orderId = resolveOptionalRef(ctx, item, "order_key", "order_id");
            if (orderId == null || !orderById.containsKey(orderId)) {
                throw invalid("order_items.order_key", "order_key 未指向已声明的订单");
            }
            itemsByOrder.computeIfAbsent(orderId, ignored -> new ArrayList<>()).add(item);
        }
        int orderIndex = 0;
        for (JsonNode order : orderNodes) {
            String orderKey = keyOf(order, "order_" + orderIndex);
            String orderId = idOf(ctx, order, "order", orderKey);
            String userId = resolveOptionalRef(ctx, order, "user_key", "user_id");
            if (userId == null) {
                userId = ctx.store.ownerId();
            }
            String status = textOr(order, "status", "PAID").trim().toUpperCase();
            if (!Set.of("PENDING_PAYMENT", "PAID", "SHIPPED", "DELIVERED", "COMPLETED", "CANCELLED")
                    .contains(status)) {
                throw invalid("orders.status", "status 不合法: " + status);
            }
            String orderSource = textOr(order, "order_source", "NORMAL").trim().toUpperCase();
            if (!Set.of("NORMAL", "FLASH_SALE").contains(orderSource)) {
                throw invalid("orders.order_source", "order_source 不合法");
            }
            String riskLevel = textOr(order, "risk_level", "NONE").trim().toUpperCase();
            if (!Set.of("NONE", "LOW", "MEDIUM", "HIGH").contains(riskLevel)) {
                throw invalid("orders.risk_level", "risk_level 不合法");
            }
            LocalDateTime createdAt = timeOr(order, ctx.clock, "created_at", "order_time");
            LocalDateTime paidAt = timeOr(order, "paid_at", null);
            if (paidAt == null && Set.of("PAID", "SHIPPED", "DELIVERED", "COMPLETED").contains(status)) {
                paidAt = ctx.clock;
            }
            LocalDateTime shippedAt = timeOr(order, "shipped_at", null);
            if (shippedAt == null && Set.of("SHIPPED", "DELIVERED", "COMPLETED").contains(status)) {
                shippedAt = ctx.clock;
            }
            LocalDateTime deliveredAt = timeOr(order, "delivered_at", null);
            if (deliveredAt == null && Set.of("DELIVERED", "COMPLETED").contains(status)) {
                deliveredAt = ctx.clock;
            }
            LocalDateTime completedAt = timeOr(order, "completed_at", null);
            if (completedAt == null && "COMPLETED".equals(status)) {
                completedAt = ctx.clock;
            }
            LocalDateTime cancelledAt = timeOr(order, "cancelled_at", null);
            if (cancelledAt == null && "CANCELLED".equals(status)) {
                cancelledAt = ctx.clock;
            }
            LocalDateTime deadline = timeOr(order, "payment_deadline_at", ctx.clock.plusMinutes(30));
            String addressJson = order.has("shipping_address")
                    ? jsonText(order.get("shipping_address"), "{}")
                    : order.has("shipping_address_json")
                    ? jsonText(order.get("shipping_address_json"), "{}")
                    : "{\"recipient\":\"评测收货人\",\"phone\":\"13800000000\","
                    + "\"province\":\"测试省\",\"city\":\"测试市\",\"district\":\"测试区\",\"detail\":\"评测测试地址\"}";

            List<JsonNode> itemNodes = itemsByOrder.getOrDefault(orderId, List.of());
            List<OrderItemData> itemData = new ArrayList<>();
            long itemTotal = 0L;
            int itemIndex = 0;
            Set<String> usedItemKeys = new HashSet<>();
            for (JsonNode item : itemNodes) {
                String itemKey = keyOf(item, "item_" + itemIndex);
                if (!usedItemKeys.add(itemKey)) {
                    throw invalid("order_items.key", "order item key 重复: " + itemKey);
                }
                String itemId = idOf(ctx, item, "order_item", orderKey + ":" + itemKey);
                String skuId = resolveOptionalRef(ctx, item, "sku_key", "sku_id");
                SkuInfo skuInfo = skuId == null ? null : ctx.skuInfo.get(skuId);
                if (skuId == null) {
                    skuId = stableId(ctx.store.id(), ctx.caseId, "synthetic_sku", orderKey + ":" + itemKey);
                }
                String productId = resolveOptionalRef(ctx, item, "product_key", "product_id");
                if (productId == null && skuInfo != null) {
                    productId = skuInfo.productId();
                }
                if (productId == null) {
                    productId = stableId(ctx.store.id(), ctx.caseId, "synthetic_product",
                            orderKey + ":" + itemKey);
                }
                long unitPrice = longVal(item, "unit_price_cents", 1000L);
                int quantity = intVal(item, "quantity", 1);
                if (unitPrice < 0 || quantity <= 0) {
                    throw invalid("order_items", "unit_price_cents/quantity 非法");
                }
                long line = longVal(item, "line_amount_cents", unitPrice * quantity);
                long discountShare = longVal(item, "discount_share_cents", 0L);
                long paidAmount = longVal(item, "paid_amount_cents", line - discountShare);
                if (line < 0 || discountShare < 0 || paidAmount < 0 || paidAmount != line - discountShare) {
                    throw invalid("order_items", "金额不满足 paid=line-discount 约束");
                }
                String title = textOr(item, "title", skuInfo == null ? "EVAL Item" : skuInfo.skuCode());
                String specJson = item.has("spec") ? jsonText(item.get("spec"), null)
                        : item.has("spec_snapshot_json") ? jsonText(item.get("spec_snapshot_json"), null)
                        : skuInfo == null ? null : skuInfo.specJson();
                String activityId = optionalUuidText(item, "activity_id");
                String flashRecordId = optionalUuidText(item, "flash_sale_record_id");
                itemData.add(new OrderItemData(itemId, orderId, productId, skuId, title, specJson,
                        unitPrice, quantity, line, discountShare, paidAmount, activityId, flashRecordId));
                itemTotal += line;
                itemIndex++;
            }
            long discount = longVal(order, "discount_cents", 0L);
            long freight = longVal(order, "freight_cents", 0L);
            long total = longVal(order, "total_item_cents", itemTotal);
            long payable = longVal(order, "payable_cents", total - discount + freight);
            long refunded = longVal(order, "refunded_cents", 0L);
            long couponDiscount = longVal(order, "coupon_discount_cents", 0L);
            if (total < 0 || discount < 0 || freight < 0 || payable < 0 || refunded < 0
                    || couponDiscount < 0) {
                throw invalid("orders", "金额不能为负");
            }
            String couponId = resolveOptionalRef(ctx, order, "coupon_key", "coupon_id");
            jdbc.update("DELETE FROM orders WHERE id = ?", orderId);
            jdbc.update("INSERT INTO orders (id, store_id, user_id, order_source, status, risk_level, "
                            + "total_item_cents, discount_cents, freight_cents, payable_cents, "
                            + "refunded_cents, coupon_id, coupon_discount_cents, shipping_address_json, "
                            + "payment_deadline_at, paid_at, shipped_at, delivered_at, completed_at, "
                            + "cancelled_at, cancel_reason, version, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    orderId, ctx.store.id(), userId, orderSource, status, riskLevel, total, discount,
                    freight, payable, refunded, couponId, couponDiscount, addressJson,
                    ts(deadline), tsNullable(paidAt), tsNullable(shippedAt), tsNullable(deliveredAt),
                    tsNullable(completedAt), tsNullable(cancelledAt), text(order, "cancel_reason"),
                    longVal(order, "version", 0L), ts(createdAt), ts(createdAt));
            for (OrderItemData d : itemData) {
                jdbc.update("INSERT INTO order_items (id, order_id, store_id, product_id, sku_id, "
                                + "title_snapshot, spec_snapshot_json, unit_price_cents, quantity, "
                                + "line_amount_cents, discount_share_cents, paid_amount_cents, activity_id, "
                                + "flash_sale_record_id, created_at, updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        d.id, d.orderId, ctx.store.id(), d.productId, d.skuId, d.title, d.specJson,
                        d.unitPrice, d.quantity, d.line, d.discountShare, d.paidAmount, d.activityId,
                        d.flashRecordId, ts(createdAt), ts(createdAt));
            }
            ctx.orders.put(orderId, new OrderData(orderId, userId, status, payable, paidAt,
                    shippedAt, deliveredAt, orderSource));
            orderIndex++;
        }
    }

    private void insertPaymentsAndLogistics(Ctx ctx) {
        Set<String> explicitPaymentOrders = new HashSet<>();
        int pIndex = 0;
        for (JsonNode node : list(ctx, "payments")) {
            String orderId = resolveOptionalRef(ctx, node, "order_key", "order_id");
            OrderData order = requireOrder(ctx, orderId, "payments");
            explicitPaymentOrders.add(order.id);
            String userId = resolveOptionalRef(ctx, node, "user_key", "user_id");
            if (userId == null) {
                userId = order.userId;
            }
            String status = textOr(node, "status", "SUCCEEDED").trim().toUpperCase();
            if (!Set.of("PENDING", "SUCCEEDED", "FAILED", "TIMEOUT", "CANCELLED").contains(status)) {
                throw invalid("payments.status", "status 不合法");
            }
            long amount = longVal(node, "amount_cents", order.payableCents);
            LocalDateTime paidAt = timeOr(node, "paid_at", "SUCCEEDED".equals(status) ? ctx.clock : null);
            String id = idOf(ctx, node, "payment", "payment_" + pIndex);
            jdbc.update("DELETE FROM payments WHERE order_id = ? OR id = ?", order.id, id);
            jdbc.update("INSERT INTO payments (id, order_id, store_id, user_id, amount_cents, attempt_no, "
                            + "status, channel, external_payment_no, callback_id, idempotency_key, paid_at, "
                            + "version, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, order.id, ctx.store.id(), userId, amount,
                    intVal(node, "attempt_no", 1), status, textOr(node, "channel", "MOCK"),
                    text(node, "external_payment_no"), text(node, "callback_id"),
                    text(node, "idempotency_key"), tsNullable(paidAt),
                    longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
            pIndex++;
        }
        for (OrderData order : ctx.orders.values()) {
            if (explicitPaymentOrders.contains(order.id)) {
                continue;
            }
            if (!Set.of("PAID", "SHIPPED", "DELIVERED", "COMPLETED").contains(order.status)) {
                continue;
            }
            String paymentId = stableId(ctx.store.id(), ctx.caseId, "payment", "auto:" + order.id);
            LocalDateTime paid = order.paidAt == null ? ctx.clock : order.paidAt;
            jdbc.update("INSERT INTO payments (id, order_id, store_id, user_id, amount_cents, attempt_no, "
                            + "status, channel, external_payment_no, paid_at, version, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, 1, 'SUCCEEDED', 'MOCK', ?, ?, 0, ?, ?)",
                    paymentId, order.id, ctx.store.id(), order.userId, order.payableCents,
                    "EVALPAY-" + order.id, ts(paid), ts(paid), ts(paid));
        }

        Set<String> explicitLogisticsOrders = new HashSet<>();
        int lIndex = 0;
        for (JsonNode node : list(ctx, "logistics")) {
            String orderId = resolveOptionalRef(ctx, node, "order_key", "order_id");
            OrderData order = requireOrder(ctx, orderId, "logistics");
            explicitLogisticsOrders.add(order.id);
            String shipmentType = textOr(node, "shipment_type", "ORIGINAL").trim().toUpperCase();
            if (!Set.of("ORIGINAL", "RESHIP").contains(shipmentType)) {
                throw invalid("logistics.shipment_type", "shipment_type 不合法");
            }
            String status = textOr(node, "status", "CREATED").trim().toUpperCase();
            if (!Set.of("CREATED", "PICKED_UP", "IN_TRANSIT", "OUT_FOR_DELIVERY", "DELIVERED",
                    "STALLED", "EXCEPTION").contains(status)) {
                throw invalid("logistics.status", "status 不合法");
            }
            String id = idOf(ctx, node, "logistics", "logistics_" + lIndex);
            String reshipmentId = resolveOptionalRef(ctx, node, "reshipment_key", "reshipment_id");
            String tracking = textOr(node, "tracking_no", "EVALTRK-" + id);
            if (tracking.length() > 128) {
                throw invalid("logistics.tracking_no", "tracking_no 过长");
            }
            LocalDateTime shippedAt = timeOr(node, "shipped_at", null);
            LocalDateTime deliveredAt = timeOr(node, "delivered_at", null);
            jdbc.update("DELETE FROM logistics WHERE id = ? OR tracking_no = ?", id, tracking);
            jdbc.update("INSERT INTO logistics (id, store_id, order_id, shipment_type, reshipment_id, "
                            + "tracking_no, carrier, status, shipped_at, delivered_at, version, created_at, "
                            + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ctx.store.id(), order.id, shipmentType, reshipmentId, tracking,
                    textOr(node, "carrier", "MOCK"), status, tsNullable(shippedAt),
                    tsNullable(deliveredAt), longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
            JsonNode events = node.get("events");
            if (events != null && events.isArray()) {
                int eIndex = 0;
                for (JsonNode event : events) {
                    if (!event.isObject()) {
                        throw invalid("logistics.events", "event 必须为对象");
                    }
                    String eventCode = textOr(event, "event_code", "CREATED");
                    LocalDateTime eventTime = timeOr(event, "event_time", ctx.clock);
                    String external = textOr(event, "external_event_id",
                            "eval:logistics:" + id + ":" + eIndex);
                    jdbc.update("DELETE FROM logistics_events WHERE external_event_id = ?", external);
                    jdbc.update("INSERT INTO logistics_events (id, store_id, logistics_id, event_code, "
                                    + "description, event_time, external_event_id, created_at, updated_at) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            stableId(ctx.store.id(), ctx.caseId, "logistics_event",
                                    id + ":" + eIndex), ctx.store.id(), id, eventCode,
                            text(event, "description"), ts(eventTime), external, ts(ctx.clock), ts(ctx.clock));
                    eIndex++;
                }
            }
            lIndex++;
        }
        for (OrderData order : ctx.orders.values()) {
            if (explicitLogisticsOrders.contains(order.id)
                    || !Set.of("SHIPPED", "DELIVERED", "COMPLETED").contains(order.status)) {
                continue;
            }
            String logisticsId = stableId(ctx.store.id(), ctx.caseId, "logistics", "auto:" + order.id);
            String tracking = "EVALTRK-" + order.id;
            String status = "DELIVERED".equals(order.status) || "COMPLETED".equals(order.status)
                    ? "DELIVERED" : "IN_TRANSIT";
            LocalDateTime shipped = order.shippedAt == null ? ctx.clock : order.shippedAt;
            LocalDateTime delivered = order.deliveredAt;
            jdbc.update("DELETE FROM logistics WHERE id = ? OR tracking_no = ?", logisticsId, tracking);
            jdbc.update("INSERT INTO logistics (id, store_id, order_id, shipment_type, tracking_no, "
                            + "carrier, status, shipped_at, delivered_at, version, created_at, updated_at) "
                            + "VALUES (?, ?, ?, 'ORIGINAL', ?, 'MOCK', ?, ?, ?, 0, ?, ?)",
                    logisticsId, ctx.store.id(), order.id, tracking, status, ts(shipped),
                    tsNullable(delivered), ts(shipped), ts(shipped));
            String external = "eval:logistics:" + logisticsId;
            jdbc.update("DELETE FROM logistics_events WHERE external_event_id = ?", external);
            jdbc.update("INSERT INTO logistics_events (id, store_id, logistics_id, event_code, description, "
                            + "event_time, external_event_id, created_at, updated_at) "
                            + "VALUES (?, ?, ?, 'SHIPPED', 'EVAL fixture shipment', ?, ?, ?, ?)",
                    stableId(ctx.store.id(), ctx.caseId, "logistics_event", logisticsId),
                    ctx.store.id(), logisticsId, ts(shipped), external, ts(shipped), ts(shipped));
        }
    }

    private void insertApprovals(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "approvals", "approval_requests")) {
            String id = idOf(ctx, node, "approval", "approval_" + index);
            insertApprovalRow(ctx, node, id, "approval_" + index);
            index++;
        }
        int eIndex = 0;
        for (JsonNode node : list(ctx, "approval_events")) {
            String approvalId = resolveOptionalRef(ctx, node, "approval_key", "approval_id");
            if (approvalId == null) {
                throw invalid("approval_events.approval_key", "approval_key/approval_id 必填");
            }
            String id = idOf(ctx, node, "approval_event", "approval_event_" + eIndex);
            String actorId = resolveOptionalRef(ctx, node, "actor_key", "actor_id");
            jdbc.update("INSERT INTO approval_events (id, store_id, approval_id, event_type, actor_id, "
                            + "comment, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ctx.store.id(), approvalId,
                    textOr(node, "event_type", "CREATED"), actorId,
                    text(node, "comment"), ts(ctx.clock), ts(ctx.clock));
            eIndex++;
        }
    }

    private void insertApprovalRow(Ctx ctx, JsonNode node, String id, String fallbackKey) {
        String mode = textOr(node, "approval_mode", "APPROVAL").trim().toUpperCase();
        if (!Set.of("APPROVAL", "CONFIRMATION").contains(mode)) {
            throw invalid("approvals.approval_mode", "approval_mode 不合法");
        }
        String actionType = textOr(node, "action_type", "EVAL_ACTION").trim();
        String bizType = textOr(node, "biz_type", "order").trim();
        String bizId = resolveOptionalRef(ctx, node, "biz_key", "biz_id");
        JsonNode params = node.has("params") ? node.get("params")
                : node.has("params_json") ? node.get("params_json") : mapper.createObjectNode();
        if (!params.isObject()) {
            throw invalid("approvals.params", "params 必须为对象");
        }
        String paramsJson = jsonText(params, "{}");
        String paramsHash = hashParams(params);
        String requestKey = text(node, "request_key");
        if (requestKey == null || requestKey.isBlank()) {
            requestKey = "eval:" + ctx.store.id() + ":" + id;
        }
        if (requestKey.length() > 128) {
            throw invalid("approvals.request_key", "request_key 过长");
        }
        String status = textOr(node, "status", "PENDING").trim().toUpperCase();
        if (!Set.of("PENDING", "APPROVED", "REJECTED", "REVISION_REQUESTED", "CANCELLED",
                "EXPIRED", "EXECUTED", "EXECUTION_FAILED").contains(status)) {
            throw invalid("approvals.status", "status 不合法");
        }
        String requester = resolveOptionalRef(ctx, node, "requester_user_key", "requester_user_id");
        if (requester == null) {
            requester = ctx.store.ownerId();
        }
        String decidedBy = resolveOptionalRef(ctx, node, "decided_by_key", "decided_by");
        LocalDateTime expiresAt = timeOr(node, "expires_at", ctx.clock.plusHours(24));
        LocalDateTime decidedAt = timeOr(node, "decided_at", null);
        if (decidedAt == null && !"PENDING".equals(status)) {
            decidedAt = ctx.clock;
        }
        LocalDateTime executedAt = timeOr(node, "executed_at", "EXECUTED".equals(status) ? ctx.clock : null);
        LocalDateTime consumedAt = timeOr(node, "consumed_at", "EXECUTED".equals(status) ? executedAt : null);
        if ("EXECUTED".equals(status) && executedAt == null) {
            executedAt = ctx.clock;
        }
        if ("EXECUTED".equals(status) && consumedAt == null) {
            consumedAt = executedAt;
        }
        if (!"EXECUTED".equals(status) && consumedAt != null) {
            throw invalid("approvals.consumed_at", "consumed_at 仅允许 EXECUTED");
        }
        String agentRunId = text(node, "agent_run_id");
        if (agentRunId != null && !OpsSpan.isUuid(agentRunId)) {
            throw invalid("approvals.agent_run_id", "agent_run_id 必须为 UUID");
        }
        String summary = text(node, "summary");
        String evidenceJson = jsonText(node.has("evidence") ? node.get("evidence")
                : node.get("evidence_json"), null);
        String resultJson = jsonText(node.has("execution_result") ? node.get("execution_result")
                : node.get("execution_result_json"), null);
        jdbc.update("DELETE FROM approval_requests WHERE id = ? OR request_key = ?", id, requestKey);
        jdbc.update("INSERT INTO approval_requests (id, store_id, approval_mode, action_type, biz_type, "
                        + "biz_id, expected_biz_version, params_json, params_hash, request_key, risk_level, "
                        + "summary, evidence_json, requester_user_id, agent_run_id, checkpoint_id, status, "
                        + "expires_at, decided_by, decided_at, decision_comment, execution_attempts, "
                        + "execution_error_type, execution_error_message, execution_result_json, "
                        + "executed_at, consumed_at, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                        + "?, ?, ?, ?, ?, ?)",
                id, ctx.store.id(), mode, actionType, bizType, bizId,
                nullableLong(node, "expected_biz_version"), paramsJson, paramsHash, requestKey,
                textOr(node, "risk_level", "APPROVAL".equals(mode) ? "HIGH" : "MEDIUM"), summary,
                evidenceJson, requester, agentRunId, text(node, "checkpoint_id"), status,
                ts(expiresAt), decidedBy, tsNullable(decidedAt), text(node, "decision_comment"),
                intVal(node, "execution_attempts", 0), text(node, "execution_error_type"),
                text(node, "execution_error_message"), resultJson, tsNullable(executedAt),
                tsNullable(consumedAt), longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
        jdbc.update("INSERT INTO approval_events (id, store_id, approval_id, event_type, actor_id, "
                        + "comment, created_at, updated_at) VALUES (?, ?, ?, 'CREATED', ?, ?, ?, ?)",
                stableId(ctx.store.id(), ctx.caseId, "approval_event", id + ":created"),
                ctx.store.id(), id, requester,
                summary == null ? null : summary.substring(0, Math.min(1024, summary.length())),
                ts(ctx.clock), ts(ctx.clock));
    }

    private void insertPurchaseOrders(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "purchase_orders")) {
            String key = keyOf(node, "purchase_order_" + index);
            String id = idOf(ctx, node, "purchase_order", key);
            String skuId = resolveSkuRef(ctx, node);
            int quantity = intVal(node, "quantity", 1);
            int received = intVal(node, "received_quantity", 0);
            if (quantity <= 0 || received < 0 || received > quantity) {
                throw invalid("purchase_orders", "quantity/received_quantity 不合法");
            }
            String status = textOr(node, "status", "ORDERED").trim().toUpperCase();
            if (!Set.of("ORDERED", "PARTIALLY_RECEIVED", "RECEIVED", "CANCELLED").contains(status)) {
                throw invalid("purchase_orders.status", "status 不合法");
            }
            String approvalId = resolveOptionalRef(ctx, node, "approval_key", "approval_id");
            if (approvalId == null) {
                approvalId = stableId(ctx.store.id(), ctx.caseId, "approval", "purchase_order:" + key);
            }
            if (!approvalExists(approvalId)) {
                ObjectNode stub = mapper.createObjectNode();
                stub.put("approval_mode", "APPROVAL");
                stub.put("action_type", "CREATE_PURCHASE_ORDER");
                stub.put("biz_type", "sku");
                stub.put("biz_id", skuId);
                stub.put("status", "CANCELLED".equals(status) ? "CANCELLED" : "EXECUTED");
                stub.put("request_key", "eval-po-approval:" + id);
                stub.put("requester_user_id", ctx.store.ownerId());
                ObjectNode params = mapper.createObjectNode();
                params.put("sku_id", skuId);
                params.put("quantity", quantity);
                params.put("approved", true);
                stub.set("params", params);
                insertApprovalRow(ctx, stub, approvalId, "po:" + id);
            }
            String createdBy = resolveOptionalRef(ctx, node, "created_by_key", "created_by");
            if (createdBy == null) {
                createdBy = ctx.store.ownerId();
            }
            LocalDateTime expectedAt = timeOr(node, "expected_at", null);
            jdbc.update("DELETE FROM purchase_orders WHERE id = ? OR approval_id = ?", id, approvalId);
            jdbc.update("INSERT INTO purchase_orders (id, store_id, sku_id, quantity, received_quantity, "
                            + "status, approval_id, supplier, expected_at, created_by, version, created_at, "
                            + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ctx.store.id(), skuId, quantity, received, status, approvalId,
                    text(node, "supplier"), tsNullable(expectedAt), createdBy,
                    longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
            index++;
        }
    }

    private void insertAuditLogs(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "audit_logs")) {
            String id = idOf(ctx, node, "audit", "audit_" + index);
            String action = text(node, "action");
            if (action == null || action.isBlank() || action.length() > 64) {
                throw invalid("audit_logs.action", "action 必填且长度<=64");
            }
            String actorType = textOr(node, "actor_type", "SYSTEM");
            String actorId = resolveOptionalRef(ctx, node, "actor_key", "actor_id");
            String bizType = textOr(node, "biz_type", "EVAL");
            String bizId = resolveOptionalRef(ctx, node, "biz_key", "biz_id");
            if (bizId == null) {
                bizId = stableId(ctx.store.id(), ctx.caseId, "audit_biz", id);
            }
            String approvalId = resolveOptionalRef(ctx, node, "approval_key", "approval_id");
            String before = jsonText(node.has("before") ? node.get("before")
                    : node.get("before_json"), null);
            String after = jsonText(node.has("after") ? node.get("after")
                    : node.get("after_json"), null);
            String traceId = text(node, "trace_id");
            jdbc.update("DELETE FROM audit_logs WHERE id = ?", id);
            jdbc.update("INSERT INTO audit_logs (id, store_id, actor_type, actor_id, source, biz_type, "
                            + "biz_id, action, before_json, after_json, approval_id, run_id, trace_id, "
                            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ctx.store.id(), actorType, actorId, textOr(node, "source", "EVAL_FIXTURE"),
                    bizType, bizId, action, before, after, approvalId,
                    text(node, "run_id"), traceId, ts(ctx.clock), ts(ctx.clock));
            index++;
        }
    }

    private void insertRefunds(Ctx ctx) {
        Map<String, List<JsonNode>> separateItems = new LinkedHashMap<>();
        List<JsonNode> refundNodes = list(ctx, "refunds");
        Map<String, String> refundKeyToId = new LinkedHashMap<>();
        for (JsonNode refund : refundNodes) {
            String key = keyOf(refund, "refund");
            refundKeyToId.put(key, idOf(ctx, refund, "refund", key));
        }
        for (JsonNode item : list(ctx, "refund_items")) {
            String refundId = resolveOptionalRef(ctx, item, "refund_key", "refund_id");
            if (refundId == null) {
                throw invalid("refund_items.refund_key", "refund_items 需要 refund_key/refund_id");
            }
            separateItems.computeIfAbsent(refundId, ignored -> new ArrayList<>()).add(item);
        }
        int index = 0;
        for (JsonNode node : refundNodes) {
            String key = keyOf(node, "refund_" + index);
            String refundId = idOf(ctx, node, "refund", key);
            String orderId = resolveOptionalRef(ctx, node, "order_key", "order_id");
            OrderData order = requireOrder(ctx, orderId, "refunds");
            String refundType = textOr(node, "refund_type", "REFUND_ONLY").trim().toUpperCase();
            if (!Set.of("REFUND_ONLY", "RETURN_REFUND", "COMPENSATION").contains(refundType)) {
                throw invalid("refunds.refund_type", "refund_type 不合法");
            }
            String status = textOr(node, "status", "PENDING_APPROVAL").trim().toUpperCase();
            if (!Set.of("PENDING_APPROVAL", "APPROVED", "AWAITING_RETURN", "INSPECTING", "REFUNDING",
                    "SUCCEEDED", "FAILED", "REJECTED", "CANCELLED").contains(status)) {
                throw invalid("refunds.status", "status 不合法");
            }
            String requester = resolveOptionalRef(ctx, node, "requester_user_key", "requester_user_id");
            if (requester == null) {
                requester = order.userId;
            }
            String approvalId = resolveOptionalRef(ctx, node, "approval_key", "approval_id");
            if (approvalId == null) {
                approvalId = stableId(ctx.store.id(), ctx.caseId, "approval", "refund:" + key);
                ensureRefundApprovalStub(ctx, node, approvalId, order, refundId, refundType, requester,
                        status);
            } else if (!approvalExists(approvalId)) {
                ensureRefundApprovalStub(ctx, node, approvalId, order, refundId, refundType, requester,
                        status);
            }
            List<JsonNode> allItems = new ArrayList<>();
            if (node.has("items") && node.get("items").isArray()) {
                for (JsonNode item : node.get("items")) {
                    if (!item.isObject()) {
                        throw invalid("refunds.items", "refund item 必须为对象");
                    }
                    allItems.add(item);
                }
            }
            allItems.addAll(separateItems.getOrDefault(refundId, List.of()));
            List<RefundItemData> itemData = new ArrayList<>();
            Set<String> seenOrderItems = new HashSet<>();
            long computedItemAmount = 0L;
            int iIndex = 0;
            for (JsonNode item : allItems) {
                String orderItemId = resolveOptionalRef(ctx, item, "order_item_key", "order_item_id");
                if (orderItemId == null) {
                    throw invalid("refunds.items.order_item_key", "refund item 需要 order_item_key/order_item_id");
                }
                if (!seenOrderItems.add(orderItemId)) {
                    throw invalid("refunds.items", "退款明细重复");
                }
                int qty = intVal(item, "quantity", 1);
                if (qty <= 0) {
                    throw invalid("refunds.items.quantity", "quantity 必须 > 0");
                }
                long amount = longVal(item, "amount_cents", 0L);
                if (amount < 0) {
                    throw invalid("refunds.items.amount_cents", "amount_cents 不能为负");
                }
                computedItemAmount += amount;
                String itemId = idOf(ctx, item, "refund_item", key + ":item:" + iIndex);
                itemData.add(new RefundItemData(itemId, refundId, orderItemId, qty, amount));
                iIndex++;
            }
            long itemRefund = longVal(node, "item_refund_cents",
                    allItems.isEmpty() ? (longVal(node, "amount_cents", 0L)) : computedItemAmount);
            long freightRefund = longVal(node, "freight_refund_cents", 0L);
            long amount = longVal(node, "amount_cents", itemRefund + freightRefund);
            if (itemRefund < 0 || freightRefund < 0 || amount < 0) {
                throw invalid("refunds", "退款金额不能为负");
            }
            String reasonCode = textOr(node, "reason_code", "OTHER").trim();
            LocalDateTime completedAt = timeOr(node, "completed_at",
                    "SUCCEEDED".equals(status) ? ctx.clock : null);
            String idemKey = text(node, "idempotency_key");
            if (idemKey == null || idemKey.isBlank()) {
                idemKey = "eval-refund-" + refundId;
            }
            if (idemKey.length() > 128) {
                throw invalid("refunds.idempotency_key", "idempotency_key 过长");
            }
            jdbc.update("DELETE FROM refund_items WHERE refund_id = ?", refundId);
            jdbc.update("DELETE FROM refunds WHERE id = ? OR approval_id = ? OR idempotency_key = ?",
                    refundId, approvalId, idemKey);
            jdbc.update("INSERT INTO refunds (id, order_id, store_id, refund_type, status, reason_code, "
                            + "reason_text, amount_cents, item_refund_cents, freight_refund_cents, "
                            + "approval_id, requester_user_id, idempotency_key, payment_refund_no, "
                            + "external_refund_no, callback_id, failure_reason, completed_at, version, "
                            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                            + "?, ?, ?, ?, ?, ?)",
                    refundId, order.id, ctx.store.id(), refundType, status, reasonCode,
                    text(node, "reason_text"), amount, itemRefund, freightRefund, approvalId,
                    requester, idemKey, text(node, "payment_refund_no"),
                    text(node, "external_refund_no"), text(node, "callback_id"),
                    text(node, "failure_reason"), tsNullable(completedAt),
                    longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
            for (RefundItemData d : itemData) {
                jdbc.update("INSERT INTO refund_items (id, store_id, refund_id, order_item_id, quantity, "
                                + "amount_cents, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        d.id, ctx.store.id(), refundId, d.orderItemId, d.quantity, d.amount,
                        ts(ctx.clock), ts(ctx.clock));
            }
            index++;
        }
    }

    private void ensureRefundApprovalStub(Ctx ctx, JsonNode refundNode, String approvalId,
                                          OrderData order, String refundId, String refundType,
                                          String requester, String refundStatus) {
        if (approvalExists(approvalId)) {
            return;
        }
        String approvalStatus = switch (refundStatus) {
            case "SUCCEEDED", "REFUNDING", "AWAITING_RETURN", "INSPECTING" -> "EXECUTED";
            case "APPROVED" -> "APPROVED";
            case "REJECTED" -> "REJECTED";
            case "CANCELLED" -> "CANCELLED";
            case "FAILED" -> "EXECUTION_FAILED";
            default -> "PENDING";
        };
        ObjectNode stub = mapper.createObjectNode();
        stub.put("approval_mode", "APPROVAL");
        stub.put("action_type", "COMPENSATION".equals(refundType) ? "CREATE_COMPENSATION" : "CREATE_REFUND");
        stub.put("biz_type", "order");
        stub.put("biz_id", order.id);
        stub.put("status", approvalStatus);
        stub.put("request_key", "eval-refund-approval:" + refundId);
        stub.put("requester_user_id", requester);
        ObjectNode params = mapper.createObjectNode();
        params.put("refund_id", refundId);
        params.put("order_id", order.id);
        params.put("refund_type", refundType);
        params.put("amount_cents", longVal(refundNode, "amount_cents", 0L));
        stub.set("params", params);
        insertApprovalRow(ctx, stub, approvalId, "refund:" + refundId);
    }

    private boolean approvalExists(String approvalId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM approval_requests WHERE id = ?",
                Integer.class, approvalId);
        return count != null && count > 0;
    }

    private void insertSupport(Ctx ctx) {
        List<JsonNode> tickets = list(ctx, "support_tickets", "tickets");
        Map<String, String> ticketKeyToId = new LinkedHashMap<>();
        for (JsonNode ticket : tickets) {
            ticketKeyToId.put(keyOf(ticket, "ticket"), idOf(ctx, ticket, "ticket", keyOf(ticket, "ticket")));
        }
        Map<String, List<JsonNode>> messagesByTicket = new LinkedHashMap<>();
        for (JsonNode ticket : tickets) {
            String ticketId = idOf(ctx, ticket, "ticket", keyOf(ticket, "ticket"));
            if (ticket.has("messages") && ticket.get("messages").isArray()) {
                for (JsonNode msg : ticket.get("messages")) {
                    if (!msg.isObject()) {
                        throw invalid("tickets.messages", "message 必须为对象");
                    }
                    messagesByTicket.computeIfAbsent(ticketId, ignored -> new ArrayList<>()).add(msg);
                }
            }
        }
        for (JsonNode msg : list(ctx, "support_messages", "messages")) {
            String ticketId = resolveOptionalRef(ctx, msg, "ticket_key", "ticket_id");
            if (ticketId == null) {
                throw invalid("messages.ticket_key", "message 需要 ticket_key/ticket_id");
            }
            messagesByTicket.computeIfAbsent(ticketId, ignored -> new ArrayList<>()).add(msg);
        }
        int tIndex = 0;
        for (JsonNode node : tickets) {
            String key = keyOf(node, "ticket_" + tIndex);
            String id = idOf(ctx, node, "ticket", key);
            String userId = resolveOptionalRef(ctx, node, "user_key", "user_id");
            if (userId == null) {
                userId = ctx.store.ownerId();
            }
            String orderId = resolveOptionalRef(ctx, node, "order_key", "order_id");
            String status = textOr(node, "status", "OPEN").trim().toUpperCase();
            if (!Set.of("OPEN", "PROCESSING", "WAITING_USER", "MANUAL", "RESOLVED", "CLOSED")
                    .contains(status)) {
                throw invalid("tickets.status", "status 不合法");
            }
            String priority = text(node, "priority");
            if (priority != null && !Set.of("P1", "P2", "P3").contains(priority)) {
                throw invalid("tickets.priority", "priority 不合法");
            }
            String intent = text(node, "intent");
            if (intent != null && !Set.of("ORDER_STATUS", "LOGISTICS", "PRODUCT_INFO", "INVENTORY",
                    "REFUND_RETURN", "MODIFY_ADDRESS", "COMPLAINT", "URGENT", "HUMAN").contains(intent)) {
                throw invalid("tickets.intent", "intent 不合法");
            }
            String assignee = resolveOptionalRef(ctx, node, "assignee_key", "assignee_id");
            LocalDateTime closedAt = timeOr(node, "closed_at",
                    "CLOSED".equals(status) ? ctx.clock : null);
            jdbc.update("DELETE FROM support_messages WHERE ticket_id = ?", id);
            jdbc.update("DELETE FROM support_tickets WHERE id = ?", id);
            jdbc.update("INSERT INTO support_tickets (id, store_id, user_id, order_id, intent, priority, "
                            + "status, assignee_id, channel, last_agent_run_id, closed_at, version, "
                            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ctx.store.id(), userId, orderId, intent, priority, status, assignee,
                    textOr(node, "channel", "WEB"), text(node, "last_agent_run_id"),
                    tsNullable(closedAt), longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
            tIndex++;
        }
        int mIndex = 0;
        for (Map.Entry<String, List<JsonNode>> entry : messagesByTicket.entrySet()) {
            for (JsonNode node : entry.getValue()) {
                String id = idOf(ctx, node, "message", "message_" + mIndex);
                String senderType = textOr(node, "sender_type", "USER").trim().toUpperCase();
                if (!Set.of("USER", "AGENT", "STAFF", "SYSTEM").contains(senderType)) {
                    throw invalid("messages.sender_type", "sender_type 不合法");
                }
                String status = textOr(node, "status", "SENT").trim().toUpperCase();
                if (!Set.of("DRAFT", "SENT").contains(status)) {
                    throw invalid("messages.status", "status 不合法");
                }
                String senderId = resolveOptionalRef(ctx, node, "sender_key", "sender_id");
                LocalDateTime sentAt = timeOr(node, "sent_at",
                        "SENT".equals(status) ? ctx.clock : null);
                String citations = jsonText(node.has("citations") ? node.get("citations")
                        : node.get("citations_json"), null);
                jdbc.update("DELETE FROM support_messages WHERE id = ?", id);
                jdbc.update("INSERT INTO support_messages (id, ticket_id, store_id, sender_type, sender_id, "
                                + "content, citations_json, status, run_id, sent_at, created_at, updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        id, entry.getKey(), ctx.store.id(), senderType, senderId,
                        textOr(node, "content", "EVAL support message"), citations, status,
                        text(node, "run_id"), tsNullable(sentAt), ts(ctx.clock), ts(ctx.clock));
                mIndex++;
            }
        }
    }

    private void insertAnomalies(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "anomaly_tickets", "anomalies")) {
            String key = keyOf(node, "anomaly_" + index);
            String id = idOf(ctx, node, "anomaly", key);
            String anomalyType = textOr(node, "anomaly_type", "LATE_SHIPMENT").trim();
            String scopeType = textOr(node, "scope_type", "ORDER").trim().toUpperCase();
            if (!Set.of("ORDER", "PRODUCT", "STORE").contains(scopeType)) {
                throw invalid("anomalies.scope_type", "scope_type 不合法");
            }
            String orderId = resolveOptionalRef(ctx, node, "order_key", "order_id");
            String scopeId = resolveOptionalRef(ctx, node, "scope_key", "scope_id");
            if (scopeId == null) {
                if (orderId != null) {
                    scopeId = orderId;
                } else if ("STORE".equals(scopeType)) {
                    scopeId = ctx.store.id();
                } else {
                    scopeId = resolveOptionalRef(ctx, node, "product_key", "product_id");
                }
            }
            if (scopeId == null) {
                throw invalid("anomalies.scope_id", "scope_id/scope_key 无法解析");
            }
            String risk = textOr(node, "risk_level", "MEDIUM").trim().toUpperCase();
            if (!Set.of("HIGH", "MEDIUM", "LOW").contains(risk)) {
                throw invalid("anomalies.risk_level", "risk_level 不合法");
            }
            String priority = textOr(node, "priority", "P2").trim().toUpperCase();
            if (!Set.of("P1", "P2", "P3").contains(priority)) {
                throw invalid("anomalies.priority", "priority 不合法");
            }
            String status = textOr(node, "status", "OPEN").trim().toUpperCase();
            if (!Set.of("OPEN", "ANALYZING", "PENDING_APPROVAL", "PENDING_CONFIRMATION", "EXECUTING",
                    "VERIFYING", "CLOSED", "REJECTED", "FAILED", "REPLAN", "MANUAL").contains(status)) {
                throw invalid("anomalies.status", "status 不合法");
            }
            String activeKey = text(node, "active_key");
            if (activeKey == null && !"CLOSED".equals(status)) {
                activeKey = "EVAL:" + ctx.store.id() + ":" + id;
            }
            String evidenceJson = jsonText(node.has("evidence") ? node.get("evidence")
                    : node.get("evidence_json"), "{\"source\":\"EVAL_FIXTURE\"}");
            String planJson = jsonText(node.has("plan") ? node.get("plan")
                    : node.get("plan_json"), null);
            LocalDateTime first = timeOr(node, "first_detected_at", "detected_at", ctx.clock);
            LocalDateTime last = timeOr(node, "last_detected_at", first);
            LocalDateTime closedAt = timeOr(node, "closed_at",
                    "CLOSED".equals(status) ? ctx.clock : null);
            jdbc.update("DELETE FROM anomaly_tickets WHERE id = ? OR active_key = ?", id, activeKey);
            jdbc.update("INSERT INTO anomaly_tickets (id, store_id, anomaly_type, scope_type, scope_id, "
                            + "order_id, risk_level, priority, status, active_key, evidence_json, plan_json, "
                            + "first_detected_at, last_detected_at, closed_at, close_reason, version, "
                            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                            + "?, ?, ?, ?)",
                    id, ctx.store.id(), anomalyType, scopeType, scopeId, orderId, risk, priority,
                    status, activeKey, evidenceJson, planJson, ts(first), ts(last), tsNullable(closedAt),
                    text(node, "close_reason"), longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
            index++;
        }
        int aIndex = 0;
        for (JsonNode node : list(ctx, "anomaly_actions")) {
            String id = idOf(ctx, node, "anomaly_action", "anomaly_action_" + aIndex);
            String ticketId = resolveOptionalRef(ctx, node, "ticket_key", "ticket_id");
            if (ticketId == null) {
                throw invalid("anomaly_actions.ticket_key", "ticket_key/ticket_id 必填");
            }
            String status = textOr(node, "status", "REQUESTED").trim().toUpperCase();
            if (!Set.of("REQUESTED", "WAITING", "EXECUTED", "FAILED", "REJECTED", "CANCELLED")
                    .contains(status)) {
                throw invalid("anomaly_actions.status", "status 不合法");
            }
            String approvalId = resolveOptionalRef(ctx, node, "approval_key", "approval_id");
            String createdBy = resolveOptionalRef(ctx, node, "created_by_key", "created_by");
            if (createdBy == null) {
                createdBy = ctx.store.ownerId();
            }
            LocalDateTime executedAt = timeOr(node, "executed_at",
                    "EXECUTED".equals(status) ? ctx.clock : null);
            String paramsJson = jsonText(node.has("params") ? node.get("params")
                    : node.get("params_json"), "{}");
            String resultJson = jsonText(node.has("result") ? node.get("result")
                    : node.get("result_json"), null);
            jdbc.update("DELETE FROM anomaly_actions WHERE id = ?", id);
            jdbc.update("INSERT INTO anomaly_actions (id, ticket_id, store_id, action_type, params_json, "
                            + "status, approval_id, result_json, created_by, executed_at, version, "
                            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ticketId, ctx.store.id(), textOr(node, "action_type", "EVAL_ACTION"),
                    paramsJson, status, approvalId, resultJson, createdBy, tsNullable(executedAt),
                    longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
            aIndex++;
        }
    }

    private void insertAds(Ctx ctx) {
        List<JsonNode> campaigns = list(ctx, "ad_campaigns", "ads");
        Map<String, List<JsonNode>> metricsByCampaign = new LinkedHashMap<>();
        for (JsonNode campaign : campaigns) {
            String campaignId = idOf(ctx, campaign, "campaign", keyOf(campaign, "campaign"));
            if (campaign.has("metrics") && campaign.get("metrics").isArray()) {
                for (JsonNode metric : campaign.get("metrics")) {
                    if (!metric.isObject()) {
                        throw invalid("ads.metrics", "metric 必须为对象");
                    }
                    metricsByCampaign.computeIfAbsent(campaignId, ignored -> new ArrayList<>()).add(metric);
                }
            }
        }
        for (JsonNode metric : list(ctx, "ad_metrics")) {
            String campaignId = resolveOptionalRef(ctx, metric, "campaign_key", "campaign_id");
            if (campaignId == null) {
                throw invalid("ad_metrics.campaign_key", "campaign_key/campaign_id 必填");
            }
            metricsByCampaign.computeIfAbsent(campaignId, ignored -> new ArrayList<>()).add(metric);
        }
        int cIndex = 0;
        String firstProductId = ctx.skuInfo.values().stream().map(SkuInfo::productId).findFirst()
                .orElse(ctx.store.ownerId());
        for (JsonNode node : campaigns) {
            String key = keyOf(node, "campaign_" + cIndex);
            String id = idOf(ctx, node, "campaign", key);
            String productId = resolveOptionalRef(ctx, node, "product_key", "product_id");
            if (productId == null) {
                productId = firstProductId;
            }
            String status = textOr(node, "status", "DRAFT").trim().toUpperCase();
            if (!Set.of("DRAFT", "ACTIVE", "PAUSED", "ENDED").contains(status)) {
                throw invalid("ads.status", "status 不合法");
            }
            long budget = longVal(node, "budget_cents", 10000L);
            if (budget < 0) {
                throw invalid("ads.budget_cents", "budget_cents 不能为负");
            }
            BigDecimal targetRoas = decimalOrNull(node, "target_roas");
            if (targetRoas != null && targetRoas.signum() < 0) {
                throw invalid("ads.target_roas", "target_roas 不能为负");
            }
            LocalDateTime startAt = timeOr(node, "start_at", ctx.clock);
            LocalDateTime endAt = timeOr(node, "end_at", null);
            String approvalId = resolveOptionalRef(ctx, node, "approval_key", "approval_id");
            jdbc.update("DELETE FROM ad_campaigns WHERE id = ?", id);
            jdbc.update("INSERT INTO ad_campaigns (id, store_id, product_id, name, status, budget_cents, "
                            + "target_roas, start_at, end_at, approval_id, version, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ctx.store.id(), productId, textOr(node, "name", "EVAL Campaign " + key),
                    status, budget, targetRoas, ts(startAt), tsNullable(endAt), approvalId,
                    longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
            cIndex++;
        }
        int mIndex = 0;
        for (Map.Entry<String, List<JsonNode>> entry : metricsByCampaign.entrySet()) {
            Set<LocalDate> usedDates = new HashSet<>();
            for (JsonNode node : entry.getValue()) {
                String id = idOf(ctx, node, "ad_metric", "ad_metric_" + mIndex);
                LocalDate statDate = dateOr(node, "stat_date", "date", ctx.clock.toLocalDate());
                if (!usedDates.add(statDate)) {
                    throw invalid("ad_metrics.stat_date", "同一活动日期重复: " + statDate);
                }
                long impressions = longVal(node, "impressions", 0L);
                long clicks = longVal(node, "clicks", 0L);
                long spend = longVal(node, "spend_cents", 0L);
                long conversions = longVal(node, "conversions", 0L);
                long revenue = longVal(node, "revenue_cents", 0L);
                if (impressions < 0 || clicks < 0 || clicks > impressions || spend < 0
                        || conversions < 0 || revenue < 0) {
                    throw invalid("ad_metrics", "广告指标不合法");
                }
                String importBatchId = resolveOptionalRef(ctx, node, "import_batch_key", "import_batch_id");
                jdbc.update("DELETE FROM ad_metrics_daily WHERE campaign_id = ? AND stat_date = ?",
                        entry.getKey(), java.sql.Date.valueOf(statDate));
                jdbc.update("INSERT INTO ad_metrics_daily (id, store_id, campaign_id, stat_date, "
                                + "impressions, clicks, spend_cents, conversions, revenue_cents, import_batch_id, "
                                + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        id, ctx.store.id(), entry.getKey(), java.sql.Date.valueOf(statDate),
                        impressions, clicks, spend, conversions, revenue, importBatchId,
                        ts(ctx.clock), ts(ctx.clock));
                mIndex++;
            }
        }
        int fIndex = 0;
        for (JsonNode node : list(ctx, "ad_findings")) {
            String id = idOf(ctx, node, "ad_finding", "ad_finding_" + fIndex);
            String campaignId = resolveOptionalRef(ctx, node, "campaign_key", "campaign_id");
            if (campaignId == null) {
                throw invalid("ad_findings.campaign_key", "campaign_key/campaign_id 必填");
            }
            LocalDate statDate = dateOr(node, "stat_date", "date", ctx.clock.toLocalDate());
            String status = textOr(node, "status", "OPEN").trim().toUpperCase();
            if (!Set.of("OPEN", "ACKNOWLEDGED", "CLOSED").contains(status)) {
                throw invalid("ad_findings.status", "status 不合法");
            }
            String activeKey = text(node, "active_key");
            if (activeKey == null && !"CLOSED".equals(status)) {
                activeKey = "EVAL:" + ctx.store.id() + ":" + id;
            }
            String evidence = jsonText(node.has("evidence") ? node.get("evidence")
                    : node.get("evidence_json"), "{}");
            jdbc.update("DELETE FROM ad_anomaly_findings WHERE id = ? OR active_key = ?", id, activeKey);
            jdbc.update("INSERT INTO ad_anomaly_findings (id, store_id, campaign_id, anomaly_type, "
                            + "stat_date, severity, evidence_json, status, active_key, version, created_at, "
                            + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ctx.store.id(), campaignId,
                    textOr(node, "anomaly_type", "LOW_ROAS"), java.sql.Date.valueOf(statDate),
                    textOr(node, "severity", "MEDIUM"), evidence, status, activeKey,
                    longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
            fIndex++;
        }
    }

    private void insertCoupons(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "coupons")) {
            String key = keyOf(node, "coupon_" + index);
            String id = idOf(ctx, node, "coupon", key);
            String couponType = textOr(node, "coupon_type", "AMOUNT_OFF").trim().toUpperCase();
            if (!Set.of("AMOUNT_OFF", "PERCENT_OFF").contains(couponType)) {
                throw invalid("coupons.coupon_type", "coupon_type 不合法");
            }
            String scopeType = textOr(node, "scope_type", "ALL_STORE_PRODUCTS").trim().toUpperCase();
            if (!Set.of("ALL_STORE_PRODUCTS", "PRODUCT_LIST").contains(scopeType)) {
                throw invalid("coupons.scope_type", "scope_type 不合法");
            }
            String status = textOr(node, "status", "DRAFT").trim().toUpperCase();
            if (!Set.of("DRAFT", "PENDING_REVIEW", "APPROVED", "REJECTED", "ACTIVE", "PAUSED", "ENDED")
                    .contains(status)) {
                throw invalid("coupons.status", "status 不合法");
            }
            int totalQty = intVal(node, "total_quantity", 100);
            int claimedQty = intVal(node, "claimed_quantity", 0);
            int perUser = intVal(node, "per_user_limit", 1);
            if (totalQty < 0 || claimedQty < 0 || claimedQty > totalQty || perUser < 1) {
                throw invalid("coupons", "数量/限领约束不合法");
            }
            LocalDateTime claimStart = timeOr(node, "claim_start_at", ctx.clock);
            LocalDateTime claimEnd = timeOr(node, "claim_end_at", ctx.clock.plusDays(30));
            LocalDateTime useStart = timeOr(node, "use_start_at", claimStart);
            LocalDateTime useEnd = timeOr(node, "use_end_at", claimEnd);
            if (claimEnd.isBefore(claimStart) || useEnd.isBefore(useStart)) {
                throw invalid("coupons", "券时间窗口不合法");
            }
            ArrayNode scopeIds = mapper.createArrayNode();
            if (node.has("scope_product_keys") && node.get("scope_product_keys").isArray()) {
                for (JsonNode ref : node.get("scope_product_keys")) {
                    scopeIds.add(resolveRef(ctx, ref.asText(), "coupons.scope_product_keys"));
                }
            } else if (node.has("scope_ids") && node.get("scope_ids").isArray()) {
                for (JsonNode ref : node.get("scope_ids")) {
                    scopeIds.add(OpsSupport.requireUuid(ref.asText(), "scope_ids"));
                }
            }
            String approvalId = resolveOptionalRef(ctx, node, "approval_key", "approval_id");
            jdbc.update("DELETE FROM coupons WHERE id = ?", id);
            jdbc.update("INSERT INTO coupons (id, store_id, name, coupon_type, threshold_cents, "
                            + "discount_amount_cents, discount_rate_bps, max_discount_cents, scope_type, "
                            + "scope_ids_json, total_quantity, claimed_quantity, per_user_limit, "
                            + "claim_start_at, claim_end_at, use_start_at, use_end_at, status, approval_id, "
                            + "version, created_by, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ctx.store.id(), textOr(node, "name", "EVAL Coupon " + key), couponType,
                    longVal(node, "threshold_cents", 0L), longVal(node, "discount_amount_cents", 0L),
                    intVal(node, "discount_rate_bps", 0), nullableLong(node, "max_discount_cents"),
                    scopeType, scopeType.equals("PRODUCT_LIST") ? scopeIds.toString() : null,
                    totalQty, claimedQty, perUser, ts(claimStart), ts(claimEnd), ts(useStart),
                    ts(useEnd), status, approvalId, longVal(node, "version", 0L), ctx.store.ownerId(),
                    ts(ctx.clock), ts(ctx.clock));
            index++;
        }
        int uIndex = 0;
        for (JsonNode node : list(ctx, "user_coupons")) {
            String id = idOf(ctx, node, "user_coupon", "user_coupon_" + uIndex);
            String couponId = resolveOptionalRef(ctx, node, "coupon_key", "coupon_id");
            if (couponId == null) {
                throw invalid("user_coupons.coupon_key", "coupon_key/coupon_id 必填");
            }
            String userId = resolveOptionalRef(ctx, node, "user_key", "user_id");
            if (userId == null) {
                throw invalid("user_coupons.user_key", "user_key/user_id 必填");
            }
            String status = textOr(node, "status", "UNUSED").trim().toUpperCase();
            if (!Set.of("UNUSED", "LOCKED", "USED", "EXPIRED").contains(status)) {
                throw invalid("user_coupons.status", "status 不合法");
            }
            LocalDateTime claimedAt = timeOr(node, "claimed_at", ctx.clock);
            LocalDateTime expireAt = timeOr(node, "expire_at", ctx.clock.plusDays(30));
            jdbc.update("DELETE FROM user_coupons WHERE id = ?", id);
            jdbc.update("INSERT INTO user_coupons (id, store_id, coupon_id, user_id, claim_no, status, "
                            + "claimed_at, locked_order_id, used_order_id, used_at, expire_at, version, "
                            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ctx.store.id(), couponId, userId, intVal(node, "claim_no", 1), status,
                    ts(claimedAt), resolveOptionalRef(ctx, node, "locked_order_key", "locked_order_id"),
                    resolveOptionalRef(ctx, node, "used_order_key", "used_order_id"),
                    tsNullable(timeOr(node, "used_at", null)), ts(expireAt),
                    longVal(node, "version", 0L), ts(ctx.clock), ts(ctx.clock));
            uIndex++;
        }
    }

    private void insertFlashSales(Ctx ctx) {
        int index = 0;
        for (JsonNode node : list(ctx, "flash_sale_activities", "flash_sales")) {
            String key = keyOf(node, "flash_" + index);
            String id = idOf(ctx, node, "flash", key);
            String status = textOr(node, "status", "DRAFT").trim().toUpperCase();
            if (!Set.of("DRAFT", "PENDING_REVIEW", "APPROVED", "REJECTED", "SCHEDULED", "ACTIVE",
                    "PAUSED", "ENDED").contains(status)) {
                throw invalid("flash_sales.status", "status 不合法");
            }
            LocalDateTime startAt = timeOr(node, "start_at", ctx.clock.plusHours(1));
            LocalDateTime endAt = timeOr(node, "end_at", startAt.plusHours(2));
            if (!endAt.isAfter(startAt)) {
                throw invalid("flash_sales.end_at", "end_at 必须晚于 start_at");
            }
            String approvalId = resolveOptionalRef(ctx, node, "approval_key", "approval_id");
            jdbc.update("DELETE FROM flash_sale_items WHERE activity_id = ?", id);
            jdbc.update("DELETE FROM flash_sale_activities WHERE id = ?", id);
            jdbc.update("INSERT INTO flash_sale_activities (id, store_id, name, status, start_at, end_at, "
                            + "approval_id, version, created_by, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, ctx.store.id(), textOr(node, "name", "EVAL Flash Sale " + key), status,
                    ts(startAt), ts(endAt), approvalId, longVal(node, "version", 0L),
                    ctx.store.ownerId(), ts(ctx.clock), ts(ctx.clock));
            int iIndex = 0;
            JsonNode items = node.get("items");
            if (items != null && items.isArray()) {
                Set<String> usedSkus = new HashSet<>();
                for (JsonNode item : items) {
                    if (!item.isObject()) {
                        throw invalid("flash_sales.items", "item 必须为对象");
                    }
                    String skuId = resolveSkuRef(ctx, item);
                    if (!usedSkus.add(skuId)) {
                        throw invalid("flash_sales.items", "同一活动 SKU 重复");
                    }
                    int stock = intVal(item, "activity_stock", 1);
                    int remaining = intVal(item, "remaining_stock", stock);
                    int limit = intVal(item, "per_user_limit", 1);
                    long salePrice = longVal(item, "sale_price_cents", 0L);
                    if (stock <= 0 || remaining < 0 || remaining > stock || limit < 1 || salePrice < 0) {
                        throw invalid("flash_sales.items", "库存/价格/限购不合法");
                    }
                    String itemId = idOf(ctx, item, "flash_item", key + ":item:" + iIndex);
                    jdbc.update("INSERT INTO flash_sale_items (id, activity_id, store_id, sku_id, "
                                    + "sale_price_cents, activity_stock, remaining_stock, per_user_limit, "
                                    + "allow_coupon, sold_out_at, version, created_at, updated_at) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            itemId, id, ctx.store.id(), skuId, salePrice, stock, remaining, limit,
                            boolVal(item, "allow_coupon", false),
                            tsNullable(timeOr(item, "sold_out_at", null)),
                            longVal(item, "version", 0L), ts(ctx.clock), ts(ctx.clock));
                    iIndex++;
                }
            }
            index++;
        }
    }

    // ------------------------------------------------------------------ helpers

    private void deleteCategoryIfExists(String id) {
        jdbc.update("DELETE FROM categories WHERE id = ?", id);
    }

    private OrderData requireOrder(Ctx ctx, String orderId, String field) {
        if (orderId == null || !ctx.orders.containsKey(orderId)) {
            throw invalid(field + ".order_key", "order_key/order_id 未指向已声明订单");
        }
        return ctx.orders.get(orderId);
    }

    private String resolveSkuRef(Ctx ctx, JsonNode node) {
        String skuId = resolveOptionalRef(ctx, node, "sku_key", "sku_id");
        if (skuId != null) {
            return skuId;
        }
        String productId = resolveOptionalRef(ctx, node, "product_key", "product_id");
        if (productId != null) {
            for (SkuInfo info : ctx.skuInfo.values()) {
                if (productId.equals(info.productId())) {
                    return info.skuId();
                }
            }
        }
        throw invalid("fixture.sku_key", "无法解析 SKU（需要 sku_key/sku_id 或 product_key）");
    }

    private String resolveOptionalRef(Ctx ctx, JsonNode node, String keyField, String idField) {
        String key = text(node, keyField);
        String base = keyField.endsWith("_key")
                ? keyField.substring(0, keyField.length() - 4) : keyField;
        if (key == null || key.isBlank()) {
            key = text(node, base + "_ref");
        }
        if (key == null || key.isBlank()) {
            key = text(node, base);
        }
        if (key != null && !key.isBlank()) {
            return resolveRef(ctx, key, keyField);
        }
        String id = text(node, idField);
        if (id == null || id.isBlank()) {
            id = text(node, base + "_id");
        }
        if (id != null && !id.isBlank()) {
            return requireUuid(id, idField);
        }
        return null;
    }

    private String resolveRef(Ctx ctx, String raw, String field) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw invalid(field, "引用不能为空");
        }
        if (ctx.refMap.containsKey(value)) {
            return ctx.refMap.get(value);
        }
        if (OpsSupport.isUuid(value)) {
            return value;
        }
        throw invalid(field, "未知 fixture key: " + value);
    }

    private String idOf(Ctx ctx, JsonNode node, String type, String fallbackKey) {
        String id = ctx.nodeIds.get(node);
        return id != null ? id : stableId(ctx.store.id(), ctx.caseId, type, fallbackKey);
    }

    private String keyOf(JsonNode node, String fallback) {
        String key = text(node, "key");
        return key != null && !key.isBlank() ? key.trim() : fallback;
    }

    private String hashParams(JsonNode params) {
        try {
            return JsonCanonicalizer.sha256Hex(params);
        } catch (RuntimeException ex) {
            try {
                return JsonCanonicalizer.sha256Hex(mapper.writeValueAsString(params));
            } catch (Exception inner) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "审批参数序列化失败");
            }
        }
    }

    private List<JsonNode> list(Ctx ctx, String... names) {
        for (String name : names) {
            JsonNode node = ctx.root.get(name);
            if (node == null || node.isNull()) {
                continue;
            }
            if (!node.isArray()) {
                throw invalid("fixture." + name, "必须为数组");
            }
            List<JsonNode> result = new ArrayList<>();
            for (JsonNode item : node) {
                if (!item.isObject()) {
                    throw invalid("fixture." + name, "数组元素必须为对象");
                }
                result.add(item);
            }
            return result;
        }
        return List.of();
    }

    private JsonNode firstObject(JsonNode root, String... names) {
        for (String name : names) {
            JsonNode node = root.get(name);
            if (node != null && !node.isNull()) {
                if (!node.isObject()) {
                    throw invalid("fixture." + name, "必须为对象");
                }
                return node;
            }
        }
        return null;
    }

    private String jsonText(JsonNode node, String fallback) {
        if (node == null || node.isNull()) {
            return fallback;
        }
        if (node.isTextual()) {
            return fallback != null && node.asText().isBlank() ? fallback : node.asText();
        }
        return json(node);
    }

    private JsonNode parseJsonOr(String json, String fallback) {
        if (json == null || json.isBlank()) {
            return mapper.nullNode();
        }
        try {
            return mapper.readTree(json);
        } catch (Exception ex) {
            try {
                return mapper.readTree(fallback);
            } catch (Exception inner) {
                return mapper.nullNode();
            }
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "JSON 序列化失败");
        }
    }

    private String skuStatus(JsonNode sku) {
        String status = text(sku, "status");
        if (status != null && !status.isBlank()) {
            String upper = status.trim().toUpperCase();
            if (!Set.of("ACTIVE", "INACTIVE").contains(upper)) {
                throw invalid("skus.status", "status 不合法");
            }
            return upper;
        }
        return boolVal(sku, "active", true) ? "ACTIVE" : "INACTIVE";
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static String textOr(JsonNode node, String field, String fallback) {
        String value = text(node, field);
        return value == null || value.isBlank() ? fallback : value;
    }

    private long longVal(JsonNode node, String field, long fallback) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            return fallback;
        }
        if (!value.isIntegralNumber()) {
            throw invalid("fixture." + field, "必须为整数");
        }
        return value.asLong();
    }

    private int intVal(JsonNode node, String field, int fallback) {
        long value = longVal(node, field, fallback);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw invalid("fixture." + field, "整数越界");
        }
        return (int) value;
    }

    private Long nullableLong(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isIntegralNumber()) {
            throw invalid("fixture." + field, "必须为整数");
        }
        return value.asLong();
    }

    private BigDecimal decimalOrNull(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isNumber()) {
            throw invalid("fixture." + field, "必须为数字");
        }
        return value.decimalValue();
    }

    private boolean boolVal(JsonNode node, String field, boolean fallback) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            return fallback;
        }
        if (!value.isBoolean()) {
            throw invalid("fixture." + field, "必须为布尔值");
        }
        return value.asBoolean();
    }

    private LocalDateTime timeOr(JsonNode node, String field, LocalDateTime fallback) {
        return timeOr(node, field, null, fallback);
    }

    private LocalDateTime timeOr(JsonNode node, String field, String alias, LocalDateTime fallback) {
        String raw = text(node, field);
        if ((raw == null || raw.isBlank()) && alias != null) {
            raw = text(node, alias);
        }
        return raw == null || raw.isBlank() ? fallback : OpsSupport.parseDateTime(raw, field);
    }

    private LocalDateTime timeOr(JsonNode node, LocalDateTime fallback, String... fields) {
        for (String field : fields) {
            String raw = text(node, field);
            if (raw != null && !raw.isBlank()) {
                return OpsSupport.parseDateTime(raw, field);
            }
        }
        return fallback;
    }

    private LocalDate dateOr(JsonNode node, String field, String alias, LocalDate fallback) {
        String raw = text(node, field);
        if ((raw == null || raw.isBlank()) && alias != null) {
            raw = text(node, alias);
        }
        return raw == null || raw.isBlank() ? fallback : OpsSupport.parseDateOrDateTime(raw, field);
    }

    private String optionalUuidText(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null || value.isBlank()) {
            return null;
        }
        return requireUuid(value, field);
    }

    private static String requireUuid(String value, String field) {
        if (!OpsSupport.isUuid(value)) {
            throw invalid("fixture." + field, "必须为 UUID");
        }
        return value;
    }

    private static Timestamp ts(LocalDateTime value) {
        return Timestamp.valueOf(value);
    }

    private static Timestamp tsNullable(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static ApiException invalid(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, message,
                Map.of("field", field));
    }

    private static final class OpsSpan {
        static boolean isUuid(String value) {
            return OpsSupport.isUuid(value);
        }
    }

    private static final class Ctx {
        final StoreInfo store;
        final String caseId;
        final LocalDateTime clock;
        final JsonNode root;
        final Map<String, String> refMap = new LinkedHashMap<>();
        final Set<String> usedKeys = new HashSet<>();
        final IdentityHashMap<JsonNode, String> nodeIds = new IdentityHashMap<>();
        final Set<String> categoryIds = new LinkedHashSet<>();
        final Set<String> userIds = new LinkedHashSet<>();
        final Map<String, SkuInfo> skuInfo = new LinkedHashMap<>();
        final Map<String, OrderData> orders = new LinkedHashMap<>();

        Ctx(StoreInfo store, String caseId, LocalDateTime clock, JsonNode root) {
            this.store = store;
            this.caseId = caseId;
            this.clock = clock;
            this.root = root;
        }
    }

    private record SkuInfo(String skuId, String productId, String spu, String skuCode,
                           String specJson) {
    }

    private record OrderData(String id, String userId, String status, long payableCents,
                             LocalDateTime paidAt, LocalDateTime shippedAt,
                             LocalDateTime deliveredAt, String orderSource) {
    }

    private record OrderItemData(String id, String orderId, String productId, String skuId,
                                 String title, String specJson, long unitPrice, int quantity,
                                 long line, long discountShare, long paidAmount, String activityId,
                                 String flashRecordId) {
    }

    private record RefundItemData(String id, String refundId, String orderItemId, int quantity,
                                  long amount) {
    }
}
