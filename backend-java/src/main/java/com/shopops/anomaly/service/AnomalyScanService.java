package com.shopops.anomaly.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.anomaly.repository.AnomalyRepository;
import com.shopops.anomaly.repository.AnomalyRows.TicketRow;
import com.shopops.anomaly.service.AnomalyConfigService.AnomalyConfig;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import com.shopops.store.dto.OperationAcceptedResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T17 deterministic §5.7 anomaly scan and anomaly_tickets upsert. */
@Service
public class AnomalyScanService {
    public static final Set<String> SCOPES = Set.of("ORDER", "PRODUCT", "STORE");

    private final JdbcTemplate jdbcTemplate;
    private final AnomalyRepository anomalyRepository;
    private final AnomalyConfigService configService;
    private final OpsSupport support;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public AnomalyScanService(JdbcTemplate jdbcTemplate, AnomalyRepository anomalyRepository,
                              AnomalyConfigService configService, OpsSupport support,
                              SecurityAuditService securityAuditService,
                              OutboxEventService outboxEventService, ObjectMapper objectMapper,
                              PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.anomalyRepository = anomalyRepository;
        this.configService = configService;
        this.support = support;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public OperationAcceptedResponse scan(String userId, String storeId, String scopeRaw) {
        support.requireWriteRole(userId, storeId);
        String scope = OpsSupport.validateEnum(scopeRaw, "scope", SCOPES, true);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String operationId = UuidV7.nextString();
        transactionTemplate.executeWithoutResult(tx -> scanInTx(userId, storeId, scope, operationId, now));
        return new OperationAcceptedResponse(operationId, "ACCEPTED");
    }

    private void scanInTx(String userId, String storeId, String scope, String operationId,
                          LocalDateTime now) {
        AnomalyConfig config = configService.load(storeId);
        Map<String, Detection> detections = new LinkedHashMap<>();
        if (scope == null || "ORDER".equals(scope)) {
            lateShipment(storeId, config, now, detections);
            logisticsStalled(storeId, config, now, detections);
            amountMismatch(storeId, config, now, detections);
            stateInconsistencyOrders(storeId, config, now, detections);
            paymentException(storeId, config, now, detections);
        }
        if (scope == null || "PRODUCT".equals(scope)) {
            stateInconsistencyProducts(storeId, config, now, detections);
        }
        if (scope == null || "STORE".equals(scope)) {
            refundSurge(storeId, config, now, detections);
        }
        int created = 0;
        int updated = 0;
        for (Detection detection : detections.values()) {
            String activeKey = detection.anomalyType() + ":" + detection.scopeType() + ":"
                    + detection.scopeId();
            String evidenceJson = toJson(detection.evidence());
            TicketRow existing = anomalyRepository.findByActiveKey(activeKey).orElse(null);
            if (existing != null) {
                anomalyRepository.updateDetected(existing.id(), detection.riskLevel(),
                        detection.priority(), evidenceJson, now);
                updated++;
            } else {
                String ticketId = UuidV7.nextString();
                anomalyRepository.insertOpen(ticketId, storeId, detection.anomalyType(),
                        detection.scopeType(), detection.scopeId(), detection.orderId(),
                        detection.riskLevel(), detection.priority(), activeKey, evidenceJson, now);
                created++;
                Map<String, Object> after = new LinkedHashMap<>();
                after.put("anomaly_ticket_id", ticketId);
                after.put("anomaly_type", detection.anomalyType());
                after.put("scope_type", detection.scopeType());
                after.put("scope_id", detection.scopeId());
                after.put("order_id", detection.orderId());
                after.put("risk_level", detection.riskLevel());
                after.put("priority", detection.priority());
                after.put("calculated_at", OpsSupport.instant(now));
                securityAuditService.recordStore(storeId, "SYSTEM", null,
                        OpsSupport.SOURCE_ANOMALY_SCAN, "ANOMALY_TICKET", ticketId,
                        "ANOMALY_DETECTED", null, after);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("anomaly_ticket_id", ticketId);
                payload.put("anomaly_type", detection.anomalyType());
                payload.put("scope_type", detection.scopeType());
                payload.put("scope_id", detection.scopeId());
                payload.put("risk_level", detection.riskLevel());
                outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                        "anomaly.detected", storeId, "ANOMALY_TICKET", ticketId, 1L, payload,
                        null));
            }
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("scan_id", operationId);
        after.put("scope", scope == null ? "ALL" : scope);
        after.put("detected", detections.size());
        after.put("created", created);
        after.put("updated", updated);
        after.put("threshold_version", config.thresholdVersion());
        after.put("calculated_at", OpsSupport.instant(now));
        securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                "ANOMALY_SCAN", operationId, "ANOMALY_SCAN_EXECUTED", null, after);
    }

    private void lateShipment(String storeId, AnomalyConfig config, LocalDateTime now,
                              Map<String, Detection> out) {
        LocalDateTime cutoff = now.minusHours(config.lateShipmentHours());
        List<Map<String, Object>> orders = jdbcTemplate.queryForList(
                "SELECT id, payable_cents, paid_at FROM orders WHERE store_id = ? AND status = 'PAID' "
                        + "AND shipped_at IS NULL AND paid_at IS NOT NULL AND paid_at <= ?",
                storeId, Timestamp.valueOf(cutoff));
        for (Map<String, Object> order : orders) {
            String orderId = String.valueOf(order.get("id"));
            LocalDateTime paidAt = toDateTime(order.get("paid_at"));
            if (paidAt == null) {
                continue;
            }
            double hours = Duration.between(paidAt, now).toMinutes() / 60.0;
            long amount = number(order.get("payable_cents"));
            Risk risk = classify(config, amount, 1, hours);
            Map<String, Object> evidence = baseEvidence("LATE_SHIPMENT", "ORDER", orderId, orderId,
                    config, now);
            evidence.put("order_status", "PAID");
            evidence.put("paid_at", OpsSupport.instant(paidAt));
            evidence.put("shipped_at", null);
            evidence.put("elapsed_hours", hours);
            evidence.put("threshold_hours", config.lateShipmentHours());
            evidence.put("amount_cents", amount);
            add(out, new Detection("LATE_SHIPMENT", "ORDER", orderId, orderId, risk.risk(),
                    risk.priority(), evidence));
        }
    }

    private void logisticsStalled(String storeId, AnomalyConfig config, LocalDateTime now,
                                  Map<String, Detection> out) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT l.id AS logistics_id, l.order_id, l.tracking_no, l.status AS logistics_status, "
                        + "l.shipped_at, l.created_at AS logistics_created, o.payable_cents, o.status AS order_status, "
                        + "COALESCE((SELECT MAX(e.event_time) FROM logistics_events e "
                        + "WHERE e.logistics_id = l.id), l.shipped_at, l.created_at) AS last_time "
                        + "FROM logistics l JOIN orders o ON o.id = l.order_id AND o.store_id = l.store_id "
                        + "WHERE l.store_id = ? AND l.status <> 'DELIVERED' "
                        + "AND o.status IN ('PAID','SHIPPED')", storeId);
        for (Map<String, Object> row : rows) {
            LocalDateTime lastTime = toDateTime(row.get("last_time"));
            if (lastTime == null) {
                continue;
            }
            double hours = Duration.between(lastTime, now).toMinutes() / 60.0;
            if (hours <= config.logisticsStallHours()) {
                continue;
            }
            String orderId = String.valueOf(row.get("order_id"));
            long amount = number(row.get("payable_cents"));
            Risk risk = classify(config, amount, 1, hours);
            Map<String, Object> evidence = baseEvidence("LOGISTICS_STALLED", "ORDER", orderId,
                    orderId, config, now);
            evidence.put("logistics_id", row.get("logistics_id"));
            evidence.put("tracking_no", row.get("tracking_no"));
            evidence.put("logistics_status", row.get("logistics_status"));
            evidence.put("order_status", row.get("order_status"));
            evidence.put("last_time", OpsSupport.instant(lastTime));
            evidence.put("elapsed_hours", hours);
            evidence.put("threshold_hours", config.logisticsStallHours());
            evidence.put("amount_cents", amount);
            Detection candidate = new Detection("LOGISTICS_STALLED", "ORDER", orderId, orderId,
                    risk.risk(), risk.priority(), evidence);
            String key = "LOGISTICS_STALLED:ORDER:" + orderId;
            Detection current = out.get(key);
            if (current == null || hoursOf(current) < hours) {
                out.put(key, candidate);
            }
        }
    }

    private void refundSurge(String storeId, AnomalyConfig config, LocalDateTime now,
                             Map<String, Detection> out) {
        LocalDateTime windowStart = now.minusHours(config.refundSurgeWindowHours());
        LocalDateTime baselineStart = windowStart.minusDays(config.refundSurgeBaselineDays());
        long paidOrders = countOrdersPaid(storeId, windowStart, now);
        long baselinePaid = countOrdersPaid(storeId, baselineStart, windowStart);
        long refundedOrders = countRefundsWindow(storeId, windowStart, now, true);
        long baselineRefunds = countRefundsWindow(storeId, baselineStart, windowStart, true);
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
        if (!rateSurge && !countSurge) {
            return;
        }
        Risk risk = classify(config, refundAmount, refundedOrders,
                config.refundSurgeWindowHours());
        Map<String, Object> evidence = baseEvidence("REFUND_SURGE", "STORE", storeId, null,
                config, now);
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
        evidence.put("surge_basis", rateSurge ? "RATE" : "COUNT");
        evidence.put("refunded_order_count_surge", countSurge);
        add(out, new Detection("REFUND_SURGE", "STORE", storeId, null, risk.risk(),
                risk.priority(), evidence));
    }

    private long countOrdersPaid(String storeId, LocalDateTime from, LocalDateTime to) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE store_id = ? AND paid_at IS NOT NULL "
                        + "AND paid_at >= ? AND paid_at < ?",
                Long.class, storeId, Timestamp.valueOf(from), Timestamp.valueOf(to));
        return value == null ? 0L : value;
    }

    private long countRefundsWindow(String storeId, LocalDateTime from, LocalDateTime to,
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

    private void amountMismatch(String storeId, AnomalyConfig config, LocalDateTime now,
                                Map<String, Detection> out) {
        List<Map<String, Object>> orders = jdbcTemplate.queryForList(
                "SELECT id, total_item_cents, discount_cents, freight_cents, payable_cents "
                        + "FROM orders WHERE store_id = ?", storeId);
        for (Map<String, Object> order : orders) {
            String orderId = String.valueOf(order.get("id"));
            long total = number(order.get("total_item_cents"));
            long discount = number(order.get("discount_cents"));
            long freight = number(order.get("freight_cents"));
            long payable = number(order.get("payable_cents"));
            List<Map<String, Object>> items = jdbcTemplate.queryForList(
                    "SELECT unit_price_cents, quantity, line_amount_cents, discount_share_cents, "
                            + "paid_amount_cents FROM order_items WHERE order_id = ? AND store_id = ?",
                    orderId, storeId);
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
                    violations.add("LINE_AMOUNT_MISMATCH");
                }
                if (paid != line - share) {
                    violations.add("PAID_AMOUNT_MISMATCH");
                }
            }
            if (total != itemTotal) {
                violations.add("ORDER_TOTAL_ITEM_MISMATCH");
            }
            long expectedPayable = total - discount + freight;
            if (payable != expectedPayable) {
                violations.add("PAYABLE_AMOUNT_MISMATCH");
            }
            if (violations.isEmpty()) {
                continue;
            }
            Risk risk = classify(config, payable, 1, 0);
            Map<String, Object> evidence = baseEvidence("AMOUNT_MISMATCH", "ORDER", orderId,
                    orderId, config, now);
            evidence.put("violations", new ArrayList<>(new LinkedHashSet<>(violations)));
            evidence.put("total_item_cents", total);
            evidence.put("computed_item_total_cents", itemTotal);
            evidence.put("discount_cents", discount);
            evidence.put("freight_cents", freight);
            evidence.put("payable_cents", payable);
            evidence.put("expected_payable_cents", expectedPayable);
            evidence.put("item_count", items.size());
            add(out, new Detection("AMOUNT_MISMATCH", "ORDER", orderId, orderId, risk.risk(),
                    risk.priority(), evidence));
        }
    }

    private void stateInconsistencyOrders(String storeId, AnomalyConfig config, LocalDateTime now,
                                          Map<String, Detection> out) {
        Map<String, String> paymentByOrder = new HashMap<>();
        for (Map<String, Object> payment : jdbcTemplate.queryForList(
                "SELECT order_id, status FROM payments WHERE store_id = ?", storeId)) {
            paymentByOrder.put(String.valueOf(payment.get("order_id")),
                    String.valueOf(payment.get("status")));
        }
        Set<String> logisticsOrders = new LinkedHashSet<>(jdbcTemplate.queryForList(
                "SELECT DISTINCT order_id FROM logistics WHERE store_id = ?", String.class, storeId));
        List<Map<String, Object>> orders = jdbcTemplate.queryForList(
                "SELECT id, status, payable_cents, refunded_cents, shipped_at, delivered_at, "
                        + "completed_at, cancelled_at FROM orders WHERE store_id = ?", storeId);
        for (Map<String, Object> order : orders) {
            String orderId = String.valueOf(order.get("id"));
            String status = String.valueOf(order.get("status"));
            String paymentStatus = paymentByOrder.get(orderId);
            List<String> violations = new ArrayList<>();
            if (Set.of("PAID", "SHIPPED", "DELIVERED", "COMPLETED").contains(status)
                    && paymentStatus != null && !"SUCCEEDED".equals(paymentStatus)) {
                violations.add("PAYMENT_NOT_SUCCEEDED");
            }
            if ("PENDING_PAYMENT".equals(status) && "SUCCEEDED".equals(paymentStatus)) {
                violations.add("PAYMENT_SUCCEEDED_BUT_PENDING");
            }
            if ("SHIPPED".equals(status) && order.get("shipped_at") == null) {
                violations.add("MISSING_SHIPPED_AT");
            }
            if ("SHIPPED".equals(status) && !logisticsOrders.contains(orderId)) {
                violations.add("MISSING_LOGISTICS");
            }
            if (("DELIVERED".equals(status) || "COMPLETED".equals(status))
                    && order.get("delivered_at") == null) {
                violations.add("MISSING_DELIVERED_AT");
            }
            if ("COMPLETED".equals(status) && order.get("completed_at") == null) {
                violations.add("MISSING_COMPLETED_AT");
            }
            if (violations.isEmpty()) {
                continue;
            }
            long payable = number(order.get("payable_cents"));
            Risk risk = classify(config, payable, 1, 0);
            Map<String, Object> evidence = baseEvidence("STATE_INCONSISTENCY", "ORDER", orderId,
                    orderId, config, now);
            evidence.put("order_status", status);
            evidence.put("payment_status", paymentStatus);
            evidence.put("violations", violations);
            evidence.put("amount_cents", payable);
            add(out, new Detection("STATE_INCONSISTENCY", "ORDER", orderId, orderId, risk.risk(),
                    risk.priority(), evidence));
        }
    }

    private void paymentException(String storeId, AnomalyConfig config, LocalDateTime now,
                                  Map<String, Detection> out) {
        List<Map<String, Object>> payments = jdbcTemplate.queryForList(
                "SELECT p.id AS payment_id, p.order_id, p.status AS payment_status, p.attempt_no, "
                        + "p.amount_cents, o.status AS order_status, o.payable_cents "
                        + "FROM payments p JOIN orders o ON o.id = p.order_id AND o.store_id = p.store_id "
                        + "WHERE p.store_id = ? AND p.status IN ('FAILED','TIMEOUT')", storeId);
        for (Map<String, Object> payment : payments) {
            String orderId = String.valueOf(payment.get("order_id"));
            Map<String, Object> evidence = baseEvidence("PAYMENT_EXCEPTION", "ORDER", orderId,
                    orderId, config, now);
            evidence.put("payment_id", payment.get("payment_id"));
            evidence.put("payment_status", payment.get("payment_status"));
            evidence.put("attempt_no", payment.get("attempt_no"));
            evidence.put("amount_cents", number(payment.get("amount_cents")));
            evidence.put("order_status", payment.get("order_status"));
            evidence.put("payable_cents", number(payment.get("payable_cents")));
            evidence.put("reason", "PAYMENT_STATUS_" + payment.get("payment_status"));
            add(out, new Detection("PAYMENT_EXCEPTION", "ORDER", orderId, orderId, "HIGH", "P1",
                    evidence));
        }
    }

    private void stateInconsistencyProducts(String storeId, AnomalyConfig config, LocalDateTime now,
                                            Map<String, Detection> out) {
        List<Map<String, Object>> products = jdbcTemplate.queryForList(
                "SELECT id, status, current_version_no FROM products WHERE store_id = ? "
                        + "AND status = 'ONLINE' AND deleted_at IS NULL", storeId);
        for (Map<String, Object> product : products) {
            String productId = String.valueOf(product.get("id"));
            Map<String, Object> skuStats = jdbcTemplate.queryForMap(
                    "SELECT COUNT(*) AS active_skus, "
                            + "COALESCE(SUM(CASE WHEN i.id IS NULL THEN 1 ELSE 0 END), 0) AS missing_inventory "
                            + "FROM product_skus s LEFT JOIN inventory i ON i.sku_id = s.id "
                            + "AND i.store_id = s.store_id WHERE s.store_id = ? AND s.product_id = ? "
                            + "AND s.status = 'ACTIVE' AND s.deleted_at IS NULL",
                    storeId, productId);
            long activeSkus = number(skuStats.get("active_skus"));
            long missingInventory = number(skuStats.get("missing_inventory"));
            List<String> violations = new ArrayList<>();
            if (activeSkus == 0) {
                violations.add("NO_ACTIVE_SKU");
            }
            if (missingInventory > 0) {
                violations.add("MISSING_INVENTORY");
            }
            if (number(product.get("current_version_no")) <= 0) {
                violations.add("INVALID_CURRENT_VERSION");
            }
            if (violations.isEmpty()) {
                continue;
            }
            Map<String, Object> evidence = baseEvidence("STATE_INCONSISTENCY", "PRODUCT",
                    productId, null, config, now);
            evidence.put("product_id", productId);
            evidence.put("product_status", product.get("status"));
            evidence.put("violations", violations);
            evidence.put("active_sku_count", activeSkus);
            evidence.put("missing_inventory_count", missingInventory);
            add(out, new Detection("STATE_INCONSISTENCY", "PRODUCT", productId, null, "MEDIUM",
                    "P2", evidence));
        }
    }

    private Map<String, Object> baseEvidence(String anomalyType, String scopeType, String scopeId,
                                             String orderId, AnomalyConfig config,
                                             LocalDateTime now) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("anomaly_type", anomalyType);
        evidence.put("scope_type", scopeType);
        evidence.put("scope_id", scopeId);
        if (orderId != null) {
            evidence.put("order_id", orderId);
        }
        evidence.put("calculated_at", OpsSupport.instant(now));
        evidence.put("threshold_version", config.thresholdVersion());
        return evidence;
    }

    private Risk classify(AnomalyConfig config, long amountCents, long orderCount,
                          double durationHours) {
        if (amountCents >= config.highAmountCents()
                || orderCount >= config.highOrderCount()
                || durationHours >= config.highDurationHours()) {
            return new Risk("HIGH", "P1");
        }
        if (amountCents >= config.mediumAmountCents()
                || orderCount >= config.mediumOrderCount()
                || durationHours >= config.mediumDurationHours()) {
            return new Risk("MEDIUM", "P2");
        }
        return new Risk("LOW", "P3");
    }

    private void add(Map<String, Detection> out, Detection detection) {
        String key = detection.anomalyType() + ":" + detection.scopeType() + ":" + detection.scopeId();
        out.putIfAbsent(key, detection);
    }

    private static double hoursOf(Detection detection) {
        Object value = detection.evidence().get("elapsed_hours");
        return value instanceof Number number ? number.doubleValue() : 0.0;
    }

    private static LocalDateTime toDateTime(Object value) {
        if (value instanceof Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt;
        }
        return null;
    }

    private static long number(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private record Risk(String risk, String priority) {
    }

    private record Detection(String anomalyType, String scopeType, String scopeId, String orderId,
                             String riskLevel, String priority, Map<String, Object> evidence) {
    }
}
