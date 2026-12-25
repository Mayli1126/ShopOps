package com.shopops.order.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record CartAddRequest(
        @NotBlank(message = "store_id 不能为空") String storeId,
        @NotBlank(message = "sku_id 不能为空") String skuId,
        @NotNull(message = "quantity 不能为空")
        @Min(value = 1, message = "quantity 必须大于 0") Integer quantity) {
}
