package com.shopops.inventory.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.inventory.repository.InventoryPolicyRepository;
import com.shopops.inventory.repository.InventoryRepository;
import com.shopops.inventory.repository.InventoryRows.InventoryRow;
import com.shopops.inventory.repository.InventoryRows.PolicyRow;
import com.shopops.inventory.service.InventoryConfigService.Defaults;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Deterministic D25 §5.2 inventory metrics, evidence and alert predicates. */
@Service
public class InventoryMetricsService {
    private final JdbcTemplate jdbcTemplate;
    private final InventoryRepository inventoryRepository;
    private final InventoryPolicyRepository policyRepository;
    private final InventoryConfigService configService;
    private final ObjectMapper objectMapper;

    public InventoryMetricsService(JdbcTemplate jdbcTemplate,
                                   InventoryRepository inventoryRepository,
                                   InventoryPolicyRepository policyRepository,
                                   InventoryConfigService configService,
                                   ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.inventoryRepository = inventoryRepository;
        this.policyRepository = policyRepository;
        this.configService = configService;
        this.objectMapper = objectMapper;
    }

    public Metrics compute(String storeId, InventoryRow inventory, LocalDateTime now) {
        return compute(storeId, inventory, now, null, null, null);
    }

    /** Read-only metric calculation with optional parameter overrides (never persists policy). */
    public Metrics compute(String storeId, InventoryRow inventory, LocalDateTime now,
                           Integer safetyStockOverride, Integer leadTimeDaysOverride,
                           Integer safetyCoverDaysOverride) {
        String skuId = inventory.skuId();
        PolicyRow policy = policyRepository.findByStoreSku(storeId, skuId).orElse(null);
        Defaults defaults = policy == null ? configService.load(storeId) : null;
        int safetyStock = safetyStockOverride != null ? safetyStockOverride
                : (policy == null ? defaults.safetyStock() : policy.safetyStock());
        int leadTimeDays = leadTimeDaysOverride != null ? leadTimeDaysOverride
                : (policy == null ? defaults.leadTimeDays() : policy.leadTimeDays());
        int safetyCoverDays = safetyCoverDaysOverride != null ? safetyCoverDaysOverride
                : (policy == null ? defaults.safetyCoverDays() : policy.safetyCoverDays());
        int nearStockoutDays = policy == null ? defaults.nearStockoutDays() : policy.nearStockoutDays();
        int slowMovingDays = policy == null ? defaults.slowMovingDays() : policy.slowMovingDays();
        int slowMovingMin = policy == null ? defaults.slowMovingMinAvailable()
                : policy.slowMovingMinAvailable();
        boolean overridden = safetyStockOverride != null || leadTimeDaysOverride != null
                || safetyCoverDaysOverride != null;
        String thresholdVersion = (policy == null ? "default"
                : "policy:" + policy.id() + ":v" + policy.version())
                + (overridden ? ":override" : "");

        LocalDateTime start7 = now.minusDays(7);
        LocalDateTime start30 = now.minusDays(30);
        long paid7 = paidQty(storeId, skuId, start7, now);
        long refunded7 = refundedQty(storeId, skuId, start7, now);
        long net7 = Math.max(0L, paid7 - refunded7);
        long paid30 = paidQty(storeId, skuId, start30, now);
        long refunded30 = refundedQty(storeId, skuId, start30, now);
        long net30 = Math.max(0L, paid30 - refunded30);
        long onOrder = onOrderQty(storeId, skuId);
        double avgDaily = net7 / 7.0;
        long targetStock = Math.max((long) safetyStock,
                (long) Math.ceil(avgDaily * (leadTimeDays + safetyCoverDays) - 1e-9));
        long available = inventory.onHand() - inventory.reserved() - inventory.locked();
        long suggestedQty = Math.max(0L, targetStock - available - onOrder);
        Double sellableDays = net7 > 0 ? (available * 7.0) / net7 : null;
        boolean inconsistent = isInconsistent(storeId, skuId, inventory);

        Map<String, Object> evidence = new LinkedHashMap<>();
        Map<String, Object> inventoryNode = new LinkedHashMap<>();
        inventoryNode.put("id", inventory.id());
        inventoryNode.put("on_hand", inventory.onHand());
        inventoryNode.put("reserved", inventory.reserved());
        inventoryNode.put("locked", inventory.locked());
        inventoryNode.put("available", available);
        inventoryNode.put("version", inventory.version());
        evidence.put("inventory", inventoryNode);
        evidence.put("on_hand", inventory.onHand());
        evidence.put("reserved", inventory.reserved());
        evidence.put("locked", inventory.locked());
        evidence.put("available", available);
        evidence.put("safety_stock", safetyStock);
        evidence.put("lead_time_days", leadTimeDays);
        evidence.put("safety_cover_days", safetyCoverDays);
        evidence.put("near_stockout_days", nearStockoutDays);
        evidence.put("slow_moving_days", slowMovingDays);
        evidence.put("slow_moving_min_available", slowMovingMin);
        evidence.put("paid_qty_7d", paid7);
        evidence.put("refunded_qty_7d", refunded7);
        evidence.put("net_sales_qty_7d", net7);
        evidence.put("avg_daily_net_sales_7d", avgDaily);
        evidence.put("net_sales_30d", net30);
        evidence.put("sellable_days", sellableDays);
        evidence.put("on_order_qty", onOrder);
        evidence.put("target_stock", targetStock);
        evidence.put("suggested_qty", suggestedQty);
        evidence.put("threshold_version", thresholdVersion);
        evidence.put("calculated_at", InventorySupport.instant(now));
        return new Metrics(paid7, refunded7, net7, avgDaily, net30, onOrder, targetStock,
                suggestedQty, sellableDays, safetyStock, leadTimeDays, safetyCoverDays,
                nearStockoutDays, slowMovingDays, slowMovingMin, thresholdVersion, inconsistent,
                evidence);
    }

    private long paidQty(String storeId, String skuId, LocalDateTime from, LocalDateTime to) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(oi.quantity), 0) FROM order_items oi "
                        + "JOIN orders o ON o.id = oi.order_id AND o.store_id = oi.store_id "
                        + "WHERE oi.store_id = ? AND oi.sku_id = ? AND o.paid_at IS NOT NULL "
                        + "AND o.paid_at >= ? AND o.paid_at <= ?",
                Long.class, storeId, skuId, Timestamp.valueOf(from), Timestamp.valueOf(to));
        return value == null ? 0L : value;
    }

    private long refundedQty(String storeId, String skuId, LocalDateTime from, LocalDateTime to) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(ri.quantity), 0) FROM refund_items ri "
                        + "JOIN refunds r ON r.id = ri.refund_id AND r.store_id = ri.store_id "
                        + "JOIN order_items oi ON oi.id = ri.order_item_id AND oi.store_id = r.store_id "
                        + "WHERE r.store_id = ? AND oi.sku_id = ? AND r.status = 'SUCCEEDED' "
                        + "AND COALESCE(r.completed_at, r.updated_at) >= ? "
                        + "AND COALESCE(r.completed_at, r.updated_at) <= ?",
                Long.class, storeId, skuId, Timestamp.valueOf(from), Timestamp.valueOf(to));
        return value == null ? 0L : value;
    }

    private long onOrderQty(String storeId, String skuId) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity - received_quantity), 0) FROM purchase_orders "
                        + "WHERE store_id = ? AND sku_id = ? "
                        + "AND status IN ('ORDERED','PARTIALLY_RECEIVED')",
                Long.class, storeId, skuId);
        return value == null ? 0L : value;
    }

    private boolean isInconsistent(String storeId, String skuId, InventoryRow inventory) {
        if (inventory.onHand() < 0 || inventory.reserved() < 0 || inventory.locked() < 0
                || inventory.onHand() - inventory.reserved() - inventory.locked() < 0) {
            return true;
        }
        String latestJson = inventoryRepository.findLatestLogAfterJson(storeId, skuId).orElse(null);
        if (latestJson == null) {
            return false;
        }
        try {
            JsonNode node = objectMapper.readTree(latestJson);
            if (node == null || !node.isObject()) {
                return true;
            }
            JsonNode onHand = node.get("on_hand");
            JsonNode reserved = node.get("reserved");
            JsonNode locked = node.get("locked");
            if (onHand == null || reserved == null || locked == null
                    || !onHand.isNumber() || !reserved.isNumber() || !locked.isNumber()) {
                return true;
            }
            return onHand.asLong() != inventory.onHand()
                    || reserved.asLong() != inventory.reserved()
                    || locked.asLong() != inventory.locked();
        } catch (Exception ex) {
            return true;
        }
    }

    public List<AlertSpec> evaluateAlerts(Metrics metrics) {
        List<AlertSpec> specs = new ArrayList<>();
        long available = metrics.available();
        if (metrics.inconsistent()) {
            specs.add(new AlertSpec("INVENTORY_INCONSISTENT", "HIGH"));
        }
        if (available <= 0) {
            specs.add(new AlertSpec("OUT_OF_STOCK", "HIGH"));
        } else if (available < metrics.safetyStock()) {
            specs.add(new AlertSpec("LOW_STOCK", "MEDIUM"));
        }
        if (available > 0 && metrics.avgDailyNetSales7d() > 0
                && metrics.sellableDays() != null
                && metrics.sellableDays() <= metrics.nearStockoutDays()) {
            specs.add(new AlertSpec("STOCKOUT_SOON", "MEDIUM"));
        }
        if (metrics.netSales30d() == 0 && available >= metrics.slowMovingMinAvailable()) {
            specs.add(new AlertSpec("SLOW_MOVING", "LOW"));
        }
        return specs;
    }

    public long available(InventoryRow inventory) {
        return inventory.onHand() - inventory.reserved() - inventory.locked();
    }

    public Map<String, Object> evidenceFor(AlertSpec spec, Metrics metrics) {
        Map<String, Object> evidence = new LinkedHashMap<>(metrics.evidence());
        evidence.put("alert_type", spec.alertType());
        return evidence;
    }

    public String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize inventory evidence");
        }
    }

    public JsonNode readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            return null;
        }
    }

    public record AlertSpec(String alertType, String severity) {
    }

    public record Metrics(long paidQty7d, long refundedQty7d, long netSalesQty7d,
                          double avgDailyNetSales7d, long netSales30d, long onOrderQty,
                          long targetStock, long suggestedQty, Double sellableDays,
                          int safetyStock, int leadTimeDays, int safetyCoverDays,
                          int nearStockoutDays, int slowMovingDays, int slowMovingMinAvailable,
                          String thresholdVersion, boolean inconsistent,
                          Map<String, Object> evidence) {
        public long available() {
            Object value = evidence.get("available");
            return value instanceof Number number ? number.longValue() : 0L;
        }
    }
}
