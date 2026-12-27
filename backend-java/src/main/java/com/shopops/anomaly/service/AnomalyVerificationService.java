package com.shopops.anomaly.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.anomaly.repository.AnomalyRepository;
import com.shopops.anomaly.repository.AnomalyRows.TicketRow;
import com.shopops.anomaly.service.AnomalyConfigService.AnomalyConfig;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.support.OpsSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Deterministic read-only verification of a current anomaly condition against business state. */
@Service
public class AnomalyVerificationService {
    private final JdbcTemplate jdbcTemplate;
    private final AnomalyRepository anomalyRepository;
    private final AnomalyConfigService configService;
    private final OpsSupport support;
    private final ObjectMapper objectMapper;

    public AnomalyVerificationService(JdbcTemplate jdbcTemplate, AnomalyRepository anomalyRepository,
                                      AnomalyConfigService configService, OpsSupport support,
                                      ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.anomalyRepository = anomalyRepository;
        this.configService = configService;
        this.support = support;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> verify(String userId, String storeId, String anomalyIdRaw) {
        support.requireRead(userId, storeId);
        String anomalyId = OpsSupport.requireUuid(anomalyIdRaw, "anomaly_id");
        TicketRow ticket = anomalyRepository.findById(anomalyId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "异常工单不存在"));
        if (!storeId.equals(ticket.storeId())) {
            support.crossStore(userId, ticket.storeId(), "anomaly_belongs_to_other_store",
                    "/api/internal/tools/invoke");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        AnomalyConfig config = configService.load(storeId);
        Verification verification = switch (ticket.anomalyType()) {
            case "LATE_SHIPMENT" -> verifyLateShipment(ticket, config, now);
            case "LOGISTICS_STALLED" -> verifyLogisticsStalled(ticket, config, now);
            case "REFUND_SURGE" -> verifyRefundSurge(storeId, config, now);
            case "AMOUNT_MISMATCH" -> verifyAmountMismatch(ticket);
            case "STATE_INCONSISTENCY" -> verifyStateInconsistency(ticket);
            case "PAYMENT_EXCEPTION" -> verifyPaymentException(ticket);
            default -> new Verification(false, false, List.of(check("supported_type", false,
                    "SUPPORTED", ticket.anomalyType())), new LinkedHashMap<>());
        };
        boolean verified = verification.targetExists() && !verification.conditionActive();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("anomaly_id", ticket.id());
        data.put("anomaly_type", ticket.anomalyType());
        data.put("scope_type", ticket.scopeType());
        data.put("scope_id", ticket.scopeId());
        if (ticket.orderId() != null) {
            data.put("order_id", ticket.orderId());
        }
        data.put("ticket_status", ticket.status());
        data.put("verified", verified);
        data.put("condition_active", verification.conditionActive());
        data.put("anomaly_active", verification.conditionActive());
        data.put("result", verified ? "VERIFIED" : "NOT_VERIFIED");
        data.put("checks", verification.checks());
        data.put("evidence", verification.evidence());
        data.put("ticket_evidence", readJson(ticket.evidenceJson()));
        data.put("threshold_version", config.thresholdVersion());
        data.put("checked_at", OpsSupport.instant(now));
        return data;
    }

    private Verification verifyLateShipment(TicketRow ticket, AnomalyConfig config,
                                            LocalDateTime now) {
        Map<String, Object> order = first(jdbcTemplate.queryForList(
                "SELECT id, status, paid_at, shipped_at, payable_cents FROM orders "
                        + "WHERE id = ? AND store_id = ?", ticket.orderId(), ticket.storeId()));
        List<Map<String, Object>> checks = new ArrayList<>();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("late_shipment_hours", config.lateShipmentHours());
        if (order == null) {
            checks.add(check("order_exists", false, true, false));
            return new Verification(false, false, checks, evidence);
        }
        LocalDateTime paidAt = dateTime(order.get("paid_at"));
        LocalDateTime shippedAt = dateTime(order.get("shipped_at"));
        String status = String.valueOf(order.get("status"));
        double elapsed = paidAt == null ? 0.0
                : Math.max(0.0, Duration.between(paidAt, now).toMinutes() / 60.0);
        boolean active = "PAID".equals(status) && paidAt != null && shippedAt == null
                && elapsed >= config.lateShipmentHours();
        checks.add(check("order_exists", true, true, true));
        checks.add(check("shipped", shippedAt != null, true, shippedAt != null));
        checks.add(check("within_ship_window", !active, true, !active));
        evidence.put("order_id", order.get("id"));
        evidence.put("order_status", status);
        evidence.put("paid_at", instant(paidAt));
        evidence.put("shipped_at", instant(shippedAt));
        evidence.put("elapsed_hours", elapsed);
        evidence.put("payable_cents", number(order.get("payable_cents")));
        return new Verification(true, active, checks, evidence);
    }

    private Verification verifyLogisticsStalled(TicketRow ticket, AnomalyConfig config,
                                               LocalDateTime now) {
        Map<String, Object> order = first(jdbcTemplate.queryForList(
                "SELECT id, status FROM orders WHERE id = ? AND store_id = ?",
                ticket.orderId(), ticket.storeId()));
        List<Map<String, Object>> checks = new ArrayList<>();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("logistics_stall_hours", config.logisticsStallHours());
        if (order == null) {
            checks.add(check("order_exists", false, true, false));
            return new Verification(false, false, checks, evidence);
        }
        String orderStatus = String.valueOf(order.get("status"));
        List<Map<String, Object>> logistics = jdbcTemplate.queryForList(
                "SELECT l.id, l.tracking_no, l.status, l.shipped_at, l.created_at, "
                        + "COALESCE((SELECT MAX(e.event_time) FROM logistics_events e "
                        + "WHERE e.logistics_id = l.id), l.shipped_at, l.created_at) AS last_time "
                        + "FROM logistics l WHERE l.store_id = ? AND l.order_id = ? "
                        + "AND l.shipment_type = 'ORIGINAL' ORDER BY l.created_at ASC",
                ticket.storeId(), ticket.orderId());
        boolean active = false;
        double maxElapsed = 0.0;
        String latestStatus = null;
        for (Map<String, Object> row : logistics) {
            latestStatus = String.valueOf(row.get("status"));
            LocalDateTime lastTime = dateTime(row.get("last_time"));
            double elapsed = lastTime == null ? 0.0
                    : Math.max(0.0, Duration.between(lastTime, now).toMinutes() / 60.0);
            if (!"DELIVERED".equals(latestStatus)
                    && ("PAID".equals(orderStatus) || "SHIPPED".equals(orderStatus))
                    && elapsed > config.logisticsStallHours()) {
                active = true;
            }
            if (elapsed > maxElapsed) {
                maxElapsed = elapsed;
            }
            evidence.put("logistics_id", row.get("id"));
            evidence.put("tracking_no", row.get("tracking_no"));
            evidence.put("last_time", instant(lastTime));
        }
        checks.add(check("order_exists", true, true, true));
        checks.add(check("logistics_not_stalled", !active, true, !active));
        evidence.put("order_status", orderStatus);
        evidence.put("logistics_status", latestStatus);
        evidence.put("elapsed_hours", maxElapsed);
        return new Verification(true, active, checks, evidence);
    }

    private Verification verifyRefundSurge(String storeId, AnomalyConfig config,
                                           LocalDateTime now) {
        LocalDateTime windowStart = now.minusHours(config.refundSurgeWindowHours());
        LocalDateTime baselineStart = windowStart.minusDays(config.refundSurgeBaselineDays());
        long paidOrders = countOrdersPaid(storeId, windowStart, now);
        long baselinePaid = countOrdersPaid(storeId, baselineStart, windowStart);
        long refundedOrders = countRefunds(storeId, windowStart, now, true);
        long baselineRefunds = countRefunds(storeId, baselineStart, windowStart, true);
        long refundAmount = sumRefundAmount(storeId, windowStart, now);
        double rate = paidOrders > 0 ? refundedOrders / (double) paidOrders : 0.0;
        double baselineRate = baselinePaid > 0 ? baselineRefunds / (double) baselinePaid : 0.0;
        double effectiveBaseline = Math.max(baselineRate,
                config.refundSurgeBaselineMinRate().doubleValue());
        double ratioThreshold = config.refundSurgeRatio().doubleValue();
        double rateThreshold = config.refundSurgeRate().doubleValue();
        boolean rateSurge = paidOrders >= config.refundSurgeMinPaidOrders() && paidOrders > 0
                && rate >= rateThreshold && rate >= effectiveBaseline * ratioThreshold;
        boolean countSurge = refundedOrders >= config.refundSurgeMinPaidOrders()
                && refundedOrders > baselineRefunds;
        boolean active = rateSurge || countSurge;
        List<Map<String, Object>> checks = new ArrayList<>();
        checks.add(check("refund_rate_below_threshold", !rateSurge, false, !rateSurge));
        checks.add(check("refund_count_not_surging", !countSurge, false, !countSurge));
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("window_hours", config.refundSurgeWindowHours());
        evidence.put("window_start", OpsSupport.instant(windowStart));
        evidence.put("paid_orders", paidOrders);
        evidence.put("refunded_orders", refundedOrders);
        evidence.put("refund_rate", rate);
        evidence.put("baseline_paid_orders", baselinePaid);
        evidence.put("baseline_refunded_orders", baselineRefunds);
        evidence.put("baseline_rate", baselineRate);
        evidence.put("effective_baseline_rate", effectiveBaseline);
        evidence.put("threshold_rate", rateThreshold);
        evidence.put("threshold_ratio", ratioThreshold);
        evidence.put("min_paid_orders", config.refundSurgeMinPaidOrders());
        evidence.put("total_refund_amount_cents", refundAmount);
        return new Verification(true, active, checks, evidence);
    }

    private Verification verifyAmountMismatch(TicketRow ticket) {
        Map<String, Object> order = first(jdbcTemplate.queryForList(
                "SELECT id, total_item_cents, discount_cents, freight_cents, payable_cents "
                        + "FROM orders WHERE id = ? AND store_id = ?",
                ticket.orderId(), ticket.storeId()));
        List<Map<String, Object>> checks = new ArrayList<>();
        Map<String, Object> evidence = new LinkedHashMap<>();
        if (order == null) {
            checks.add(check("order_exists", false, true, false));
            return new Verification(false, false, checks, evidence);
        }
        long total = number(order.get("total_item_cents"));
        long discount = number(order.get("discount_cents"));
        long freight = number(order.get("freight_cents"));
        long payable = number(order.get("payable_cents"));
        List<Map<String, Object>> items = jdbcTemplate.queryForList(
                "SELECT id, unit_price_cents, quantity, line_amount_cents, discount_share_cents, "
                        + "paid_amount_cents FROM order_items WHERE order_id = ? AND store_id = ?",
                ticket.orderId(), ticket.storeId());
        long itemTotal = 0L;
        List<String> violations = new ArrayList<>();
        for (Map<String, Object> item : items) {
            long unit = number(item.get("unit_price_cents"));
            long qty = number(item.get("quantity"));
            long line = number(item.get("line_amount_cents"));
            long share = number(item.get("discount_share_cents"));
            long paid = number(item.get("paid_amount_cents"));
            itemTotal += line;
            if (line != unit * qty) {
                violations.add("LINE_AMOUNT_MISMATCH:" + item.get("id"));
            }
            if (paid != line - share) {
                violations.add("PAID_AMOUNT_MISMATCH:" + item.get("id"));
            }
        }
        if (total != itemTotal) {
            violations.add("ORDER_TOTAL_ITEM_MISMATCH");
        }
        long expectedPayable = total - discount + freight;
        if (payable != expectedPayable) {
            violations.add("PAYABLE_AMOUNT_MISMATCH");
        }
        boolean active = !violations.isEmpty();
        checks.add(check("order_exists", true, true, true));
        checks.add(check("amounts_consistent", !active, true, !active));
        evidence.put("violations", List.copyOf(new LinkedHashSet<>(violations)));
        evidence.put("total_item_cents", total);
        evidence.put("computed_item_total_cents", itemTotal);
        evidence.put("discount_cents", discount);
        evidence.put("freight_cents", freight);
        evidence.put("payable_cents", payable);
        evidence.put("expected_payable_cents", expectedPayable);
        evidence.put("item_count", items.size());
        return new Verification(true, active, checks, evidence);
    }

    private Verification verifyStateInconsistency(TicketRow ticket) {
        List<Map<String, Object>> checks = new ArrayList<>();
        Map<String, Object> evidence = new LinkedHashMap<>();
        if ("PRODUCT".equals(ticket.scopeType())) {
            Map<String, Object> product = first(jdbcTemplate.queryForList(
                    "SELECT id, status, current_version_no FROM products "
                            + "WHERE id = ? AND store_id = ?",
                    ticket.scopeId(), ticket.storeId()));
            if (product == null) {
                checks.add(check("product_exists", false, true, false));
                return new Verification(false, false, checks, evidence);
            }
            Map<String, Object> skuStats = jdbcTemplate.queryForMap(
                    "SELECT COUNT(*) AS active_skus, "
                            + "COALESCE(SUM(CASE WHEN i.id IS NULL THEN 1 ELSE 0 END), 0) AS missing_inventory "
                            + "FROM product_skus s LEFT JOIN inventory i ON i.sku_id = s.id "
                            + "AND i.store_id = s.store_id WHERE s.store_id = ? AND s.product_id = ? "
                            + "AND s.status = 'ACTIVE' AND s.deleted_at IS NULL",
                    ticket.storeId(), ticket.scopeId());
            long activeSkus = number(skuStats.get("active_skus"));
            long missingInventory = number(skuStats.get("missing_inventory"));
            long versionNo = number(product.get("current_version_no"));
            List<String> violations = new ArrayList<>();
            if (activeSkus == 0) {
                violations.add("NO_ACTIVE_SKU");
            }
            if (missingInventory > 0) {
                violations.add("MISSING_INVENTORY");
            }
            if (versionNo <= 0) {
                violations.add("INVALID_CURRENT_VERSION");
            }
            boolean active = !violations.isEmpty();
            checks.add(check("product_exists", true, true, true));
            checks.add(check("product_state_consistent", !active, true, !active));
            evidence.put("product_id", ticket.scopeId());
            evidence.put("product_status", product.get("status"));
            evidence.put("violations", violations);
            evidence.put("active_sku_count", activeSkus);
            evidence.put("missing_inventory_count", missingInventory);
            evidence.put("current_version_no", versionNo);
            return new Verification(true, active, checks, evidence);
        }
        Map<String, Object> order = first(jdbcTemplate.queryForList(
                "SELECT id, status, payable_cents, refunded_cents, shipped_at, delivered_at, "
                        + "completed_at, cancelled_at FROM orders WHERE id = ? AND store_id = ?",
                ticket.orderId(), ticket.storeId()));
        if (order == null) {
            checks.add(check("order_exists", false, true, false));
            return new Verification(false, false, checks, evidence);
        }
        String status = String.valueOf(order.get("status"));
        List<Map<String, Object>> payments = jdbcTemplate.queryForList(
                "SELECT id, status FROM payments WHERE order_id = ? AND store_id = ? "
                        + "ORDER BY attempt_no DESC, created_at DESC",
                ticket.orderId(), ticket.storeId());
        String paymentStatus = payments.isEmpty() ? null
                : String.valueOf(payments.get(0).get("status"));
        Integer logisticsCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM logistics WHERE order_id = ? AND store_id = ? "
                        + "AND shipment_type = 'ORIGINAL'", Integer.class,
                ticket.orderId(), ticket.storeId());
        List<String> violations = new ArrayList<>();
        if (List.of("PAID", "SHIPPED", "DELIVERED", "COMPLETED").contains(status)
                && paymentStatus != null && !"SUCCEEDED".equals(paymentStatus)) {
            violations.add("PAYMENT_NOT_SUCCEEDED");
        }
        if ("PENDING_PAYMENT".equals(status) && "SUCCEEDED".equals(paymentStatus)) {
            violations.add("PAYMENT_SUCCEEDED_BUT_PENDING");
        }
        if ("SHIPPED".equals(status) && order.get("shipped_at") == null) {
            violations.add("MISSING_SHIPPED_AT");
        }
        if ("SHIPPED".equals(status) && (logisticsCount == null || logisticsCount == 0)) {
            violations.add("MISSING_LOGISTICS");
        }
        if (("DELIVERED".equals(status) || "COMPLETED".equals(status))
                && order.get("delivered_at") == null) {
            violations.add("MISSING_DELIVERED_AT");
        }
        if ("COMPLETED".equals(status) && order.get("completed_at") == null) {
            violations.add("MISSING_COMPLETED_AT");
        }
        boolean active = !violations.isEmpty();
        checks.add(check("order_exists", true, true, true));
        checks.add(check("order_state_consistent", !active, true, !active));
        evidence.put("order_id", order.get("id"));
        evidence.put("order_status", status);
        evidence.put("payment_status", paymentStatus);
        evidence.put("logistics_count", logisticsCount);
        evidence.put("violations", violations);
        evidence.put("amount_cents", number(order.get("payable_cents")));
        return new Verification(true, active, checks, evidence);
    }

    private Verification verifyPaymentException(TicketRow ticket) {
        Map<String, Object> order = first(jdbcTemplate.queryForList(
                "SELECT id, status, payable_cents FROM orders WHERE id = ? AND store_id = ?",
                ticket.orderId(), ticket.storeId()));
        List<Map<String, Object>> checks = new ArrayList<>();
        Map<String, Object> evidence = new LinkedHashMap<>();
        if (order == null) {
            checks.add(check("order_exists", false, true, false));
            return new Verification(false, false, checks, evidence);
        }
        String orderStatus = String.valueOf(order.get("status"));
        List<Map<String, Object>> payments = jdbcTemplate.queryForList(
                "SELECT id, status, attempt_no, amount_cents FROM payments "
                        + "WHERE order_id = ? AND store_id = ? "
                        + "ORDER BY attempt_no DESC, created_at DESC",
                ticket.orderId(), ticket.storeId());
        String latestStatus = payments.isEmpty() ? null
                : String.valueOf(payments.get(0).get("status"));
        boolean paid = List.of("PAID", "SHIPPED", "DELIVERED", "COMPLETED").contains(orderStatus)
                || "SUCCEEDED".equals(latestStatus);
        boolean active = !paid && ("FAILED".equals(latestStatus) || "TIMEOUT".equals(latestStatus));
        checks.add(check("order_exists", true, true, true));
        checks.add(check("payment_recovered", !active, true, !active));
        evidence.put("order_status", orderStatus);
        evidence.put("latest_payment_status", latestStatus);
        evidence.put("payment_count", payments.size());
        if (!payments.isEmpty()) {
            evidence.put("payment_id", payments.get(0).get("id"));
            evidence.put("attempt_no", payments.get(0).get("attempt_no"));
            evidence.put("amount_cents", number(payments.get(0).get("amount_cents")));
        }
        evidence.put("payable_cents", number(order.get("payable_cents")));
        return new Verification(true, active, checks, evidence);
    }

    private long countOrdersPaid(String storeId, LocalDateTime from, LocalDateTime to) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE store_id = ? AND paid_at IS NOT NULL "
                        + "AND paid_at >= ? AND paid_at < ?",
                Long.class, storeId, Timestamp.valueOf(from), Timestamp.valueOf(to));
        return value == null ? 0L : value;
    }

    private long countRefunds(String storeId, LocalDateTime from, LocalDateTime to,
                              boolean distinctOrders) {
        String sql = "SELECT COUNT(" + (distinctOrders ? "DISTINCT order_id" : "1")
                + ") FROM refunds WHERE store_id = ? "
                + "AND status IN ('PENDING_APPROVAL','APPROVED','AWAITING_RETURN','INSPECTING','REFUNDING','SUCCEEDED') "
                + "AND COALESCE(completed_at, updated_at) >= ? "
                + "AND COALESCE(completed_at, updated_at) < ?";
        Long value = jdbcTemplate.queryForObject(sql, Long.class, storeId,
                Timestamp.valueOf(from), Timestamp.valueOf(to));
        return value == null ? 0L : value;
    }

    private long sumRefundAmount(String storeId, LocalDateTime from, LocalDateTime to) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount_cents), 0) FROM refunds WHERE store_id = ? "
                        + "AND status IN ('PENDING_APPROVAL','APPROVED','AWAITING_RETURN','INSPECTING','REFUNDING','SUCCEEDED') "
                        + "AND COALESCE(completed_at, updated_at) >= ? "
                        + "AND COALESCE(completed_at, updated_at) < ?",
                Long.class, storeId, Timestamp.valueOf(from), Timestamp.valueOf(to));
        return value == null ? 0L : value;
    }

    private static Map<String, Object> check(String name, boolean passed, Object expected,
                                             Object actual) {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("name", name);
        check.put("passed", passed);
        check.put("expected", expected);
        check.put("actual", actual);
        return check;
    }

    private static Map<String, Object> first(List<Map<String, Object>> rows) {
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static LocalDateTime dateTime(Object value) {
        if (value instanceof Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt;
        }
        return null;
    }

    private static String instant(LocalDateTime value) {
        return value == null ? null : OpsSupport.instant(value);
    }

    private static long number(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    private JsonNode readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            return null;
        }
    }

    private record Verification(boolean targetExists, boolean conditionActive,
                                List<Map<String, Object>> checks,
                                Map<String, Object> evidence) {
    }
}
