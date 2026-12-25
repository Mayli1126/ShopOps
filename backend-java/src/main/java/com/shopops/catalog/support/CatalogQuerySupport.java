package com.shopops.catalog.support;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.web.PageQuery;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Shared validation/query parameter rules for T07 catalog list APIs (D19). */
public final class CatalogQuerySupport {
    private static final Set<String> PRODUCT_STATUS_FILTERS = Set.of(
            "DRAFT", "PENDING_REVIEW", "APPROVED", "PUBLISHING", "ONLINE",
            "PUBLISH_FAILED", "REJECTED", "OFFLINE", "DELETED");

    private CatalogQuerySupport() {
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

    public static void validateUuid(String value, String field) {
        if (value == null || value.isBlank()) {
            return;
        }
        try {
            UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Invalid UUID",
                    Map.of("field", field));
        }
    }

    public static String normalizeKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        return keyword.trim();
    }

    /** Escapes LIKE wildcards for MySQL `LIKE ? ESCAPE '!'`. */
    public static String escapeLike(String keyword) {
        return keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    public static String validateStatusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String value = status.trim();
        if (!PRODUCT_STATUS_FILTERS.contains(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "未知商品状态",
                    Map.of("field", "status"));
        }
        return value;
    }
}
