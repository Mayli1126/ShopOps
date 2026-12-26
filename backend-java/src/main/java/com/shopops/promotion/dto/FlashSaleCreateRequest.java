package com.shopops.promotion.dto;

import java.util.List;

public record FlashSaleCreateRequest(String name, String startAt, String endAt,
                                     List<FlashSaleItemInput> items) {
}
