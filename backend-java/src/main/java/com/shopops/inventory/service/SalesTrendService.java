package com.shopops.inventory.service;

import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.support.OpsSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Daily SKU sales trend using the exact paid/refunded definitions of InventoryMetricsService. */
@Service
public class SalesTrendService {
    private final JdbcTemplate jdbcTemplate;
    private final OpsProductRepository productRepository;
    private final OpsSupport support;

    public SalesTrendService(JdbcTemplate jdbcTemplate, OpsProductRepository productRepository,
                             OpsSupport support) {
        this.jdbcTemplate = jdbcTemplate;
        this.productRepository = productRepository;
        this.support = support;
    }

    public Map<String, Object> trend(String userId, String storeId, String skuIdRaw,
                                     Integer days, String fromRaw, String toRaw) {
        support.requireRead(userId, storeId);
        String skuId = OpsSupport.requireUuid(skuIdRaw, "sku_id");
        OpsSkuRow sku = productRepository.findSkuById(skuId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "SKU 不存在"));
        if (!storeId.equals(sku.storeId())) {
            support.crossStore(userId, sku.storeId(), "sku_belongs_to_other_store",
                    "/api/internal/tools/invoke");
        }
        if (sku.deletedAt() != null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "SKU 不存在");
        }
        boolean hasFrom = fromRaw != null && !fromRaw.isBlank();
        boolean hasTo = toRaw != null && !toRaw.isBlank();
        if (hasFrom != hasTo) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 与 to 必须同时提供",
                    Map.of("field", hasFrom ? "to" : "from"));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime rangeStart;
        LocalDateTime rangeEnd;
        if (hasFrom && hasTo) {
            rangeStart = OpsSupport.parseDateTime(fromRaw, "from");
            rangeEnd = OpsSupport.parseDateTime(toRaw, "to");
            if (rangeStart.isAfter(rangeEnd)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 不能晚于 to",
                        Map.of("field", "from"));
            }
        } else {
            int windowDays = days == null ? 7 : days;
            if (windowDays < 1 || windowDays > 366) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "days 必须在 1-366 之间",
                        Map.of("field", "days"));
            }
            rangeStart = now.toLocalDate().minusDays(windowDays - 1L).atStartOfDay();
            rangeEnd = now;
        }
        long spanDays = ChronoUnit.DAYS.between(rangeStart.toLocalDate(),
                rangeEnd.toLocalDate()) + 1;
        if (spanDays > 366) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "日期范围不能超过 366 天",
                    Map.of("field", "from"));
        }
        List<Map<String, Object>> daily = new ArrayList<>();
        long totalPaid = 0L;
        long totalRefunded = 0L;
        LocalDate day = rangeStart.toLocalDate();
        LocalDate lastDay = rangeEnd.toLocalDate();
        while (!day.isAfter(lastDay)) {
            LocalDateTime bucketStart = day.atStartOfDay();
            LocalDateTime bucketEndExclusive = day.plusDays(1).atStartOfDay();
            LocalDateTime queryFrom = bucketStart.isBefore(rangeStart) ? rangeStart : bucketStart;
            LocalDateTime nextDay = day.plusDays(1).atStartOfDay();
            boolean lastBucket = day.equals(lastDay);
            long paid = paidQty(storeId, skuId, queryFrom, nextDay, rangeEnd, lastBucket);
            long refunded = refundedQty(storeId, skuId, queryFrom, nextDay, rangeEnd, lastBucket);
            long net = Math.max(0L, paid - refunded);
            totalPaid += paid;
            totalRefunded += refunded;
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", day.toString());
            point.put("paid_qty", paid);
            point.put("refunded_qty", refunded);
            point.put("net_sales_qty", net);
            daily.add(point);
            day = day.plusDays(1);
        }
        long totalNet = Math.max(0L, totalPaid - totalRefunded);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("paid_qty", totalPaid);
        summary.put("refunded_qty", totalRefunded);
        summary.put("net_sales_qty", totalNet);
        summary.put("avg_daily_net_sales", spanDays == 0 ? 0.0 : totalNet / (double) spanDays);
        summary.put("day_count", spanDays);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sku_id", skuId);
        data.put("store_id", storeId);
        data.put("sku_code", sku.skuCode());
        data.put("product_id", sku.productId());
        data.put("from", OpsSupport.instant(rangeStart));
        data.put("to", OpsSupport.instant(rangeEnd));
        data.put("granularity", "DAY");
        data.put("metric_scope", "PAID_AT_UTC_DAY");
        data.put("days", daily);
        data.put("summary", summary);
        return data;
    }

    private long paidQty(String storeId, String skuId, LocalDateTime from,
                         LocalDateTime bucketEndExclusive, LocalDateTime rangeEnd,
                         boolean lastBucket) {
        LocalDateTime upper = bucketEndExclusive;
        boolean inclusive = false;
        if (lastBucket && rangeEnd.isBefore(bucketEndExclusive)) {
            upper = rangeEnd;
            inclusive = true;
        }
        String sql = "SELECT COALESCE(SUM(oi.quantity), 0) FROM order_items oi "
                + "JOIN orders o ON o.id = oi.order_id AND o.store_id = oi.store_id "
                + "WHERE oi.store_id = ? AND oi.sku_id = ? AND o.paid_at IS NOT NULL "
                + "AND o.paid_at >= ? AND o.paid_at " + (inclusive ? "<= ?" : "< ?");
        Long value = jdbcTemplate.queryForObject(sql, Long.class, storeId, skuId,
                Timestamp.valueOf(from), Timestamp.valueOf(upper));
        return value == null ? 0L : value;
    }

    private long refundedQty(String storeId, String skuId, LocalDateTime from,
                             LocalDateTime bucketEndExclusive, LocalDateTime rangeEnd,
                             boolean lastBucket) {
        LocalDateTime upper = bucketEndExclusive;
        boolean inclusive = false;
        if (lastBucket && rangeEnd.isBefore(bucketEndExclusive)) {
            upper = rangeEnd;
            inclusive = true;
        }
        String sql = "SELECT COALESCE(SUM(ri.quantity), 0) FROM refund_items ri "
                + "JOIN refunds r ON r.id = ri.refund_id AND r.store_id = ri.store_id "
                + "JOIN order_items oi ON oi.id = ri.order_item_id AND oi.store_id = r.store_id "
                + "WHERE r.store_id = ? AND oi.sku_id = ? AND r.status = 'SUCCEEDED' "
                + "AND COALESCE(r.completed_at, r.updated_at) >= ? "
                + "AND COALESCE(r.completed_at, r.updated_at) " + (inclusive ? "<= ?" : "< ?");
        Long value = jdbcTemplate.queryForObject(sql, Long.class, storeId, skuId,
                Timestamp.valueOf(from), Timestamp.valueOf(upper));
        return value == null ? 0L : value;
    }
}
