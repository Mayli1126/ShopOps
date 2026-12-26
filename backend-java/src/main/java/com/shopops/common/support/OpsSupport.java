package com.shopops.common.support;

import com.shopops.authz.Permission;
import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StoreRole;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.web.PageQuery;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Shared validation/access helpers for T15-T17 ops and mall endpoints. */
@Component
public class OpsSupport {
    public static final String SOURCE_OPS_API = SecurityAuditService.SOURCE_OPS_API;
    public static final String SOURCE_MALL_API = "MALL_API";
    public static final String SOURCE_APPROVAL_WORKER = "APPROVAL_WORKER";
    public static final String SOURCE_AD_SCAN = "AD_ANOMALY_SCAN";
    public static final String SOURCE_ANOMALY_SCAN = "ANOMALY_SCAN";
    private static final DateTimeFormatter ISO_INSTANT = DateTimeFormatter.ISO_INSTANT;

    private final StoreAuthzService authzService;
    private final SecurityAuditService securityAuditService;

    public OpsSupport(StoreAuthzService authzService,
                      SecurityAuditService securityAuditService) {
        this.authzService = authzService;
        this.securityAuditService = securityAuditService;
    }

    public void requireRead(String userId, String storeId) {
        if (userId == null || storeId == null || storeId.isBlank()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        if (!authzService.hasPermission(userId, storeId, Permission.OPS_READ)) {
            securityAuditService.recordAccessDenied(storeId, userId, SOURCE_OPS_API,
                    "ACCESS_DENIED", "ops_read_forbidden", null);
            throw new ApiException(ErrorCode.FORBIDDEN, ErrorCode.FORBIDDEN.description());
        }
    }

    public void requireAnyRole(String userId, String storeId, Collection<StoreRole> roles) {
        if (userId == null || storeId == null || storeId.isBlank()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        if (!authzService.hasAnyRole(userId, storeId, roles)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "当前角色无权执行该操作");
        }
    }

    public void requireWriteRole(String userId, String storeId) {
        requireAnyRole(userId, storeId, List.of(StoreRole.STORE_ADMIN, StoreRole.OPS));
    }

    public void crossStore(String userId, String ownerStoreId, String reason, String path) {
        securityAuditService.recordAccessDenied(ownerStoreId, userId, SOURCE_OPS_API,
                "CROSS_STORE_ACCESS_DENIED", reason, path);
        throw new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                ErrorCode.CROSS_STORE_ACCESS.description());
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
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "sort 仅支持 created_at 或 -created_at",
                    Map.of("field", "sort"));
        }
        return value;
    }

    public static String optionalUuid(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (!isUuid(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须为 UUID",
                    Map.of("field", field));
        }
        return value;
    }

    public static String requireUuid(String raw, String field) {
        if (raw == null || !isUuid(raw.trim())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须为 UUID",
                    Map.of("field", field));
        }
        return raw.trim();
    }

    public static String requireUuidPath(String raw, String notFoundMessage) {
        if (!isUuid(raw)) {
            throw new ApiException(ErrorCode.NOT_FOUND, notFoundMessage);
        }
        return raw;
    }

    public static String validateEnum(String raw, String field, Set<String> allowed,
                                      boolean optional) {
        if (raw == null || raw.isBlank()) {
            if (optional) {
                return null;
            }
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 不能为空",
                    Map.of("field", field));
        }
        String value = raw.trim();
        if (!allowed.contains(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 取值不合法",
                    Map.of("field", field));
        }
        return value;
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

    public static LocalDateTime parseDateTime(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 不能为空",
                    Map.of("field", field));
        }
        String trimmed = raw.trim();
        try {
            return OffsetDateTime.parse(trimmed).withOffsetSameInstant(ZoneOffset.UTC)
                    .toLocalDateTime();
        } catch (Exception ignored) {
            try {
                return Instant.parse(trimmed).atOffset(ZoneOffset.UTC).toLocalDateTime();
            } catch (Exception ignored2) {
                try {
                    return LocalDateTime.parse(trimmed);
                } catch (Exception ex) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 时间格式不合法",
                            Map.of("field", field));
                }
            }
        }
    }

    public static LocalDate parseDateOrDateTime(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 不能为空",
                    Map.of("field", field));
        }
        String trimmed = raw.trim();
        if (trimmed.length() == 10) {
            try {
                return LocalDate.parse(trimmed);
            } catch (Exception ignored) {
                // fall through to date-time parse for clearer unified error
            }
        }
        return parseDateTime(trimmed, field).toLocalDate();
    }

    public static String instant(LocalDateTime value) {
        return value == null ? null
                : ISO_INSTANT.format(value.toInstant(ZoneOffset.UTC));
    }

    public static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }
}
