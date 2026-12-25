package com.shopops.catalog.controller;

import com.shopops.catalog.dto.CategoryResponse;
import com.shopops.catalog.dto.MallProductDetailResponse;
import com.shopops.catalog.dto.MallProductSummaryResponse;
import com.shopops.catalog.dto.MallStoreResponse;
import com.shopops.catalog.service.MallCatalogService;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mall")
public class MallCatalogController {
    private final MallCatalogService mallCatalogService;

    public MallCatalogController(MallCatalogService mallCatalogService) {
        this.mallCatalogService = mallCatalogService;
    }

    @GetMapping("/stores")
    public ApiResponse<PageResult<MallStoreResponse>> listStores(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize) {
        return ApiResponse.ok(mallCatalogService.listStores(page, pageSize));
    }

    @GetMapping("/categories")
    public ApiResponse<PageResult<CategoryResponse>> listCategories() {
        return ApiResponse.ok(mallCatalogService.listCategories());
    }

    @GetMapping("/products")
    public ApiResponse<PageResult<MallProductSummaryResponse>> listProducts(
            @RequestParam(value = "store_id", required = false) String storeId,
            @RequestParam(value = "category_id", required = false) String categoryId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(mallCatalogService.listProducts(
                storeId, categoryId, keyword, page, pageSize, sort));
    }

    @GetMapping("/products/{id}")
    public ApiResponse<MallProductDetailResponse> getProduct(
            @PathVariable("id") String id) {
        return ApiResponse.ok(mallCatalogService.getProduct(id));
    }
}
