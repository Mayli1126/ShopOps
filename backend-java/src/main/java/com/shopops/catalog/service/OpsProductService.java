package com.shopops.catalog.service;

import com.shopops.authz.Permission;
import com.shopops.authz.StoreAuthzService;
import com.shopops.catalog.dto.ComplianceResultResponse;
import com.shopops.catalog.dto.OpsProductDetailResponse;
import com.shopops.catalog.dto.OpsProductSkuResponse;
import com.shopops.catalog.dto.OpsProductSummaryResponse;
import com.shopops.catalog.dto.ProductVersionResponse;
import com.shopops.catalog.repository.CatalogCategoryRepository;
import com.shopops.catalog.repository.CatalogRows;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.catalog.support.CatalogQuerySupport;
import com.shopops.catalog.support.ProductJsonSupport;
import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.approval.service.ApprovalViewMapper;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.StoreContext;
import com.shopops.common.security.StoreContextHolder;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class OpsProductService {
    private final OpsProductRepository opsProductRepository;
    private final CatalogCategoryRepository categoryRepository;
    private final StoreAuthzService storeAuthzService;
    private final SecurityAuditService securityAuditService;
    private final ProductJsonSupport jsonSupport;
    private final ApprovalRepository approvalRepository;
    private final ApprovalViewMapper approvalViewMapper;

    public OpsProductService(OpsProductRepository opsProductRepository,
                             CatalogCategoryRepository categoryRepository,
                             StoreAuthzService storeAuthzService,
                             SecurityAuditService securityAuditService,
                             ProductJsonSupport jsonSupport,
                             ApprovalRepository approvalRepository,
                             ApprovalViewMapper approvalViewMapper) {
        this.opsProductRepository = opsProductRepository;
        this.categoryRepository = categoryRepository;
        this.storeAuthzService = storeAuthzService;
        this.securityAuditService = securityAuditService;
        this.jsonSupport = jsonSupport;
        this.approvalRepository = approvalRepository;
        this.approvalViewMapper = approvalViewMapper;
    }

    public PageResult<OpsProductSummaryResponse> listProducts(String status, String categoryId,
                                                               String keyword, Integer page,
                                                               Integer pageSize, String sort) {
        StoreContext context = requireReadableContext();
        PageQuery query = CatalogQuerySupport.validatePage(page, pageSize);
        String sortValue = CatalogQuerySupport.validateSort(sort);
        String statusFilter = CatalogQuerySupport.validateStatusFilter(status);
        CatalogQuerySupport.validateUuid(categoryId, "category_id");
        String normalizedKeyword = CatalogQuerySupport.normalizeKeyword(keyword);
        List<String> categoryIds = null;
        if (categoryId != null && !categoryId.isBlank()) {
            Set<String> subtree = categoryRepository.resolveSubtreeIds(categoryId.trim());
            if (subtree.isEmpty()) {
                return PageResult.of(List.of(), 0L, query);
            }
            categoryIds = List.copyOf(subtree);
        }
        long total = opsProductRepository.countOpsProducts(
                context.storeId(), statusFilter, categoryIds, normalizedKeyword);
        List<OpsProductSummaryResponse> items = opsProductRepository
                .listOpsProducts(context.storeId(), statusFilter, categoryIds, normalizedKeyword,
                        sortValue, query.pageSize(), query.offset()).stream()
                .map(this::toSummary)
                .toList();
        return PageResult.of(items, total, query);
    }

    public OpsProductDetailResponse getProduct(String id) {
        StoreContext context = requireReadableContext();
        CatalogRows.OpsProductRow product = findOwnedProduct(context, id);
        List<OpsProductSkuResponse> skus = opsProductRepository
                .listOpsSkus(context.storeId(), product.id()).stream()
                .map(this::toOpsSku)
                .toList();
        Long minPrice = skus.stream()
                .filter(sku -> "ACTIVE".equals(sku.status()))
                .map(OpsProductSkuResponse::priceCents)
                .min(Long::compareTo)
                .orElse(null);
        ComplianceResultResponse compliance = opsProductRepository
                .findLatestCompliance(context.storeId(), product.id(), product.currentVersionNo())
                .map(this::toCompliance)
                .orElse(null);
        return new OpsProductDetailResponse(
                product.id(),
                product.storeId(),
                product.spuCode(),
                product.categoryId(),
                product.title(),
                product.brand(),
                product.description(),
                jsonSupport.readArray(product.sellingPointsJson()),
                jsonSupport.readArray(product.imagesJson()),
                product.status(),
                product.currentVersionNo(),
                product.complianceStatus(),
                product.riskLevel(),
                product.version(),
                minPrice,
                skus,
                product.createdAt(),
                product.updatedAt(),
                compliance,
                approvalRepository.findCurrentByBiz(context.storeId(), "product", product.id())
                        .map(approvalViewMapper::toResponse).orElse(null));
    }

    public PageResult<ProductVersionResponse> listVersions(String id, Integer page, Integer pageSize) {
        StoreContext context = requireReadableContext();
        PageQuery query = CatalogQuerySupport.validatePage(page, pageSize);
        CatalogRows.OpsProductRow product = findOwnedProduct(context, id);
        long total = opsProductRepository.countVersions(context.storeId(), product.id());
        List<ProductVersionResponse> items = opsProductRepository
                .listVersions(context.storeId(), product.id(), query.pageSize(), query.offset()).stream()
                .map(row -> new ProductVersionResponse(
                        row.id(),
                        row.productId(),
                        row.versionNo(),
                        jsonSupport.readObject(row.snapshotJson()),
                        jsonSupport.readObject(row.complianceJson()),
                        row.operatorId(),
                        row.source(),
                        row.createdAt()))
                .toList();
        return PageResult.of(items, total, query);
    }

    private StoreContext requireReadableContext() {
        StoreContext context = StoreContextHolder.get();
        if (context == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        if (!storeAuthzService.hasPermission(context.userId(), context.storeId(), Permission.OPS_READ)) {
            securityAuditService.recordAccessDenied(context.storeId(), context.userId(),
                    SecurityAuditService.SOURCE_OPS_API, "ACCESS_DENIED", "ops_read_forbidden", null);
            throw new ApiException(ErrorCode.FORBIDDEN, ErrorCode.FORBIDDEN.description());
        }
        return context;
    }

    private CatalogRows.OpsProductRow findOwnedProduct(StoreContext context, String id) {
        if (!isUuid(id)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "商品不存在");
        }
        CatalogRows.OpsProductRow product = opsProductRepository.findProductById(id)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "商品不存在"));
        if (!context.storeId().equals(product.storeId())) {
            securityAuditService.recordAccessDenied(product.storeId(), context.userId(),
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "product_belongs_to_other_store", "/api/ops/products/" + id);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        if (product.deletedAt() != null || "DELETED".equals(product.status())) {
            throw new ApiException(ErrorCode.NOT_FOUND, "商品不存在");
        }
        return product;
    }

    private OpsProductSummaryResponse toSummary(CatalogRows.OpsProductRow row) {
        return new OpsProductSummaryResponse(
                row.id(),
                row.storeId(),
                row.spuCode(),
                row.categoryId(),
                row.title(),
                row.brand(),
                row.description(),
                jsonSupport.readArray(row.sellingPointsJson()),
                jsonSupport.readArray(row.imagesJson()),
                row.status(),
                row.currentVersionNo(),
                row.complianceStatus(),
                row.riskLevel(),
                row.version(),
                row.minPriceCents(),
                row.createdAt(),
                row.updatedAt());
    }

    private OpsProductSkuResponse toOpsSku(CatalogRows.OpsSkuRow row) {
        return new OpsProductSkuResponse(
                row.id(),
                row.storeId(),
                row.productId(),
                row.skuCode(),
                jsonSupport.readObject(row.specJson()),
                row.priceCents(),
                row.costCents(),
                row.status(),
                row.version(),
                MallCatalogService.available(row.onHand(), row.reserved(), row.locked()));
    }

    private ComplianceResultResponse toCompliance(CatalogRows.ComplianceCheckRow row) {
        return new ComplianceResultResponse(
                row.productId(),
                row.versionNo(),
                row.status(),
                jsonSupport.readArray(row.issuesJson()),
                row.checkerVersion(),
                row.checkedAt());
    }

    private static boolean isUuid(String value) {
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
}
