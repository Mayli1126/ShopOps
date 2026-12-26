package com.shopops.catalog.dto;

import java.util.List;

public record ProductCreateRequest(
        String spuCode,
        String categoryId,
        String title,
        String brand,
        String description,
        List<String> sellingPoints,
        List<String> images,
        List<ProductDraftSkuRequest> skus) {
}
