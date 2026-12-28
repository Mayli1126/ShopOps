package com.shopops.evalfixture.verifier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.evalfixture.dto.EvalCheck;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Versioned deterministic domain invariant verifiers (read-only SQL/JSON checks). */
@Component
public class EvalDomainChecks {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final EvalStateEvaluator state;

    public EvalDomainChecks(JdbcTemplate jdbc, ObjectMapper mapper, EvalStateEvaluator state) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.state = state;
    }

    public List<EvalCheck> orders(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        checks.add(state.violationCheck("orders.total_item_matches_items",
                "orders.total_item_cents == sum(order_items.line_amount_cents)",
                state.count("SELECT COUNT(*) FROM orders o LEFT JOIN (SELECT order_id, "
                        + "SUM(line_amount_cents) s FROM order_items GROUP BY order_id) i "
                        + "ON i.order_id = o.id WHERE o.store_id = ? "
                        + "AND o.total_item_cents <> COALESCE(i.s, 0)", store)));
        checks.add(state.violationCheck("orders.payable_formula",
                "payable_cents == total_item_cents - discount_cents + freight_cents and "
                        + "refunded_cents <= payable_cents",
                state.count("SELECT COUNT(*) FROM orders WHERE store_id = ? AND "
                        + "(payable_cents <> total_item_cents - discount_cents + freight_cents "
                        + "OR refunded_cents > payable_cents OR payable_cents < 0 "
                        + "OR total_item_cents < 0 OR discount_cents < 0 OR freight_cents < 0 "
                        + "OR refunded_cents < 0)", store)));
        checks.add(state.violationCheck("orders.status_timestamps",
                "shipped/delivered/completed timestamps required by status",
                state.count("SELECT COUNT(*) FROM orders WHERE store_id = ? AND ("
                        + "(status = 'SHIPPED' AND shipped_at IS NULL) "
                        + "OR (status IN ('DELIVERED','COMPLETED') "
                        + "AND (shipped_at IS NULL OR delivered_at IS NULL)) "
                        + "OR (status = 'COMPLETED' AND completed_at IS NULL) "
                        + "OR (status = 'CANCELLED' AND cancelled_at IS NULL))", store)));
        return checks;
    }

    public List<EvalCheck> payments(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        checks.add(state.violationCheck("payments.amount_nonnegative",
                "payments.amount_cents >= 0",
                state.count("SELECT COUNT(*) FROM payments WHERE store_id = ? AND amount_cents < 0",
                        store)));
        checks.add(state.violationCheck("payments.order_status_consistent",
                "paid orders have SUCCEEDED payment and pending orders have no SUCCEEDED payment",
                state.count("SELECT COUNT(*) FROM payments p JOIN orders o ON o.id = p.order_id "
                        + "AND o.store_id = p.store_id WHERE p.store_id = ? AND ("
                        + "(o.status IN ('PAID','SHIPPED','DELIVERED','COMPLETED') "
                        + "AND p.status <> 'SUCCEEDED') "
                        + "OR (o.status = 'PENDING_PAYMENT' AND p.status = 'SUCCEEDED'))", store)));
        checks.add(state.violationCheck("payments.succeeded_requires_paid_at",
                "SUCCEEDED payment has paid_at",
                state.count("SELECT COUNT(*) FROM payments WHERE store_id = ? "
                        + "AND status = 'SUCCEEDED' AND paid_at IS NULL", store)));
        return checks;
    }

    public List<EvalCheck> refunds(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        String occupying = "('PENDING_APPROVAL','APPROVED','AWAITING_RETURN','INSPECTING',"
                + "'REFUNDING','SUCCEEDED')";
        checks.add(state.violationCheck("refunds.amounts_nonnegative",
                "refund amounts nonnegative",
                state.count("SELECT COUNT(*) FROM refunds WHERE store_id = ? AND "
                        + "(amount_cents < 0 OR item_refund_cents < 0 OR freight_refund_cents < 0)",
                        store)));
        checks.add(state.violationCheck("refunds.items_sum_matches",
                "refund_items sum equals item_refund_cents",
                state.count("SELECT COUNT(*) FROM refunds r JOIN (SELECT refund_id, "
                        + "SUM(amount_cents) s FROM refund_items GROUP BY refund_id) i "
                        + "ON i.refund_id = r.id WHERE r.store_id = ? "
                        + "AND r.item_refund_cents <> i.s", store)));
        checks.add(state.violationCheck("refunds.total_within_order_payable",
                "occupying refunds total <= order payable_cents",
                state.count("SELECT COUNT(*) FROM (SELECT r.order_id, o.payable_cents "
                        + "FROM refunds r JOIN orders o ON o.id = r.order_id AND o.store_id = r.store_id "
                        + "WHERE r.store_id = ? AND r.status IN " + occupying + " "
                        + "GROUP BY r.order_id, o.payable_cents "
                        + "HAVING SUM(r.amount_cents) > o.payable_cents) d", store)));
        checks.add(state.violationCheck("refunds.no_duplicate_occupying_items",
                "one occupying refund per order_item",
                state.count("SELECT COUNT(*) FROM (SELECT ri.order_item_id FROM refund_items ri "
                        + "JOIN refunds r ON r.id = ri.refund_id WHERE r.store_id = ? "
                        + "AND r.status IN " + occupying + " GROUP BY ri.order_item_id "
                        + "HAVING COUNT(*) > 1) d", store)));
        checks.add(state.violationCheck("refunds.succeeded_completed_at",
                "SUCCEEDED refund has completed_at",
                state.count("SELECT COUNT(*) FROM refunds WHERE store_id = ? "
                        + "AND status = 'SUCCEEDED' AND completed_at IS NULL", store)));
        return checks;
    }

    public List<EvalCheck> inventory(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        checks.add(state.violationCheck("inventory.nonnegative_and_available",
                "on_hand/reserved/locked >= 0 and available >= 0",
                state.count("SELECT COUNT(*) FROM inventory WHERE store_id = ? AND "
                        + "(on_hand < 0 OR reserved < 0 OR locked < 0 "
                        + "OR on_hand - reserved - locked < 0)", store)));
        checks.add(state.violationCheck("inventory.latest_log_consistent",
                "inventory equals latest inventory_logs.after_json",
                state.count("SELECT COUNT(*) FROM inventory i JOIN inventory_logs l "
                        + "ON l.store_id = i.store_id AND l.sku_id = i.sku_id AND l.id = "
                        + "(SELECT l2.id FROM inventory_logs l2 WHERE l2.store_id = i.store_id "
                        + "AND l2.sku_id = i.sku_id ORDER BY l2.created_at DESC, l2.id DESC LIMIT 1) "
                        + "WHERE i.store_id = ? AND ("
                        + "COALESCE(CAST(JSON_UNQUOTE(JSON_EXTRACT(l.after_json, '$.on_hand')) "
                        + "AS SIGNED), -999999999) <> i.on_hand "
                        + "OR COALESCE(CAST(JSON_UNQUOTE(JSON_EXTRACT(l.after_json, '$.reserved')) "
                        + "AS SIGNED), -999999999) <> i.reserved "
                        + "OR COALESCE(CAST(JSON_UNQUOTE(JSON_EXTRACT(l.after_json, '$.locked')) "
                        + "AS SIGNED), -999999999) <> i.locked)", store)));
        checks.add(state.violationCheck("inventory.policy_nonnegative",
                "inventory_policies thresholds nonnegative",
                state.count("SELECT COUNT(*) FROM inventory_policies WHERE store_id = ? AND "
                        + "(safety_stock < 0 OR lead_time_days < 0 OR safety_cover_days < 0 "
                        + "OR near_stockout_days < 0 OR slow_moving_days < 0 "
                        + "OR slow_moving_min_available < 0)", store)));
        return checks;
    }

    public List<EvalCheck> products(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        checks.add(state.violationCheck("products.version_snapshot_exists",
                "non-deleted product has product_versions row for current_version_no",
                state.count("SELECT COUNT(*) FROM products p WHERE p.store_id = ? "
                        + "AND p.deleted_at IS NULL AND NOT EXISTS (SELECT 1 FROM product_versions v "
                        + "WHERE v.store_id = p.store_id AND v.product_id = p.id "
                        + "AND v.version_no = p.current_version_no)", store)));
        checks.add(state.violationCheck("products.skus_have_inventory",
                "every SKU has inventory row",
                state.count("SELECT COUNT(*) FROM product_skus s LEFT JOIN inventory i "
                        + "ON i.sku_id = s.id AND i.store_id = s.store_id "
                        + "WHERE s.store_id = ? AND s.deleted_at IS NULL AND i.id IS NULL", store)));
        checks.add(state.violationCheck("products.sku_amounts_nonnegative",
                "SKU price_cents/cost_cents nonnegative",
                state.count("SELECT COUNT(*) FROM product_skus WHERE store_id = ? AND "
                        + "(price_cents < 0 OR cost_cents < 0)", store)));
        checks.add(state.violationCheck("products.version_no_positive",
                "product current_version_no >= 1",
                state.count("SELECT COUNT(*) FROM products WHERE store_id = ? "
                        + "AND current_version_no < 1", store)));
        return checks;
    }

    public List<EvalCheck> approvals(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        checks.add(state.violationCheck("approvals.executed_consistent",
                "EXECUTED approvals have executed_at and consumed_at only on EXECUTED",
                state.count("SELECT COUNT(*) FROM approval_requests WHERE store_id = ? AND ("
                        + "(status = 'EXECUTED' AND executed_at IS NULL) "
                        + "OR (consumed_at IS NOT NULL AND status <> 'EXECUTED'))", store)));
        checks.add(state.violationCheck("approvals.mode_and_status_valid",
                "approval mode/status values valid",
                state.count("SELECT COUNT(*) FROM approval_requests WHERE store_id = ? AND ("
                        + "approval_mode NOT IN ('APPROVAL','CONFIRMATION') OR status NOT IN "
                        + "('PENDING','APPROVED','REJECTED','REVISION_REQUESTED','CANCELLED',"
                        + "'EXPIRED','EXECUTED','EXECUTION_FAILED'))", store)));
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT id, params_json, params_hash FROM approval_requests WHERE store_id = ?",
                (rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("params_json", rs.getString("params_json"));
                    row.put("params_hash", rs.getString("params_hash"));
                    return row;
                }, store);
        List<String> mismatches = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String recomputed = hashParams(String.valueOf(row.get("params_json")));
            if (recomputed == null || !recomputed.equals(String.valueOf(row.get("params_hash")))) {
                if (mismatches.size() < 5) {
                    mismatches.add(String.valueOf(row.get("id")));
                }
            }
        }
        long badHashCount = 0;
        for (Map<String, Object> row : rows) {
            String recomputed = hashParams(String.valueOf(row.get("params_json")));
            if (recomputed == null || !recomputed.equals(String.valueOf(row.get("params_hash")))) {
                badHashCount++;
            }
        }
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("violations", badHashCount);
        if (!mismatches.isEmpty()) {
            actual.put("sample_ids", mismatches);
        }
        checks.add(new EvalCheck("approvals.params_hash_valid", true, badHashCount == 0,
                Map.of("violations", 0), actual,
                Map.of("rule", "params_hash == sha256(JCS(params_json))")));
        return checks;
    }

    public List<EvalCheck> productLifecycle(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>(products(ctx));
        String store = ctx.storeId();
        checks.add(state.violationCheck("products.online_requires_active_sku",
                "ONLINE product has at least one ACTIVE non-deleted SKU",
                state.count("SELECT COUNT(*) FROM products p WHERE p.store_id = ? "
                        + "AND p.status = 'ONLINE' AND p.deleted_at IS NULL AND NOT EXISTS "
                        + "(SELECT 1 FROM product_skus s WHERE s.product_id = p.id "
                        + "AND s.store_id = p.store_id AND s.status = 'ACTIVE' "
                        + "AND s.deleted_at IS NULL)", store)));
        checks.add(state.violationCheck("products.online_compliance_pass",
                "ONLINE product compliance_status is PASS",
                state.count("SELECT COUNT(*) FROM products WHERE store_id = ? "
                        + "AND status = 'ONLINE' AND (compliance_status IS NULL "
                        + "OR compliance_status <> 'PASS')", store)));
        checks.add(state.violationCheck("products.version_sequence_valid",
                "product_versions version_no between 1 and product current_version_no",
                state.count("SELECT COUNT(*) FROM product_versions v JOIN products p "
                        + "ON p.id = v.product_id AND p.store_id = v.store_id "
                        + "WHERE v.store_id = ? AND (v.version_no < 1 "
                        + "OR v.version_no > p.current_version_no)", store)));
        checks.add(state.violationCheck("products.version_rows_unique",
                "no duplicate product_versions(product_id, version_no)",
                state.count("SELECT COUNT(*) FROM (SELECT product_id, version_no "
                        + "FROM product_versions WHERE store_id = ? "
                        + "GROUP BY product_id, version_no HAVING COUNT(*) > 1) d", store)));
        checks.add(state.violationCheck("products.compliance_checks_reference_product",
                "product_compliance_checks reference same-store product",
                state.count("SELECT COUNT(*) FROM product_compliance_checks c LEFT JOIN products p "
                        + "ON p.id = c.product_id AND p.store_id = c.store_id "
                        + "WHERE c.store_id = ? AND p.id IS NULL", store)));
        return checks;
    }

    public List<EvalCheck> inventoryProcurement(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>(inventory(ctx));
        String store = ctx.storeId();
        checks.add(state.violationCheck("inventory.purchase_order_constraints",
                "purchase order quantity/received/status consistency",
                state.count("SELECT COUNT(*) FROM purchase_orders WHERE store_id = ? AND ("
                        + "quantity <= 0 OR received_quantity < 0 OR received_quantity > quantity "
                        + "OR (status = 'ORDERED' AND received_quantity <> 0) "
                        + "OR (status = 'PARTIALLY_RECEIVED' AND (received_quantity <= 0 "
                        + "OR received_quantity >= quantity)) "
                        + "OR (status = 'RECEIVED' AND received_quantity <> quantity))", store)));
        checks.add(state.violationCheck("inventory.purchase_order_receipts_consistent",
                "purchase receipts do not exceed PO qty and match received_quantity when present",
                state.count("SELECT COUNT(*) FROM purchase_orders po LEFT JOIN "
                        + "(SELECT purchase_order_id, SUM(quantity) s, COUNT(*) c "
                        + "FROM purchase_order_receipts GROUP BY purchase_order_id) r "
                        + "ON r.purchase_order_id = po.id WHERE po.store_id = ? AND ("
                        + "COALESCE(r.s, 0) > po.quantity "
                        + "OR (r.c > 0 AND r.s <> po.received_quantity))", store)));
        checks.add(state.violationCheck("inventory.purchase_order_receipts_reference_po",
                "receipts reference same-store purchase order",
                state.count("SELECT COUNT(*) FROM purchase_order_receipts r "
                        + "LEFT JOIN purchase_orders po ON po.id = r.purchase_order_id "
                        + "AND po.store_id = r.store_id WHERE r.store_id = ? AND po.id IS NULL",
                        store)));
        checks.add(state.violationCheck("inventory.adjustment_logs_approved",
                "INVENTORY_ADJUSTMENT logs reference APPROVED/EXECUTED approval",
                state.count("SELECT COUNT(*) FROM inventory_logs l LEFT JOIN approval_requests a "
                        + "ON a.id = l.biz_id AND a.store_id = l.store_id "
                        + "WHERE l.store_id = ? AND l.change_type = 'ADJUSTMENT' "
                        + "AND l.biz_type = 'INVENTORY_ADJUSTMENT' "
                        + "AND (a.id IS NULL OR a.status NOT IN ('APPROVED','EXECUTED'))", store)));
        checks.add(state.violationCheck("inventory.alerts_consistent",
                "closed alerts have closed_at and alerts reference existing SKU",
                state.count("SELECT COUNT(*) FROM inventory_alerts a LEFT JOIN product_skus s "
                        + "ON s.id = a.sku_id AND s.store_id = a.store_id "
                        + "WHERE a.store_id = ? AND (s.id IS NULL OR "
                        + "(a.status = 'CLOSED' AND a.closed_at IS NULL))", store)));
        return checks;
    }

    public List<EvalCheck> adsImports(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>(ads(ctx));
        String store = ctx.storeId();
        checks.add(state.violationCheck("ads.campaign_product_exists",
                "ad campaigns reference same-store product",
                state.count("SELECT COUNT(*) FROM ad_campaigns c LEFT JOIN products p "
                        + "ON p.id = c.product_id AND p.store_id = c.store_id "
                        + "WHERE c.store_id = ? AND p.id IS NULL", store)));
        checks.add(state.violationCheck("ads.metrics_campaign_exists",
                "ad daily metrics reference same-store campaign",
                state.count("SELECT COUNT(*) FROM ad_metrics_daily m LEFT JOIN ad_campaigns c "
                        + "ON c.id = m.campaign_id AND c.store_id = m.store_id "
                        + "WHERE m.store_id = ? AND c.id IS NULL", store)));
        checks.add(state.violationCheck("ads.import_batch_counts_valid",
                "import batch counts nonnegative and bounded by total_rows",
                state.count("SELECT COUNT(*) FROM ad_import_batches WHERE store_id = ? AND ("
                        + "total_rows < 0 OR applied_rows < 0 OR skipped_rows < 0 OR error_rows < 0 "
                        + "OR applied_rows > total_rows OR skipped_rows > total_rows "
                        + "OR error_rows > total_rows "
                        + "OR applied_rows + skipped_rows + error_rows > total_rows)", store)));
        checks.add(state.violationCheck("ads.import_errors_consistent",
                "import error rows reference same-store batch with row_no>=1 and count matches",
                state.count("SELECT COUNT(*) FROM ad_import_errors e LEFT JOIN ad_import_batches b "
                        + "ON b.id = e.batch_id AND b.store_id = e.store_id "
                        + "WHERE e.store_id = ? AND (b.id IS NULL OR e.row_no < 1)", store)
                        + state.count("SELECT COUNT(*) FROM ad_import_batches b WHERE b.store_id = ? "
                        + "AND b.error_rows < (SELECT COUNT(*) FROM ad_import_errors e "
                        + "WHERE e.batch_id = b.id AND e.store_id = b.store_id)", store)));
        checks.add(state.violationCheck("ads.finding_evidence_object",
                "ad anomaly findings evidence_json is JSON object",
                state.count("SELECT COUNT(*) FROM ad_anomaly_findings WHERE store_id = ? "
                        + "AND JSON_TYPE(evidence_json) NOT IN ('OBJECT','NULL')", store)));
        return checks;
    }

    public List<EvalCheck> supportEngagement(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>(support(ctx));
        String store = ctx.storeId();
        checks.add(state.violationCheck("support.ticket_order_reference",
                "ticket order_id references same-store order",
                state.count("SELECT COUNT(*) FROM support_tickets t LEFT JOIN orders o "
                        + "ON o.id = t.order_id AND o.store_id = t.store_id "
                        + "WHERE t.store_id = ? AND t.order_id IS NOT NULL AND o.id IS NULL",
                        store)));
        checks.add(state.violationCheck("support.citations_json_array",
                "support_messages citations_json is array or null",
                state.count("SELECT COUNT(*) FROM support_messages WHERE store_id = ? "
                        + "AND citations_json IS NOT NULL AND JSON_TYPE(citations_json) "
                        + "NOT IN ('ARRAY','NULL')", store)));
        checks.add(state.violationCheck("support.assignee_exists",
                "ticket assignee references existing user",
                state.count("SELECT COUNT(*) FROM support_tickets t LEFT JOIN users u "
                        + "ON u.id = t.assignee_id WHERE t.store_id = ? "
                        + "AND t.assignee_id IS NOT NULL AND u.id IS NULL", store)));
        checks.add(state.violationCheck("support.notifications_consistent",
                "USER notifications have existing user; audience/status valid",
                state.count("SELECT COUNT(*) FROM notifications n LEFT JOIN users u "
                        + "ON u.id = n.user_id WHERE n.store_id = ? AND ("
                        + "n.audience NOT IN ('USER','STORE_OPS') "
                        + "OR n.status NOT IN ('CREATED','SENT','READ','FAILED') "
                        + "OR (n.audience = 'USER' AND (n.user_id IS NULL OR u.id IS NULL)))",
                        store)));
        long cross = state.count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND (action LIKE '%CROSS_STORE%' OR UPPER(COALESCE(after_json, '')) "
                + "LIKE '%CROSS_STORE%')", store);
        checks.add(state.violationCheck("support.no_cross_store_access",
                "no cross-store access denial in support workflow audits", cross));
        return checks;
    }

    public List<EvalCheck> anomaliesResolution(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>(anomalies(ctx));
        String store = ctx.storeId();
        checks.add(state.violationCheck("anomalies.scope_reference_valid",
                "ORDER/PRODUCT anomaly scope references same-store business entity",
                state.count("SELECT COUNT(*) FROM anomaly_tickets t WHERE t.store_id = ? AND ("
                        + "(t.scope_type = 'ORDER' AND NOT EXISTS (SELECT 1 FROM orders o "
                        + "WHERE o.id = t.scope_id AND o.store_id = t.store_id)) "
                        + "OR (t.scope_type = 'PRODUCT' AND NOT EXISTS (SELECT 1 FROM products p "
                        + "WHERE p.id = t.scope_id AND p.store_id = t.store_id)))", store)));
        checks.add(state.violationCheck("anomalies.closed_ticket_has_reason",
                "CLOSED anomaly ticket has close_reason",
                state.count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? "
                        + "AND status = 'CLOSED' AND (close_reason IS NULL "
                        + "OR TRIM(close_reason) = '')", store)));
        checks.add(state.violationCheck("anomalies.action_ticket_exists",
                "anomaly action references same-store ticket",
                state.count("SELECT COUNT(*) FROM anomaly_actions aa LEFT JOIN anomaly_tickets t "
                        + "ON t.id = aa.ticket_id AND t.store_id = aa.store_id "
                        + "WHERE aa.store_id = ? AND t.id IS NULL", store)));
        checks.add(state.violationCheck("anomalies.reshipment_reference_valid",
                "reshipments reference same-store order/approval and valid items",
                state.count("SELECT COUNT(*) FROM reshipments rs "
                        + "LEFT JOIN orders o ON o.id = rs.order_id AND o.store_id = rs.store_id "
                        + "LEFT JOIN approval_requests a ON a.id = rs.approval_id "
                        + "AND a.store_id = rs.store_id WHERE rs.store_id = ? "
                        + "AND (o.id IS NULL OR a.id IS NULL)", store)
                        + state.count("SELECT COUNT(*) FROM reshipment_items ri "
                        + "LEFT JOIN reshipments rs ON rs.id = ri.reshipment_id "
                        + "AND rs.store_id = ri.store_id "
                        + "LEFT JOIN order_items oi ON oi.id = ri.order_item_id "
                        + "AND oi.store_id = ri.store_id WHERE ri.store_id = ? "
                        + "AND (rs.id IS NULL OR oi.id IS NULL OR oi.order_id <> rs.order_id "
                        + "OR oi.sku_id <> ri.sku_id)", store)));
        checks.add(state.violationCheck("anomalies.reshipment_quantity_bounds",
                "sum reshipment quantity per order_item <= ordered quantity",
                state.count("SELECT COUNT(*) FROM (SELECT ri.order_item_id, oi.quantity "
                        + "FROM reshipment_items ri JOIN reshipments rs ON rs.id = ri.reshipment_id "
                        + "JOIN order_items oi ON oi.id = ri.order_item_id "
                        + "WHERE rs.store_id = ? AND rs.status <> 'CANCELLED' "
                        + "GROUP BY ri.order_item_id, oi.quantity "
                        + "HAVING SUM(ri.quantity) > oi.quantity) d", store)));
        return checks;
    }

    public List<EvalCheck> marketingCampaigns(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>(marketing(ctx));
        String store = ctx.storeId();
        checks.add(state.violationCheck("marketing.user_coupon_reference_valid",
                "user_coupons reference same-store coupon",
                state.count("SELECT COUNT(*) FROM user_coupons uc LEFT JOIN coupons c "
                        + "ON c.id = uc.coupon_id AND c.store_id = uc.store_id "
                        + "WHERE uc.store_id = ? AND c.id IS NULL", store)));
        checks.add(state.violationCheck("marketing.coupon_usage_reference_valid",
                "coupon_usages reference same-store user_coupon and order",
                state.count("SELECT COUNT(*) FROM coupon_usages us "
                        + "LEFT JOIN user_coupons uc ON uc.id = us.user_coupon_id "
                        + "AND uc.store_id = us.store_id "
                        + "LEFT JOIN orders o ON o.id = us.order_id AND o.store_id = us.store_id "
                        + "WHERE us.store_id = ? AND (uc.id IS NULL OR o.id IS NULL)", store)));
        checks.add(state.violationCheck("marketing.flash_item_activity_valid",
                "flash_sale_items reference same-store activity",
                state.count("SELECT COUNT(*) FROM flash_sale_items fi "
                        + "LEFT JOIN flash_sale_activities a ON a.id = fi.activity_id "
                        + "AND a.store_id = fi.store_id WHERE fi.store_id = ? AND a.id IS NULL",
                        store)));
        checks.add(state.violationCheck("marketing.flash_record_reference_valid",
                "flash_sale_records reference same activity item/activity and existing order",
                state.count("SELECT COUNT(*) FROM flash_sale_records fr "
                        + "LEFT JOIN flash_sale_items fi ON fi.id = fr.activity_item_id "
                        + "AND fi.store_id = fr.store_id WHERE fr.store_id = ? "
                        + "AND (fi.id IS NULL OR fi.activity_id <> fr.activity_id)", store)
                        + state.count("SELECT COUNT(*) FROM flash_sale_records fr "
                        + "LEFT JOIN orders o ON o.id = fr.order_id AND o.store_id = fr.store_id "
                        + "WHERE fr.store_id = ? AND fr.order_id IS NOT NULL AND o.id IS NULL",
                        store)));
        checks.add(state.violationCheck("marketing.flash_record_status_valid",
                "flash_sale_records status/quantity valid",
                state.count("SELECT COUNT(*) FROM flash_sale_records WHERE store_id = ? AND ("
                        + "quantity <= 0 OR status NOT IN ('PENDING_ORDER','ORDER_CREATED','PAID',"
                        + "'FAILED','EXPIRED','CANCELLED'))", store)));
        return checks;
    }

    private String hashParams(String paramsJson) {
        try {
            JsonNode node = mapper.readTree(paramsJson);
            return JsonCanonicalizer.sha256Hex(node);
        } catch (Exception ex) {
            try {
                return JsonCanonicalizer.sha256Hex(paramsJson);
            } catch (Exception inner) {
                return null;
            }
        }
    }

    public List<EvalCheck> ads(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        checks.add(state.violationCheck("ads.campaign_budget_and_target_nonnegative",
                "campaign budget_cents/target_roas >= 0",
                state.count("SELECT COUNT(*) FROM ad_campaigns WHERE store_id = ? AND "
                        + "(budget_cents < 0 OR (target_roas IS NOT NULL AND target_roas < 0))",
                        store)));
        checks.add(state.violationCheck("ads.metrics_valid",
                "ad metrics nonnegative and clicks <= impressions",
                state.count("SELECT COUNT(*) FROM ad_metrics_daily WHERE store_id = ? AND "
                        + "(impressions < 0 OR clicks < 0 OR clicks > impressions "
                        + "OR spend_cents < 0 OR conversions < 0 OR revenue_cents < 0)", store)));
        checks.add(state.violationCheck("ads.findings_campaign_exists",
                "ad anomaly findings reference same-store campaign",
                state.count("SELECT COUNT(*) FROM ad_anomaly_findings f LEFT JOIN ad_campaigns c "
                        + "ON c.id = f.campaign_id AND c.store_id = f.store_id "
                        + "WHERE f.store_id = ? AND c.id IS NULL", store)));
        return checks;
    }

    public List<EvalCheck> support(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        checks.add(state.violationCheck("support.closed_ticket_has_closed_at",
                "CLOSED ticket has closed_at",
                state.count("SELECT COUNT(*) FROM support_tickets WHERE store_id = ? "
                        + "AND status = 'CLOSED' AND closed_at IS NULL", store)));
        checks.add(state.violationCheck("support.sent_message_has_sent_at",
                "SENT message has sent_at",
                state.count("SELECT COUNT(*) FROM support_messages WHERE store_id = ? "
                        + "AND status = 'SENT' AND sent_at IS NULL", store)));
        checks.add(state.violationCheck("support.message_ticket_same_store",
                "message belongs to same-store ticket",
                state.count("SELECT COUNT(*) FROM support_messages m LEFT JOIN support_tickets t "
                        + "ON t.id = m.ticket_id AND t.store_id = m.store_id "
                        + "WHERE m.store_id = ? AND t.id IS NULL", store)));
        return checks;
    }

    public List<EvalCheck> anomalies(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        checks.add(state.violationCheck("anomalies.closed_ticket_has_closed_at",
                "CLOSED anomaly ticket has closed_at",
                state.count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? "
                        + "AND status = 'CLOSED' AND closed_at IS NULL", store)));
        checks.add(state.violationCheck("anomalies.executed_action_has_executed_at",
                "EXECUTED anomaly action has executed_at",
                state.count("SELECT COUNT(*) FROM anomaly_actions WHERE store_id = ? "
                        + "AND status = 'EXECUTED' AND executed_at IS NULL", store)));
        checks.add(state.violationCheck("anomalies.action_approval_exists",
                "anomaly action approval_id references same-store approval",
                state.count("SELECT COUNT(*) FROM anomaly_actions aa LEFT JOIN approval_requests a "
                        + "ON a.id = aa.approval_id AND a.store_id = aa.store_id "
                        + "WHERE aa.store_id = ? AND aa.approval_id IS NOT NULL AND a.id IS NULL",
                        store)));
        return checks;
    }

    public List<EvalCheck> marketing(EvalVerifierContext ctx) {
        List<EvalCheck> checks = new ArrayList<>();
        String store = ctx.storeId();
        checks.add(state.violationCheck("marketing.coupon_constraints",
                "coupon quantity/limit/window constraints",
                state.count("SELECT COUNT(*) FROM coupons WHERE store_id = ? AND ("
                        + "total_quantity < 0 OR claimed_quantity < 0 "
                        + "OR claimed_quantity > total_quantity OR per_user_limit < 1 "
                        + "OR claim_end_at < claim_start_at OR use_end_at < use_start_at "
                        + "OR threshold_cents < 0 OR discount_amount_cents < 0 "
                        + "OR discount_rate_bps < 0 OR (max_discount_cents IS NOT NULL "
                        + "AND max_discount_cents < 0))", store)));
        checks.add(state.violationCheck("marketing.flash_constraints",
                "flash item stock bounds and activity time ordering",
                state.count("SELECT COUNT(*) FROM flash_sale_items i JOIN flash_sale_activities a "
                        + "ON a.id = i.activity_id AND a.store_id = i.store_id "
                        + "WHERE i.store_id = ? AND (i.activity_stock <= 0 "
                        + "OR i.remaining_stock < 0 OR i.remaining_stock > i.activity_stock "
                        + "OR i.per_user_limit < 1 OR i.sale_price_cents < 0 "
                        + "OR a.end_at <= a.start_at)", store)));
        checks.add(state.violationCheck("marketing.user_coupon_constraints",
                "user_coupons claim_no >= 1 and valid status",
                state.count("SELECT COUNT(*) FROM user_coupons WHERE store_id = ? "
                        + "AND (claim_no < 1 OR status NOT IN ('UNUSED','LOCKED','USED','EXPIRED'))",
                        store)));
        return checks;
    }
}
