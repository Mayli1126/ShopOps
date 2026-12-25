package com.shopops.order.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.catalog.support.ProductJsonSupport;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.logging.LogSanitizer;
import com.shopops.common.web.PageQuery;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Validation/formatting helpers shared by T08 order/cart/address services. */
public final class OrderValidation {
    public static final String INVALID_REASON_PRODUCT_NOT_ONLINE = "PRODUCT_NOT_ONLINE";
    public static final String INVALID_REASON_SKU_DISABLED = "SKU_DISABLED";
    public static final String INVALID_REASON_INVENTORY_INSUFFICIENT = "INVENTORY_INSUFFICIENT";
    public static final String INVALID_REASON_STORE_UNAVAILABLE = "STORE_UNAVAILABLE";

    public static final Set<String> ORDER_STATUSES = Set.of(
            "PENDING_PAYMENT", "PAID", "SHIPPED", "DELIVERED", "COMPLETED", "CANCELLED");

    private OrderValidation() {
    }

    public static boolean isUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public static String requireUuid(String value, String field) {
        if (!isUuid(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Invalid UUID", Map.of("field", field));
        }
        return value;
    }

    public static PageQuery validatePage(Integer page, Integer pageSize) {
        PageQuery query = PageQuery.of(page, pageSize);
        if (query.page() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "page 必须大于等于 1",
                    Map.of("field", "page"));
        }
        if (query.pageSize() < 1 || query.pageSize() > PageQuery.MAX_PAGE_SIZE) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "page_size 超出范围",
                    Map.of("field", "page_size"));
        }
        return query;
    }

    public static String validateSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return "-created_at";
        }
        String value = sort.trim();
        if (!"created_at".equals(value) && !"-created_at".equals(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "排序字段仅支持 created_at",
                    Map.of("field", "sort", "allowed", "created_at,-created_at"));
        }
        return value;
    }

    public static String validateOrderStatusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String value = status.trim();
        if (!ORDER_STATUSES.contains(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "未知订单状态",
                    Map.of("field", "status"));
        }
        return value;
    }

    public static LocalDateTime parseDateTimeParam(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value.trim()).withOffsetSameInstant(ZoneOffset.UTC)
                    .toLocalDateTime();
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDateTime.parse(value.trim());
            } catch (DateTimeParseException ex) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "时间格式不合法",
                        Map.of("field", field));
            }
        }
    }

    public static long available(Long onHand, Long reserved, Long locked) {
        long h = onHand == null ? 0L : onHand;
        long r = reserved == null ? 0L : reserved;
        long l = locked == null ? 0L : locked;
        return Math.max(0L, h - r - l);
    }

    public static String firstImageUrl(ProductJsonSupport jsonSupport, String imagesJson) {
        JsonNode images = jsonSupport.readArray(imagesJson);
        if (images == null || images.isEmpty()) {
            return null;
        }
        JsonNode first = images.get(0);
        return first != null && first.isTextual() ? first.asText() : null;
    }

    public static String maskPhone(String phone) {
        return phone == null || phone.isBlank() ? "***" : LogSanitizer.maskPhone(phone.trim());
    }

    public static String maskUsernameOrName(String value) {
        if (value == null || value.isBlank()) {
            return "***";
        }
        String trimmed = value.trim();
        if (trimmed.length() <= 1) {
            return "*";
        }
        return trimmed.charAt(0) + "***";
    }

    public static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
