package com.shopops.catalog.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.catalog.service.ProductComplianceService.Evaluation;
import com.shopops.catalog.service.ProductSnapshotSupport.Subject;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared helpers for T13 product ActionHandlers. */
@Component
public class CatalogActionSupport {
    public static final String SOURCE = "APPROVAL_WORKER";
    public static final String CHECKER_SOURCE = "OPS_API";

    private final OpsProductRepository repository;
    private final ProductSnapshotSupport snapshotSupport;
    private final ProductComplianceService complianceService;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;

    public CatalogActionSupport(OpsProductRepository repository,
                                ProductSnapshotSupport snapshotSupport,
                                ProductComplianceService complianceService,
                                SecurityAuditService securityAuditService,
                                ObjectMapper objectMapper) {
        this.repository = repository;
        this.snapshotSupport = snapshotSupport;
        this.complianceService = complianceService;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
    }

    public OpsProductRepository repository() {
        return repository;
    }

    public ProductSnapshotSupport snapshots() {
        return snapshotSupport;
    }

    public ProductComplianceService compliance() {
        return complianceService;
    }

    public ObjectMapper mapper() {
        return objectMapper;
    }

    public OpsProductRow lockProduct(String productId, String storeId, String actorUserId) {
        if (!isUuid(productId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "商品不存在");
        }
        OpsProductRow product = repository.findProductByIdForUpdate(productId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "商品不存在"));
        if (!storeId.equals(product.storeId())) {
            securityAuditService.recordAccessDenied(product.storeId(), actorUserId,
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "product_belongs_to_other_store", "/api/ops/products/" + productId);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                    ErrorCode.CROSS_STORE_ACCESS.description());
        }
        if (product.deletedAt() != null || "DELETED".equals(product.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "商品已删除");
        }
        return product;
    }

    public void assertSameStore(OpsProductRow product, String storeId, String actorUserId,
                                String path) {
        if (!product.storeId().equals(storeId)) {
            securityAuditService.recordAccessDenied(product.storeId(), actorUserId,
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "product_belongs_to_other_store", path);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                    ErrorCode.CROSS_STORE_ACCESS.description());
        }
    }

    public Subject subject(OpsProductRow product, List<OpsSkuRow> skus) {
        return snapshotSupport.fromProduct(product, skus);
    }

    public ObjectNode snapshot(Subject subject) {
        return snapshotSupport.build(subject);
    }

    public String snapshotJson(Subject subject) {
        return snapshotSupport.toJson(snapshotSupport.build(subject));
    }

    public String complianceJson(Evaluation evaluation) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("status", evaluation.status());
        node.set("issues", evaluation.issues());
        node.put("checker_version", evaluation.checkerVersion());
        return snapshotSupport.toJson(node);
    }

    public void appendVersion(OpsProductRow product, int versionNo, String snapshotJson,
                              String complianceJson, String operatorId, String source,
                              LocalDateTime now) {
        repository.insertVersion(UuidV7.nextString(), product.storeId(), product.id(), versionNo,
                snapshotJson, complianceJson, operatorId, source, now);
    }

    public void auditProduct(String storeId, String productId, String actorUserId, String action,
                             String beforeStatus, String afterStatus, Integer versionNo,
                             String extra, LocalDateTime now) {
        Map<String, Object> before = beforeStatus == null ? null : new LinkedHashMap<>();
        if (before != null) {
            before.put("status", beforeStatus);
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("product_id", productId);
        after.put("status", afterStatus);
        if (versionNo != null) {
            after.put("version_no", versionNo);
        }
        if (extra != null) {
            after.put("detail", extra);
        }
        after.put("event_time", snapshotSupportInstant(now));
        securityAuditService.recordStore(storeId, actorUserId == null ? "SYSTEM" : "USER",
                actorUserId, SOURCE, "PRODUCT", productId, action, before, after);
    }

    public static String snapshotSupportInstant(LocalDateTime value) {
        return value == null ? null
                : java.time.format.DateTimeFormatter.ISO_INSTANT.format(value.toInstant(ZoneOffset.UTC));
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
                return java.time.Instant.parse(trimmed)
                        .atOffset(ZoneOffset.UTC).toLocalDateTime();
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

    public static ApiException conflict(String message) {
        return new ApiException(ErrorCode.STATE_CONFLICT, message);
    }

    public static ApiException versionConflict(String message) {
        return new ApiException(ErrorCode.VERSION_CONFLICT, message);
    }

    public static ApiException productVersionConflict(String message) {
        return new ApiException(ErrorCode.PRODUCT_VERSION_CONFLICT, message);
    }

    public static String text(JsonNode node, String field) {
        if (node == null || !node.has(field) || !node.get(field).isTextual()) {
            return null;
        }
        String value = node.get(field).asText();
        return value.isBlank() ? null : value;
    }

    public static boolean isUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            java.util.UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
