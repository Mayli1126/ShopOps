package com.shopops.catalog.dto;

public record CategoryResponse(
        String id,
        String name,
        String parentId,
        int sortNo,
        String status) {
}
