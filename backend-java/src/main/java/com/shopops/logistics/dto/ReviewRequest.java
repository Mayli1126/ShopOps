package com.shopops.logistics.dto;

import java.util.List;

public record ReviewRequest(
        String orderItemId,
        Integer rating,
        String content,
        List<String> images) {
}
