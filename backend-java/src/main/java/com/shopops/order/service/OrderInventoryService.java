package com.shopops.order.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.trace.TraceContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Atomic inventory reserve/release using DB conditional updates (no Redis in write path).
 * Callers own the surrounding transaction; any failure rolls back all prior lines.
 */
@Service
public class OrderInventoryService {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public OrderInventoryService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void reserve(String storeId, String orderId, String userId, List<Line> lines,
                        LocalDateTime now) {
        List<Line> ordered = sorted(lines);
        for (Line line : ordered) {
            int updated = jdbcTemplate.update(
                    "UPDATE inventory SET reserved = reserved + ?, version = version + 1, updated_at = ? "
                            + "WHERE store_id = ? AND sku_id = ? "
                            + "AND on_hand - reserved - locked >= ?",
                    line.quantity(), Timestamp.valueOf(now), storeId, line.skuId(), line.quantity());
            if (updated != 1) {
                throw new ApiException(ErrorCode.INVENTORY_INSUFFICIENT, "可用库存不足",
                        Map.of("sku_id", line.skuId(), "requested", line.quantity()));
            }
            InventoryState after = readState(storeId, line.skuId());
            InventoryState before = new InventoryState(after.onHand(),
                    after.reserved() - line.quantity(), after.locked());
            insertLog(storeId, line.skuId(), "ORDER_RESERVE", 0L, line.quantity(), 0L,
                    before, after, orderId, userId, "MALL_ORDER", now);
        }
    }

    public void release(String storeId, String orderId, String operatorId, String source,
                        List<Line> lines, LocalDateTime now) {
        List<Line> ordered = sorted(lines);
        for (Line line : ordered) {
            int updated = jdbcTemplate.update(
                    "UPDATE inventory SET reserved = reserved - ?, version = version + 1, updated_at = ? "
                            + "WHERE store_id = ? AND sku_id = ? AND reserved >= ?",
                    line.quantity(), Timestamp.valueOf(now), storeId, line.skuId(), line.quantity());
            if (updated != 1) {
                throw new ApiException(ErrorCode.INVENTORY_INCONSISTENT, "库存预占状态不一致",
                        Map.of("sku_id", line.skuId()));
            }
            InventoryState after = readState(storeId, line.skuId());
            InventoryState before = new InventoryState(after.onHand(),
                    after.reserved() + line.quantity(), after.locked());
            insertLog(storeId, line.skuId(), "ORDER_RELEASE", 0L, -line.quantity(), 0L,
                    before, after, orderId, operatorId, source, now);
        }
    }

    /**
     * Payment success confirmation: reserved -> consumed on_hand (ORDER_CONFIRM_SALE). Available
     * stock is unchanged; rows must be non-negative before and after.
     */
    public void confirmSale(String storeId, String orderId, String operatorId, String source,
                            List<Line> lines, LocalDateTime now) {
        List<Line> ordered = sorted(lines);
        for (Line line : ordered) {
            int updated = jdbcTemplate.update(
                    "UPDATE inventory SET on_hand = on_hand - ?, reserved = reserved - ?, "
                            + "version = version + 1, updated_at = ? "
                            + "WHERE store_id = ? AND sku_id = ? AND reserved >= ? AND on_hand >= ? "
                            + "AND on_hand - reserved - locked >= 0",
                    line.quantity(), line.quantity(), Timestamp.valueOf(now), storeId, line.skuId(),
                    line.quantity(), line.quantity());
            if (updated != 1) {
                throw new ApiException(ErrorCode.INVENTORY_INCONSISTENT, "库存预占状态不一致",
                        Map.of("sku_id", line.skuId()));
            }
            InventoryState after = readState(storeId, line.skuId());
            InventoryState before = new InventoryState(after.onHand() + line.quantity(),
                    after.reserved() + line.quantity(), after.locked());
            insertLog(storeId, line.skuId(), "ORDER_CONFIRM_SALE", -line.quantity(),
                    -line.quantity(), 0L, before, after, orderId, operatorId, source, now);
        }
    }

    private InventoryState readState(String storeId, String skuId) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved, locked FROM inventory WHERE store_id = ? AND sku_id = ?",
                storeId, skuId);
        return new InventoryState(number(row.get("on_hand")), number(row.get("reserved")),
                number(row.get("locked")));
    }

    private void insertLog(String storeId, String skuId, String changeType, long deltaOnHand,
                           long deltaReserved, long deltaLocked, InventoryState before,
                           InventoryState after, String orderId, String operatorId, String source,
                           LocalDateTime now) {
        String traceId = TraceContextHolder.current().map(TraceContext::traceId).orElse(null);
        jdbcTemplate.update(
                "INSERT INTO inventory_logs (id, store_id, sku_id, change_type, delta_on_hand, "
                        + "delta_reserved, delta_locked, before_json, after_json, biz_type, biz_id, "
                        + "operator_id, source, trace_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ORDER', ?, ?, ?, ?, ?, ?)",
                UuidV7.nextString(), storeId, skuId, changeType, deltaOnHand, deltaReserved,
                deltaLocked, toJson(before), toJson(after), orderId, operatorId, source, traceId,
                Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    private String toJson(Object value) {
        try {
            Map<String, Object> map = new LinkedHashMap<>();
            if (value instanceof InventoryState state) {
                map.put("on_hand", state.onHand());
                map.put("reserved", state.reserved());
                map.put("locked", state.locked());
            }
            return objectMapper.writeValueAsString(map);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize inventory log");
        }
    }

    private static List<Line> sorted(List<Line> lines) {
        List<Line> copy = new ArrayList<>(lines == null ? List.of() : lines);
        copy.sort(Comparator.comparing(Line::skuId));
        return copy;
    }

    private static long number(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    public record Line(String skuId, int quantity) {
    }

    private record InventoryState(long onHand, long reserved, long locked) {
    }
}
