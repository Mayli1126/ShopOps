package com.shopops.store.dto;

import jakarta.validation.constraints.Size;

public record StoreUpdateRequest(
        @Size(max = 128, message = "店铺名称不能超过 128 个字符")
        String name,
        @Size(max = 64, message = "时区不能超过 64 个字符")
        String timezone) {
}
