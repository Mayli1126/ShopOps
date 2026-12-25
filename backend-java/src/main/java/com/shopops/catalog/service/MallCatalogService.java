package com.shopops.catalog.service;

import com.shopops.catalog.dto.CategoryResponse;
import com.shopops.catalog.dto.MallProductDetailResponse;
import com.shopops.catalog.dto.MallProductSkuResponse;
import com.shopops.catalog.dto.MallProductSummaryResponse;
import com.shopops.catalog.dto.MallStoreResponse;
import com.shopops.catalog.repository.CatalogCategoryRepository;
import com.shopops.catalog.repository.CatalogRows;
import com.shopops.catalog.repository.MallCatalogRepository;
import com.shopops.catalog.support.CatalogQuerySupport;
import com.shopops.catalog.support.ProductJsonSupport;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class MallCatalogService {
    private final MallCatalogRepository mallCatalogRepository;
    private final CatalogCategoryRepository categoryRepository;
    private final ProductJsonSupport jsonSupport;

    public MallCatalogService(MallCatalogRepository mallCatalogRepository,
                              CatalogCategoryRepository categoryRepository,
                              ProductJsonSupport jsonSupport) {
        this.mallCatalogRepository = mallCatalogRepository;
        this.categoryRepository = categoryRepository;
        this.jsonSupport = jsonSupport;
    }

    public PageResult<MallStoreResponse> listStores(Integer page, Integer pageSize) {
        PageQuery query = CatalogQuerySupport.validatePage(page, pageSize);
        long total = mallCatalogRepository.countBrowsableStores();
        List<MallStoreResponse> items = mallCatalogRepository
                .listBrowsableStores(query.pageSize(), query.offset()).stream()
                .map(row -> new MallStoreResponse(
                        row.id(), row.name(), row.timezone(), row.status(), row.storeType(),
                        row.createdAt(), row.updatedAt()))
                .toList();
        return PageResult.of(items, total, query);
    }

    public PageResult<CategoryResponse> listCategories() {
        List<CategoryResponse> items = categoryRepository.listActiveCategories().stream()
                .map(row -> new CategoryResponse(
                        row.id(), row.name(), row.parentId(), row.sortNo(), row.status()))
                .toList();
        int pageSize = items.isEmpty() ? PageQuery.DEFAULT_PAGE_SIZE : items.size();
        return new PageResult<>(items, items.size(), 1, pageSize);
    }

    public PageResult<MallProductSummaryResponse> listProducts(String storeId, String categoryId,
                                                                String keyword, Integer page,
                                                                Integer pageSize, String sort) {
        PageQuery query = CatalogQuerySupport.validatePage(page, pageSize);
        String sortValue = CatalogQuerySupport.validateSort(sort);
        CatalogQuerySupport.validateUuid(storeId, "store_id");
        CatalogQuerySupport.validateUuid(categoryId, "category_id");
        String normalizedStoreId = blankToNull(storeId);
        String normalizedKeyword = CatalogQuerySupport.normalizeKeyword(keyword);
        List<String> categoryIds = null;
        if (categoryId != null && !categoryId.isBlank()) {
            Set<String> subtree = categoryRepository.resolveSubtreeIds(categoryId.trim());
            if (subtree.isEmpty()) {
                return PageResult.of(List.of(), 0L, query);
            }
            categoryIds = List.copyOf(subtree);
        }
        long total = mallCatalogRepository.countMallProducts(
                normalizedStoreId, categoryIds, normalizedKeyword);
        List<MallProductSummaryResponse> items = mallCatalogRepository
                .listMallProducts(normalizedStoreId, categoryIds, normalizedKeyword, sortValue,
                        query.pageSize(), query.offset()).stream()
                .map(this::toSummary)
                .toList();
        return PageResult.of(items, total, query);
    }

    public MallProductDetailResponse getProduct(String id) {
        if (!isUuid(id)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "商品不存在");
        }
        CatalogRows.MallProductLookup lookup = mallCatalogRepository.findProductForMall(id)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "商品不存在"));
        if (!isBrowsableStore(lookup)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "商品不存在");
        }
        if (lookup.deletedAt() != null || !"ONLINE".equals(lookup.status())) {
            throw new ApiException(ErrorCode.PRODUCT_NOT_ONLINE, "商品未上架");
        }
        List<MallProductSkuResponse> skus = mallCatalogRepository
                .listMallSkus(lookup.storeId(), lookup.id()).stream()
                .map(this::toMallSku)
                .toList();
        Long minPrice = skus.stream()
                .map(MallProductSkuResponse::priceCents)
                .min(Long::compareTo)
                .orElse(null);
        return new MallProductDetailResponse(
                lookup.id(),
                lookup.storeId(),
                lookup.categoryId(),
                lookup.title(),
                lookup.brand(),
                lookup.description(),
                jsonSupport.readArray(lookup.sellingPointsJson()),
                jsonSupport.readArray(lookup.imagesJson()),
                lookup.status(),
                minPrice,
                lookup.createdAt(),
                lookup.updatedAt(),
                skus);
    }

    private MallProductSummaryResponse toSummary(CatalogRows.MallProductRow row) {
        return new MallProductSummaryResponse(
                row.id(),
                row.storeId(),
                row.categoryId(),
                row.title(),
                row.brand(),
                row.description(),
                jsonSupport.readArray(row.sellingPointsJson()),
                jsonSupport.readArray(row.imagesJson()),
                row.status(),
                row.minPriceCents(),
                row.createdAt(),
                row.updatedAt());
    }

    private MallProductSkuResponse toMallSku(CatalogRows.MallSkuRow row) {
        return new MallProductSkuResponse(
                row.id(),
                row.productId(),
                row.skuCode(),
                jsonSupport.readObject(row.specJson()),
                row.priceCents(),
                row.status(),
                available(row.onHand(), row.reserved(), row.locked()));
    }

    private static boolean isBrowsableStore(CatalogRows.MallProductLookup lookup) {
        return "ACTIVE".equals(lookup.storeStatus())
                && lookup.storeDeletedAt() == null
                && ("DEMO".equals(lookup.storeType()) || "REAL".equals(lookup.storeType()));
    }

    static long available(Long onHand, Long reserved, Long locked) {
        long onHandValue = onHand == null ? 0L : onHand;
        long reservedValue = reserved == null ? 0L : reserved;
        long lockedValue = locked == null ? 0L : locked;
        return Math.max(0L, onHandValue - reservedValue - lockedValue);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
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
