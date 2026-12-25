package com.shopops.common.web;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record PageResult<T>(List<T> items, long total, int page,
                            @JsonProperty("page_size") int pageSize) {
    public static <T> PageResult<T> of(List<T> items, long total, PageQuery query) {
        return new PageResult<>(List.copyOf(items), total, query.page(), query.pageSize());
    }
}
