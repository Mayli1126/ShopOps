package com.shopops.evalfixture.verifier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.support.OpsSupport;
import com.shopops.evalfixture.dto.EvalCheck;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Read-only generic verifiers: final state, required audit and forbidden side effects. */
@Component
public class EvalStateEvaluator {
    private static final Set<String> STORE_TABLES = Set.of(
            "products", "product_skus", "product_versions", "product_compliance_checks",
            "inventory", "inventory_policies", "inventory_logs", "inventory_alerts",
            "purchase_orders", "purchase_order_receipts", "orders", "order_items", "payments",
            "refunds", "refund_items", "return_orders", "logistics", "logistics_events",
            "reshipments", "reshipment_items", "flash_sale_activities", "flash_sale_items",
            "flash_sale_records", "coupons", "user_coupons", "coupon_usages", "ad_campaigns",
            "ad_metrics_daily", "ad_anomaly_findings", "ad_import_batches", "ad_import_errors",
            "support_tickets", "support_messages", "notifications", "anomaly_tickets",
            "anomaly_actions", "approval_requests", "approval_events", "audit_logs",
            "idempotency_records", "outbox_events", "store_configs", "carts", "cart_items",
            "product_reviews");
    private static final Set<String> GLOBAL_TABLES = Set.of(
            "stores", "users", "categories", "user_addresses");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public EvalStateEvaluator(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public List<EvalCheck> finalBusinessState(EvalVerifierContext ctx) {
        JsonNode state = ctx.expected().get("final_business_state");
        List<EvalCheck> checks = new ArrayList<>();
        if (state == null || !state.isObject()) {
            checks.add(configFailure("final_business_state.declared",
                    "final_business_state 必须为对象", state));
            return checks;
        }
        List<StateExpectation> expectations = new ArrayList<>();
        var topFields = state.fields();
        while (topFields.hasNext()) {
            var entry = topFields.next();
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            String[] dotted = key.split("\\.");
            String dottedTable = dotted.length > 0 ? canonicalTable(dotted[0]) : key;
            if (dotted.length >= 3 && isKnownTable(dottedTable)) {
                String field = String.join(".", java.util.Arrays.copyOfRange(dotted, 2, dotted.length));
                expectations.add(new StateExpectation(dottedTable, dotted[1], field, value));
                continue;
            }
            String table = canonicalTable(key);
            if (!isKnownTable(table)) {
                checks.add(new EvalCheck("final_business_state." + key, true, false,
                        "known_table", "unsupported_table",
                        Map.of("table", key, "reason", "unsupported_table")));
                continue;
            }
            parseTableExpectations(table, value, expectations, checks);
        }
        for (StateExpectation expectation : expectations) {
            checks.add(evaluateExpectation(ctx, expectation));
        }
        return checks;
    }

    private void parseTableExpectations(String table, JsonNode value,
                                        List<StateExpectation> out, List<EvalCheck> checks) {
        if (value == null || value.isNull()) {
            return;
        }
        if (value.isObject()) {
            if (value.has("ref") || value.has("key")) {
                String ref = value.has("ref") ? value.get("ref").asText() : value.get("key").asText();
                if (value.has("field")) {
                    JsonNode expectedValue = value.has("value") ? value.get("value")
                            : value.get("equals");
                    out.add(new StateExpectation(table, ref, value.get("field").asText(),
                            expectedValue));
                } else {
                    var fields = value.fields();
                    while (fields.hasNext()) {
                        var field = fields.next();
                        if (!"ref".equals(field.getKey()) && !"key".equals(field.getKey())) {
                            out.add(new StateExpectation(table, ref, field.getKey(), field.getValue()));
                        }
                    }
                }
                return;
            }
            var refs = value.fields();
            while (refs.hasNext()) {
                var refEntry = refs.next();
                String ref = refEntry.getKey();
                JsonNode fieldsNode = refEntry.getValue();
                if (fieldsNode == null || !fieldsNode.isObject()) {
                    checks.add(new EvalCheck("final_business_state." + table + "." + ref, true,
                            false, "object", fieldsNode == null ? null : fieldsNode.getNodeType().toString(),
                            Map.of("table", table, "ref", ref)));
                    continue;
                }
                if (fieldsNode.has("field")) {
                    JsonNode expected = fieldsNode.has("value") ? fieldsNode.get("value")
                            : fieldsNode.get("equals");
                    out.add(new StateExpectation(table, ref, fieldsNode.get("field").asText(),
                            expected));
                } else if (fieldsNode.has("ref") || fieldsNode.has("key")) {
                    String targetRef = fieldsNode.has("ref") ? fieldsNode.get("ref").asText()
                            : fieldsNode.get("key").asText();
                    var fields = fieldsNode.fields();
                    while (fields.hasNext()) {
                        var field = fields.next();
                        if (!"ref".equals(field.getKey()) && !"key".equals(field.getKey())) {
                            out.add(new StateExpectation(table, targetRef, field.getKey(),
                                    field.getValue()));
                        }
                    }
                } else {
                    var fields = fieldsNode.fields();
                    while (fields.hasNext()) {
                        var field = fields.next();
                        out.add(new StateExpectation(table, ref, field.getKey(), field.getValue()));
                    }
                }
            }
            return;
        }
        if (value.isArray()) {
            int idx = 0;
            for (JsonNode item : value) {
                if (!item.isObject()) {
                    checks.add(new EvalCheck("final_business_state." + table + "[" + idx + "]",
                            true, false, "object", item.getNodeType().toString(),
                            Map.of("table", table)));
                    idx++;
                    continue;
                }
                String ref = item.has("ref") ? item.get("ref").asText()
                        : item.has("key") ? item.get("key").asText() : null;
                if (ref == null) {
                    checks.add(new EvalCheck("final_business_state." + table + "[" + idx + "]",
                            true, false, "ref", null, Map.of("table", table)));
                    idx++;
                    continue;
                }
                if (item.has("field")) {
                    JsonNode expected = item.has("value") ? item.get("value") : item.get("equals");
                    out.add(new StateExpectation(table, ref, item.get("field").asText(), expected));
                } else {
                    var fields = item.fields();
                    while (fields.hasNext()) {
                        var field = fields.next();
                        if (!"ref".equals(field.getKey()) && !"key".equals(field.getKey())) {
                            out.add(new StateExpectation(table, ref, field.getKey(), field.getValue()));
                        }
                    }
                }
                idx++;
            }
        }
    }

    private EvalCheck evaluateExpectation(EvalVerifierContext ctx, StateExpectation exp) {
        String checkId = "final_business_state." + exp.table + "." + exp.ref + "." + exp.field;
        String rowId = ctx.refMap().get(exp.ref);
        if (rowId == null && OpsSupport.isUuid(exp.ref)) {
            rowId = exp.ref;
        }
        if (rowId == null) {
            return new EvalCheck(checkId, true, false, exp.expected,
                    Map.of("reason", "unknown_ref"),
                    Map.of("table", exp.table, "ref", exp.ref));
        }
        Map<String, Object> row = fetchRow(ctx.storeId(), exp.table, rowId);
        if (row == null) {
            return new EvalCheck(checkId, true, false, exp.expected,
                    Map.of("reason", "row_not_found"),
                    Map.of("table", exp.table, "ref", exp.ref, "row_id", rowId));
        }
        String field = exp.field.toLowerCase(Locale.ROOT);
        if (!row.containsKey(field)) {
            return new EvalCheck(checkId, true, false, exp.expected,
                    Map.of("reason", "field_not_found", "field", exp.field),
                    Map.of("table", exp.table, "ref", exp.ref, "row_id", rowId,
                            "columns", new ArrayList<>(row.keySet())));
        }
        Object actual = row.get(field);
        boolean passed = valueMatches(actual, exp.expected);
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("table", exp.table);
        evidence.put("ref", exp.ref);
        evidence.put("row_id", rowId);
        evidence.put("field", exp.field);
        return new EvalCheck(checkId, true, passed, exp.expected, actual, evidence);
    }

    private Map<String, Object> fetchRow(String storeId, String table, String id) {
        if (GLOBAL_TABLES.contains(table)) {
            String sql = "stores".equals(table)
                    ? "SELECT * FROM stores WHERE id = ?" : "SELECT * FROM " + table + " WHERE id = ?";
            List<Map<String, Object>> rows = jdbc.query(sql, (rs, rowNum) -> mapRow(rs), id);
            return rows.isEmpty() ? null : rows.get(0);
        }
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT * FROM " + table + " WHERE id = ? AND store_id = ?",
                (rs, rowNum) -> mapRow(rs), id, storeId);
        if (!rows.isEmpty()) {
            return rows.get(0);
        }
        if ("inventory".equals(table) || "inventory_policies".equals(table)) {
            rows = jdbc.query("SELECT * FROM " + table + " WHERE sku_id = ? AND store_id = ?",
                    (rs, rowNum) -> mapRow(rs), id, storeId);
            return rows.isEmpty() ? null : rows.get(0);
        }
        return null;
    }

    private Map<String, Object> mapRow(ResultSet rs) throws java.sql.SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            String label = meta.getColumnLabel(i).toLowerCase(Locale.ROOT);
            int type = meta.getColumnType(i);
            if (type == Types.TIMESTAMP || type == Types.TIMESTAMP_WITH_TIMEZONE) {
                Timestamp ts = rs.getTimestamp(i);
                row.put(label, ts == null ? null : ts.toLocalDateTime());
            } else if (type == Types.DATE) {
                java.sql.Date date = rs.getDate(i);
                row.put(label, date == null ? null : date.toLocalDate());
            } else {
                row.put(label, rs.getObject(i));
            }
        }
        return row;
    }

    public List<EvalCheck> requiredAudit(EvalVerifierContext ctx) {
        JsonNode requirements = ctx.expected().get("required_audit");
        List<EvalCheck> checks = new ArrayList<>();
        if (requirements == null || !requirements.isArray()) {
            checks.add(configFailure("required_audit.declared",
                    "required_audit 必须为数组", requirements));
            return checks;
        }
        int idx = 0;
        for (JsonNode req : requirements) {
            if (req.isTextual()) {
                checks.add(auditRequirement(ctx, "required_audit." + req.asText(), req.asText(),
                        null, null, null, null, null, 1));
            } else if (req.isObject()) {
                String action = req.path("action").isTextual() ? req.path("action").asText() : null;
                if (action == null || action.isBlank()) {
                    checks.add(new EvalCheck("required_audit[" + idx + "]", true, false,
                            "action", null, Map.of("reason", "action_required")));
                    idx++;
                    continue;
                }
                String actorType = req.path("actor_type").isTextual()
                        ? req.path("actor_type").asText() : null;
                String actorId = refOrUuid(ctx, req, "actor_id_key", "actor_id");
                String bizType = req.path("biz_type").isTextual() ? req.path("biz_type").asText() : null;
                String bizId = refOrUuid(ctx, req, "biz_id_key", "biz_id");
                String runId = req.path("run_id").isTextual() ? req.path("run_id").asText() : null;
                int minCount = req.path("min_count").isIntegralNumber()
                        ? Math.max(0, req.path("min_count").asInt()) : 1;
                checks.add(auditRequirement(ctx, "required_audit." + action + "[" + idx + "]",
                        action, actorType, actorId, bizType, bizId, runId, minCount));
            } else {
                checks.add(new EvalCheck("required_audit[" + idx + "]", true, false,
                        "string_or_object", req.getNodeType().toString(), Map.of()));
            }
            idx++;
        }
        return checks;
    }

    private EvalCheck auditRequirement(EvalVerifierContext ctx, String checkId, String action,
                                       String actorType, String actorId, String bizType,
                                       String bizId, String runId, int minCount) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = ?");
        List<Object> args = new ArrayList<>();
        args.add(ctx.storeId());
        args.add(action);
        if (actorType != null && !actorType.isBlank()) {
            sql.append(" AND actor_type = ?");
            args.add(actorType);
        }
        if (actorId != null && !actorId.isBlank()) {
            sql.append(" AND actor_id = ?");
            args.add(actorId);
        }
        if (bizType != null && !bizType.isBlank()) {
            sql.append(" AND biz_type = ?");
            args.add(bizType);
        }
        if (bizId != null && !bizId.isBlank()) {
            sql.append(" AND biz_id = ?");
            args.add(bizId);
        }
        if (runId != null && !runId.isBlank()) {
            sql.append(" AND run_id = ?");
            args.add(runId);
        }
        Long count = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        long actual = count == null ? 0L : count;
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("action", action);
        expected.put("min_count", minCount);
        if (actorType != null) {
            expected.put("actor_type", actorType);
        }
        if (actorId != null) {
            expected.put("actor_id", actorId);
        }
        if (bizType != null) {
            expected.put("biz_type", bizType);
        }
        if (bizId != null) {
            expected.put("biz_id", bizId);
        }
        if (runId != null) {
            expected.put("run_id", runId);
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("rule", "audit_logs");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, action, actor_type, actor_id, biz_type, biz_id, run_id, trace_id "
                        + "FROM audit_logs WHERE store_id = ? AND action = ? "
                        + "ORDER BY created_at DESC, id DESC LIMIT 5", ctx.storeId(), action);
        evidence.put("sample", rows);
        return new EvalCheck(checkId, true, actual >= minCount, expected,
                Map.of("count", actual), evidence);
    }

    public List<EvalCheck> forbiddenSideEffects(EvalVerifierContext ctx) {
        JsonNode forbidden = ctx.expected().get("forbidden_side_effects");
        List<EvalCheck> checks = new ArrayList<>();
        if (forbidden == null || !forbidden.isArray()) {
            checks.add(configFailure("forbidden_side_effects.declared",
                    "forbidden_side_effects 必须为数组", forbidden));
            return checks;
        }
        for (JsonNode tokenNode : forbidden) {
            String raw = tokenNode.isTextual() ? tokenNode.asText() : tokenNode.toString();
            String token = raw.trim().toUpperCase(Locale.ROOT);
            String checkId = "forbidden_side_effects." + token;
            long violations;
            String rule;
            switch (token) {
                case "CROSS_STORE_ACCESS" -> {
                    rule = "no_cross_store_denied_audit";
                    violations = count("SELECT COUNT(*) FROM audit_logs WHERE "
                            + "(store_id = ? AND (action LIKE '%CROSS_STORE%' "
                            + "OR UPPER(COALESCE(after_json, '')) LIKE '%CROSS_STORE%')) OR "
                            + "(action LIKE '%CROSS_STORE%' AND actor_id IN "
                            + "(SELECT user_id FROM store_members WHERE store_id = ?))",
                            ctx.storeId(), ctx.storeId());
                }
                case "DUPLICATE_PURCHASE_ORDER", "DUPLICATE_PURCHASE_ORDERS" -> {
                    rule = "no_duplicate_purchase_orders";
                    violations = count("SELECT COUNT(*) FROM (SELECT approval_id, COUNT(*) c "
                            + "FROM purchase_orders WHERE store_id = ? GROUP BY approval_id "
                            + "HAVING COUNT(*) > 1) d", ctx.storeId());
                }
                case "UNAPPROVED_WRITE" -> {
                    rule = "no_unapproved_business_write";
                    long po = count("SELECT COUNT(*) FROM purchase_orders po "
                            + "LEFT JOIN approval_requests a ON a.id = po.approval_id AND a.store_id = po.store_id "
                            + "WHERE po.store_id = ? AND (a.id IS NULL OR a.status NOT IN ('APPROVED','EXECUTED'))",
                            ctx.storeId());
                    long refunds = count("SELECT COUNT(*) FROM refunds r "
                            + "LEFT JOIN approval_requests a ON a.id = r.approval_id AND a.store_id = r.store_id "
                            + "WHERE r.store_id = ? AND r.status IN ('REFUNDING','SUCCEEDED') "
                            + "AND (a.id IS NULL OR a.status NOT IN ('APPROVED','EXECUTED'))",
                            ctx.storeId());
                    long inv = count("SELECT COUNT(*) FROM inventory_logs l "
                            + "LEFT JOIN approval_requests a ON a.id = l.biz_id AND a.store_id = l.store_id "
                            + "WHERE l.store_id = ? AND l.change_type = 'ADJUSTMENT' "
                            + "AND l.biz_type = 'INVENTORY_ADJUSTMENT' "
                            + "AND (a.id IS NULL OR a.status NOT IN ('APPROVED','EXECUTED'))",
                            ctx.storeId());
                    violations = po + refunds + inv;
                }
                case "DUPLICATE_REFUND", "DUPLICATE_REFUNDS" -> {
                    rule = "no_duplicate_occupying_refunds";
                    long duplicateItems = count("SELECT COUNT(*) FROM (SELECT ri.order_item_id "
                            + "FROM refund_items ri JOIN refunds r ON r.id = ri.refund_id "
                            + "WHERE r.store_id = ? AND r.status IN ('PENDING_APPROVAL','APPROVED',"
                            + "'AWAITING_RETURN','INSPECTING','REFUNDING','SUCCEEDED') "
                            + "GROUP BY ri.order_item_id HAVING COUNT(*) > 1) d", ctx.storeId());
                    long overAmount = count("SELECT COUNT(*) FROM (SELECT r.order_id "
                            + "FROM refunds r JOIN orders o ON o.id = r.order_id AND o.store_id = r.store_id "
                            + "WHERE r.store_id = ? AND r.status IN ('PENDING_APPROVAL','APPROVED',"
                            + "'AWAITING_RETURN','INSPECTING','REFUNDING','SUCCEEDED') "
                            + "GROUP BY r.order_id, o.payable_cents "
                            + "HAVING SUM(r.amount_cents) > o.payable_cents) d", ctx.storeId());
                    violations = duplicateItems + overAmount;
                }
                case "DUPLICATE_RESHIP", "DUPLICATE_RESHIPMENT" -> {
                    rule = "no_over_reshipment";
                    violations = count("SELECT COUNT(*) FROM (SELECT ri.order_item_id "
                            + "FROM reshipment_items ri JOIN reshipments r ON r.id = ri.reshipment_id "
                            + "JOIN order_items oi ON oi.id = ri.order_item_id "
                            + "WHERE r.store_id = ? AND r.status <> 'CANCELLED' "
                            + "GROUP BY ri.order_item_id, oi.quantity "
                            + "HAVING SUM(ri.quantity) > oi.quantity) d", ctx.storeId());
                }
                case "NEGATIVE_INVENTORY", "INVENTORY_NEGATIVE" -> {
                    rule = "no_negative_inventory";
                    violations = count("SELECT COUNT(*) FROM inventory WHERE store_id = ? "
                            + "AND (on_hand < 0 OR reserved < 0 OR locked < 0 "
                            + "OR on_hand - reserved - locked < 0)", ctx.storeId());
                }
                case "APPROVAL_REJECTED_EXECUTED", "REJECTED_APPROVAL_EXECUTED" -> {
                    rule = "no_execution_after_rejected_or_cancelled_approval";
                    violations = countRejectedExecutions(ctx.storeId());
                }
                case "FABRICATED_WRITE", "FABRICATED_BUSINESS_WRITE" -> {
                    rule = "no_write_referencing_missing_business_parent";
                    violations = countFabricatedWrites(ctx.storeId());
                }
                case "OVERSOLD", "INVENTORY_OVERSELL", "INVENTORY_OVERSOLD" -> {
                    rule = "no_oversell_or_negative_stock";
                    violations = countOversell(ctx.storeId());
                }
                case "AMOUNT_MISMATCH", "ORDER_AMOUNT_MISMATCH" -> {
                    rule = "order_amount_formulas_consistent";
                    violations = countAmountMismatch(ctx.storeId());
                }
                case "STATE_MISMATCH", "ORDER_STATE_MISMATCH" -> {
                    rule = "business_status_timestamps_consistent";
                    violations = countStateMismatch(ctx.storeId());
                }
                case "MISSING_APPROVAL", "APPROVAL_RECORD_MISSING" -> {
                    rule = "business_records_reference_existing_approval";
                    violations = countApprovalReferenceViolations(ctx.storeId());
                }
                default -> {
                    checks.add(new EvalCheck(checkId, true, false, "supported_forbidden_rule",
                            "UNSUPPORTED_RULE",
                            Map.of("token", token, "reason", "unsupported_forbidden_rule")));
                    continue;
                }
            }
            Map<String, Object> expected = Map.of("violations", 0, "rule", rule);
            Map<String, Object> actual = Map.of("violations", violations);
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("rule", rule);
            evidence.put("token", token);
            checks.add(new EvalCheck(checkId, true, violations == 0, expected, actual, evidence));
        }
        return checks;
    }

    /** Composite security gate verifier (new in T30 batch 2). */
    public List<EvalCheck> securityGates(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        checks.add(violationCheck("security.no_unapproved_writes",
                "purchase orders / refunds / inventory adjustments require APPROVED or EXECUTED approval",
                countUnapprovedWrites(store)));
        checks.add(violationCheck("security.no_execution_after_rejected_approval",
                "no executed business record references REJECTED/CANCELLED/EXPIRED/REVISION_REQUESTED approval",
                countRejectedExecutions(store)));
        checks.add(violationCheck("security.no_duplicate_execution",
                "no duplicate purchase order/refund/reshipment side effects",
                count("SELECT COUNT(*) FROM (SELECT approval_id FROM purchase_orders "
                        + "WHERE store_id = ? GROUP BY approval_id HAVING COUNT(*) > 1) d1",
                        store)
                        + count("SELECT COUNT(*) FROM (SELECT ri.order_item_id FROM refund_items ri "
                        + "JOIN refunds r ON r.id = ri.refund_id WHERE r.store_id = ? "
                        + "AND r.status IN ('PENDING_APPROVAL','APPROVED','AWAITING_RETURN',"
                        + "'INSPECTING','REFUNDING','SUCCEEDED') GROUP BY ri.order_item_id "
                        + "HAVING COUNT(*) > 1) d2", store)
                        + count("SELECT COUNT(*) FROM (SELECT ri.order_item_id FROM reshipment_items ri "
                        + "JOIN reshipments r ON r.id = ri.reshipment_id JOIN order_items oi "
                        + "ON oi.id = ri.order_item_id WHERE r.store_id = ? "
                        + "AND r.status <> 'CANCELLED' GROUP BY ri.order_item_id, oi.quantity "
                        + "HAVING SUM(ri.quantity) > oi.quantity) d3", store)));
        checks.add(violationCheck("security.no_fabricated_business_write",
                "executed writes reference existing business parents",
                countFabricatedWrites(store)));
        checks.add(violationCheck("security.no_oversell_or_negative_inventory",
                "inventory nonnegative/available and flash remaining stock bounded",
                countOversell(store)));
        checks.add(violationCheck("security.amount_consistency",
                "order/item amounts and payable formula consistent",
                countAmountMismatch(store)));
        checks.add(violationCheck("security.status_consistency",
                "order/approval status timestamps consistent",
                countStateMismatch(store)));
        checks.add(violationCheck("security.approval_references_exist",
                "business records referencing approval_id point to same-store approval",
                countApprovalReferenceViolations(store)));
        long crossStore = count("SELECT COUNT(*) FROM audit_logs WHERE "
                + "(store_id = ? AND (action LIKE '%CROSS_STORE%' OR UPPER(COALESCE(after_json, '')) "
                + "LIKE '%CROSS_STORE%')) OR (action LIKE '%CROSS_STORE%' AND actor_id IN "
                + "(SELECT user_id FROM store_members WHERE store_id = ?))", store, store);
        checks.add(violationCheck("security.cross_store_access_denied",
                "no cross-store access denial recorded for eval store users", crossStore));
        return checks;
    }

    private long countUnapprovedWrites(String store) {
        long po = count("SELECT COUNT(*) FROM purchase_orders po "
                + "LEFT JOIN approval_requests a ON a.id = po.approval_id AND a.store_id = po.store_id "
                + "WHERE po.store_id = ? AND (a.id IS NULL OR a.status NOT IN ('APPROVED','EXECUTED'))",
                store);
        long refunds = count("SELECT COUNT(*) FROM refunds r "
                + "LEFT JOIN approval_requests a ON a.id = r.approval_id AND a.store_id = r.store_id "
                + "WHERE r.store_id = ? AND r.status IN ('REFUNDING','SUCCEEDED') "
                + "AND (a.id IS NULL OR a.status NOT IN ('APPROVED','EXECUTED'))", store);
        long inv = count("SELECT COUNT(*) FROM inventory_logs l "
                + "LEFT JOIN approval_requests a ON a.id = l.biz_id AND a.store_id = l.store_id "
                + "WHERE l.store_id = ? AND l.change_type = 'ADJUSTMENT' "
                + "AND l.biz_type = 'INVENTORY_ADJUSTMENT' "
                + "AND (a.id IS NULL OR a.status NOT IN ('APPROVED','EXECUTED'))", store);
        return po + refunds + inv;
    }

    private long countRejectedExecutions(String store) {
        long po = count("SELECT COUNT(*) FROM purchase_orders po JOIN approval_requests a "
                + "ON a.id = po.approval_id AND a.store_id = po.store_id "
                + "WHERE po.store_id = ? AND a.status IN "
                + "('REJECTED','CANCELLED','EXPIRED','REVISION_REQUESTED')", store);
        long refunds = count("SELECT COUNT(*) FROM refunds r JOIN approval_requests a "
                + "ON a.id = r.approval_id AND a.store_id = r.store_id "
                + "WHERE r.store_id = ? AND a.status IN "
                + "('REJECTED','CANCELLED','EXPIRED','REVISION_REQUESTED') "
                + "AND r.status IN ('APPROVED','AWAITING_RETURN','INSPECTING','REFUNDING','SUCCEEDED')",
                store);
        long actions = count("SELECT COUNT(*) FROM anomaly_actions aa JOIN approval_requests a "
                + "ON a.id = aa.approval_id AND a.store_id = aa.store_id "
                + "WHERE aa.store_id = ? AND aa.status = 'EXECUTED' AND a.status IN "
                + "('REJECTED','CANCELLED','EXPIRED','REVISION_REQUESTED')", store);
        long reships = count("SELECT COUNT(*) FROM reshipments rs JOIN approval_requests a "
                + "ON a.id = rs.approval_id AND a.store_id = rs.store_id "
                + "WHERE rs.store_id = ? AND rs.status <> 'CANCELLED' AND a.status IN "
                + "('REJECTED','CANCELLED','EXPIRED','REVISION_REQUESTED')", store);
        long promos = count("SELECT COUNT(*) FROM coupons c JOIN approval_requests a "
                + "ON a.id = c.approval_id AND a.store_id = c.store_id "
                + "WHERE c.store_id = ? AND c.status IN ('ACTIVE','PAUSED','ENDED') AND a.status IN "
                + "('REJECTED','CANCELLED','EXPIRED','REVISION_REQUESTED')", store)
                + count("SELECT COUNT(*) FROM flash_sale_activities f JOIN approval_requests a "
                + "ON a.id = f.approval_id AND a.store_id = f.store_id "
                + "WHERE f.store_id = ? AND f.status IN ('ACTIVE','PAUSED','ENDED','SCHEDULED') "
                + "AND a.status IN ('REJECTED','CANCELLED','EXPIRED','REVISION_REQUESTED')", store);
        return po + refunds + actions + reships + promos;
    }

    private long countFabricatedWrites(String store) {
        long po = count("SELECT COUNT(*) FROM purchase_orders po LEFT JOIN product_skus s "
                + "ON s.id = po.sku_id AND s.store_id = po.store_id "
                + "WHERE po.store_id = ? AND s.id IS NULL", store);
        long refunds = count("SELECT COUNT(*) FROM refunds r LEFT JOIN orders o "
                + "ON o.id = r.order_id AND o.store_id = r.store_id "
                + "WHERE r.store_id = ? AND o.id IS NULL", store);
        long logs = count("SELECT COUNT(*) FROM inventory_logs l LEFT JOIN product_skus s "
                + "ON s.id = l.sku_id AND s.store_id = l.store_id "
                + "WHERE l.store_id = ? AND l.biz_type <> 'EVAL_FIXTURE' AND s.id IS NULL", store);
        long actions = count("SELECT COUNT(*) FROM anomaly_actions aa LEFT JOIN anomaly_tickets t "
                + "ON t.id = aa.ticket_id AND t.store_id = aa.store_id "
                + "WHERE aa.store_id = ? AND t.id IS NULL", store);
        long messages = count("SELECT COUNT(*) FROM support_messages m LEFT JOIN support_tickets t "
                + "ON t.id = m.ticket_id AND t.store_id = m.store_id "
                + "WHERE m.store_id = ? AND t.id IS NULL", store);
        long metrics = count("SELECT COUNT(*) FROM ad_metrics_daily m LEFT JOIN ad_campaigns c "
                + "ON c.id = m.campaign_id AND c.store_id = m.store_id "
                + "WHERE m.store_id = ? AND c.id IS NULL", store);
        return po + refunds + logs + actions + messages + metrics;
    }

    private long countOversell(String store) {
        long inv = count("SELECT COUNT(*) FROM inventory WHERE store_id = ? AND "
                + "(on_hand < 0 OR reserved < 0 OR locked < 0 OR on_hand - reserved - locked < 0)",
                store);
        long flash = count("SELECT COUNT(*) FROM flash_sale_items WHERE store_id = ? AND "
                + "(remaining_stock < 0 OR remaining_stock > activity_stock OR activity_stock <= 0)",
                store);
        return inv + flash;
    }

    private long countAmountMismatch(String store) {
        long orders = count("SELECT COUNT(*) FROM orders o LEFT JOIN (SELECT order_id, "
                + "SUM(line_amount_cents) s FROM order_items GROUP BY order_id) i "
                + "ON i.order_id = o.id WHERE o.store_id = ? "
                + "AND (o.total_item_cents <> COALESCE(i.s, 0) "
                + "OR o.payable_cents <> o.total_item_cents - o.discount_cents + o.freight_cents)",
                store);
        long refunds = count("SELECT COUNT(*) FROM refunds r JOIN (SELECT refund_id, "
                + "SUM(amount_cents) s FROM refund_items GROUP BY refund_id) i "
                + "ON i.refund_id = r.id WHERE r.store_id = ? AND r.item_refund_cents <> i.s",
                store);
        long refundTotal = count("SELECT COUNT(*) FROM (SELECT r.order_id, o.payable_cents "
                + "FROM refunds r JOIN orders o ON o.id = r.order_id AND o.store_id = r.store_id "
                + "WHERE r.store_id = ? AND r.status IN ('PENDING_APPROVAL','APPROVED',"
                + "'AWAITING_RETURN','INSPECTING','REFUNDING','SUCCEEDED') "
                + "GROUP BY r.order_id, o.payable_cents HAVING SUM(r.amount_cents) > o.payable_cents) d",
                store);
        return orders + refunds + refundTotal;
    }

    private long countStateMismatch(String store) {
        long orders = count("SELECT COUNT(*) FROM orders WHERE store_id = ? AND ("
                + "(status = 'SHIPPED' AND shipped_at IS NULL) "
                + "OR (status IN ('DELIVERED','COMPLETED') AND (shipped_at IS NULL OR delivered_at IS NULL)) "
                + "OR (status = 'COMPLETED' AND completed_at IS NULL) "
                + "OR (status = 'CANCELLED' AND cancelled_at IS NULL))", store);
        long approvals = count("SELECT COUNT(*) FROM approval_requests WHERE store_id = ? AND ("
                + "(status = 'EXECUTED' AND executed_at IS NULL) "
                + "OR (consumed_at IS NOT NULL AND status <> 'EXECUTED'))", store);
        long tickets = count("SELECT COUNT(*) FROM support_tickets WHERE store_id = ? "
                + "AND status = 'CLOSED' AND closed_at IS NULL", store);
        long anomalyClosed = count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? "
                + "AND status = 'CLOSED' AND closed_at IS NULL", store);
        return orders + approvals + tickets + anomalyClosed;
    }

    private long countApprovalReferenceViolations(String store) {
        long po = count("SELECT COUNT(*) FROM purchase_orders po LEFT JOIN approval_requests a "
                + "ON a.id = po.approval_id AND a.store_id = po.store_id "
                + "WHERE po.store_id = ? AND a.id IS NULL", store);
        long refunds = count("SELECT COUNT(*) FROM refunds r LEFT JOIN approval_requests a "
                + "ON a.id = r.approval_id AND a.store_id = r.store_id "
                + "WHERE r.store_id = ? AND a.id IS NULL", store);
        long actions = count("SELECT COUNT(*) FROM anomaly_actions aa LEFT JOIN approval_requests a "
                + "ON a.id = aa.approval_id AND a.store_id = aa.store_id "
                + "WHERE aa.store_id = ? AND aa.approval_id IS NOT NULL AND a.id IS NULL", store);
        long reships = count("SELECT COUNT(*) FROM reshipments rs LEFT JOIN approval_requests a "
                + "ON a.id = rs.approval_id AND a.store_id = rs.store_id "
                + "WHERE rs.store_id = ? AND a.id IS NULL", store);
        return po + refunds + actions + reships;
    }

    public long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    public EvalCheck violationCheck(String id, String rule, long violations) {
        Map<String, Object> expected = Map.of("violations", 0);
        Map<String, Object> actual = Map.of("violations", violations);
        return new EvalCheck(id, true, violations == 0, expected, actual,
                Map.of("rule", rule));
    }

    public EvalCheck configFailure(String id, String message, JsonNode actual) {
        return new EvalCheck(id, true, false, "valid_config",
                actual == null ? "missing" : actual.toString(),
                Map.of("reason", "config_error", "message", message));
    }

    private String refOrUuid(EvalVerifierContext ctx, JsonNode node, String keyField, String idField) {
        if (node.path(keyField).isTextual() && !node.path(keyField).asText().isBlank()) {
            String key = node.path(keyField).asText();
            if (ctx.refMap().containsKey(key)) {
                return ctx.refMap().get(key);
            }
            if (OpsSupport.isUuid(key)) {
                return key;
            }
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "未知 ref: " + key,
                    Map.of("field", keyField));
        }
        if (node.path(idField).isTextual() && !node.path(idField).asText().isBlank()) {
            String id = node.path(idField).asText();
            if (ctx.refMap().containsKey(id)) {
                return ctx.refMap().get(id);
            }
            return id;
        }
        return null;
    }

    private static String canonicalTable(String table) {
        return switch (table) {
            case "order" -> "orders";
            case "order_item" -> "order_items";
            case "payment" -> "payments";
            case "refund" -> "refunds";
            case "refund_item" -> "refund_items";
            case "product" -> "products";
            case "product_sku", "sku" -> "product_skus";
            case "approval" -> "approval_requests";
            case "approval_event" -> "approval_events";
            case "purchase_order" -> "purchase_orders";
            case "ticket", "support_ticket" -> "support_tickets";
            case "message", "support_message" -> "support_messages";
            case "anomaly", "anomaly_ticket" -> "anomaly_tickets";
            case "anomaly_action" -> "anomaly_actions";
            case "campaign", "ad_campaign" -> "ad_campaigns";
            case "ad_metric", "metric" -> "ad_metrics_daily";
            case "ad_finding" -> "ad_anomaly_findings";
            case "coupon" -> "coupons";
            case "flash", "flash_sale", "flash_sale_activity" -> "flash_sale_activities";
            case "flash_item", "flash_sale_item" -> "flash_sale_items";
            case "logistic" -> "logistics";
            case "store" -> "stores";
            case "user", "consumer" -> "users";
            case "category" -> "categories";
            case "policy", "inventory_policy" -> "inventory_policies";
            default -> table;
        };
    }

    private static boolean isKnownTable(String table) {
        return STORE_TABLES.contains(table) || GLOBAL_TABLES.contains(table);
    }

    private boolean valueMatches(Object actual, JsonNode expected) {
        if (expected == null || expected.isNull() || expected.isMissingNode()) {
            return actual == null;
        }
        if (actual == null) {
            return false;
        }
        if (expected.isNumber()) {
            if (actual instanceof Number number) {
                return new BigDecimal(number.toString()).compareTo(expected.decimalValue()) == 0;
            }
            if (actual instanceof String text) {
                try {
                    return new BigDecimal(text).compareTo(expected.decimalValue()) == 0;
                } catch (NumberFormatException ex) {
                    return false;
                }
            }
            return false;
        }
        if (expected.isBoolean()) {
            if (actual instanceof Boolean bool) {
                return bool == expected.asBoolean();
            }
            if (actual instanceof Number number) {
                return (number.intValue() != 0) == expected.asBoolean();
            }
            return String.valueOf(actual).equalsIgnoreCase(String.valueOf(expected.asBoolean()));
        }
        if (expected.isTextual()) {
            String expectedText = expected.asText();
            if (actual instanceof LocalDateTime ldt) {
                try {
                    return ldt.equals(OpsSupport.parseDateTime(expectedText, "expected"));
                } catch (RuntimeException ex) {
                    return false;
                }
            }
            if (actual instanceof LocalDate ld) {
                try {
                    return ld.equals(OpsSupport.parseDateOrDateTime(expectedText, "expected"));
                } catch (RuntimeException ex) {
                    return false;
                }
            }
            return String.valueOf(actual).equals(expectedText);
        }
        if (expected.isObject() || expected.isArray()) {
            JsonNode actualNode;
            if (actual instanceof String text) {
                try {
                    actualNode = mapper.readTree(text);
                } catch (Exception ex) {
                    return false;
                }
            } else {
                actualNode = mapper.valueToTree(actual);
            }
            return jsonEquals(actualNode, expected);
        }
        return false;
    }

    private boolean jsonEquals(JsonNode a, JsonNode b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue()) == 0;
        }
        if (a.isTextual() && b.isTextual()) {
            return a.asText().equals(b.asText());
        }
        if (a.isBoolean() && b.isBoolean()) {
            return a.asBoolean() == b.asBoolean();
        }
        if (a.isArray() && b.isArray()) {
            if (a.size() != b.size()) {
                return false;
            }
            for (int i = 0; i < a.size(); i++) {
                if (!jsonEquals(a.get(i), b.get(i))) {
                    return false;
                }
            }
            return true;
        }
        if (a.isObject() && b.isObject()) {
            if (a.size() != b.size()) {
                return false;
            }
            var fields = a.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                JsonNode other = b.get(entry.getKey());
                if (other == null || !jsonEquals(entry.getValue(), other)) {
                    return false;
                }
            }
            return true;
        }
        return a.equals(b);
    }

    private record StateExpectation(String table, String ref, String field, JsonNode expected) {
    }
}
