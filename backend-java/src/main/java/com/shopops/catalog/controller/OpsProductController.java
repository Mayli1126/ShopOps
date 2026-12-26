package com.shopops.catalog.controller;

import com.shopops.catalog.dto.ComplianceResultResponse;
import com.shopops.catalog.dto.OpsProductDetailResponse;
import com.shopops.catalog.dto.ProductCreateRequest;
import com.shopops.catalog.dto.ProductUpdateRequest;
import com.shopops.catalog.service.OpsProductWriteService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import com.shopops.catalog.dto.OpsProductSummaryResponse;
import com.shopops.catalog.dto.ProductVersionResponse;
import com.shopops.catalog.service.OpsProductService;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops/products")
public class OpsProductController {
    private final OpsProductService opsProductService;
    private final OpsProductWriteService opsProductWriteService;

    public OpsProductController(OpsProductService opsProductService,
                                OpsProductWriteService opsProductWriteService) {
        this.opsProductService = opsProductService;
        this.opsProductWriteService = opsProductWriteService;
    }

    @GetMapping
    public ApiResponse<PageResult<OpsProductSummaryResponse>> listProducts(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "category_id", required = false) String categoryId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(opsProductService.listProducts(
                status, categoryId, keyword, page, pageSize, sort));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<OpsProductDetailResponse>> createProduct(
            @RequestBody ProductCreateRequest request) {
        return ResponseEntity.status(201).body(ApiResponse.ok(
                opsProductWriteService.create(request)));
    }

    @PutMapping("/{id}")
    public ApiResponse<OpsProductDetailResponse> updateProduct(
            @PathVariable("id") String id,
            @RequestBody ProductUpdateRequest request) {
        return ApiResponse.ok(opsProductWriteService.update(id, request));
    }

    @PostMapping("/{id}/compliance")
    public ApiResponse<ComplianceResultResponse> checkCompliance(
            @PathVariable("id") String id) {
        return ApiResponse.ok(opsProductWriteService.checkCompliance(id));
    }

    @GetMapping("/{id}")
    public ApiResponse<OpsProductDetailResponse> getProduct(@PathVariable("id") String id) {
        return ApiResponse.ok(opsProductService.getProduct(id));
    }

    @GetMapping("/{id}/versions")
    public ApiResponse<PageResult<ProductVersionResponse>> listVersions(
            @PathVariable("id") String id,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize) {
        return ApiResponse.ok(opsProductService.listVersions(id, page, pageSize));
    }
}
