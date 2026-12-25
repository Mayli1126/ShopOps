package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.aftersales.repository.RefundItemRepository;
import com.shopops.aftersales.repository.RefundRows.RefundItemRow;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.trace.TraceContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One-time REFUND_RESTOCK inventory increment + log + audit (D24). */
@Service
public class RefundRestockService {
    private final JdbcTemplate jdbcTemplate;
    private final RefundItemRepository refundItemRepository;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;

    public RefundRestockService(JdbcTemplate jdbcTemplate,
                                RefundItemRepository refundItemRepository,
                                SecurityAuditService securityAuditService,
                                ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.refundItemRepository = refundItemRepository;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
    }

    public void restockOnce(RefundRow refund, String actorUserId, String source, LocalDateTime now) {
        Integer existing = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_logs WHERE biz_type = 'REFUND' AND biz_id = ? "
                        + "AND change_type = 'REFUND_RESTOCK'", Integer.class, refund.id());
        if (existing != null && existing > 0) {
            return;
        }
        List<RefundItemRow> items = refundItemRepository.listByRefundId(refund.id());
        for (RefundItemRow item : items) {
            int updated = jdbcTemplate.update(
                    "UPDATE inventory SET on_hand = on_hand + ?, version = version + 1, "
                            + "updated_at = ? WHERE store_id = ? AND sku_id = ?",
                    item.quantity(), Timestamp.valueOf(now), refund.storeId(), item.skuId());
            if (updated != 1) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "回库库存更新失败");
            }
            Map<String, Object> state = jdbcTemplate.queryForMap(
                    "SELECT on_hand, reserved, locked FROM inventory WHERE store_id = ? AND sku_id = ?",
                    refund.storeId(), item.skuId());
            long afterOnHand = ((Number) state.get("on_hand")).longValue();
            long reserved = ((Number) state.get("reserved")).longValue();
            long locked = ((Number) state.get("locked")).longValue();
            String beforeJson = toJson(state(afterOnHand - item.quantity(), reserved, locked));
            String afterJson = toJson(state(afterOnHand, reserved, locked));
            String traceId = TraceContextHolder.current().map(TraceContext::traceId).orElse(null);
            jdbcTemplate.update(
                    "INSERT INTO inventory_logs (id, store_id, sku_id, change_type, delta_on_hand, "
                            + "delta_reserved, delta_locked, before_json, after_json, biz_type, biz_id, "
                            + "operator_id, source, trace_id, created_at, updated_at) "
                            + "VALUES (?, ?, ?, 'REFUND_RESTOCK', ?, 0, 0, ?, ?, 'REFUND', ?, ?, ?, ?, ?, ?)",
                    UuidV7.nextString(), refund.storeId(), item.skuId(), item.quantity(), beforeJson,
                    afterJson, refund.id(), actorUserId, source, traceId, Timestamp.valueOf(now),
                    Timestamp.valueOf(now));
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("refund_id", refund.id());
        after.put("order_id", refund.orderId());
        after.put("item_count", items.size());
        after.put("change_type", "REFUND_RESTOCK");
        securityAuditService.recordStore(refund.storeId(), actorUserId == null ? "SYSTEM" : "USER",
                actorUserId, source, "REFUND", refund.id(), "REFUND_RESTOCKED", null, after);
    }

    private static Map<String, Object> state(long onHand, long reserved, long locked) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("on_hand", onHand);
        map.put("reserved", reserved);
        map.put("locked", locked);
        return map;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize inventory log");
        }
    }
}
