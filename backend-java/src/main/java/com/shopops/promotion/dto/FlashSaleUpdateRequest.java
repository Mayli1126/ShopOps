package com.shopops.promotion.dto;

import java.util.List;

public record FlashSaleUpdateRequest(String name, String startAt, String endAt,
                                     List<FlashSaleItemInput> items, Long expectedVersion) {
}
