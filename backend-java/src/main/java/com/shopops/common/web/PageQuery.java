package com.shopops.common.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * Pagination contract (implementation doc §1.4): page starts at 1, page_size defaults to 20 and
 * must not exceed 100.
 */
public record PageQuery(@Min(1) int page, @Min(1) @Max(100) int pageSize) {
    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    public static PageQuery of(Integer page, Integer pageSize) {
        return new PageQuery(page == null ? DEFAULT_PAGE : page,
                pageSize == null ? DEFAULT_PAGE_SIZE : pageSize);
    }

    public long offset() {
        return (long) (page - 1) * pageSize;
    }
}
