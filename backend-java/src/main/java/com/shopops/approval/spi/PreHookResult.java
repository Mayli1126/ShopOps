package com.shopops.approval.spi;

import com.fasterxml.jackson.databind.JsonNode;

public record PreHookResult(
        JsonNode effectiveParams,
        String bizId,
        Long expectedBizVersion,
        String summary,
        JsonNode evidence) {
}
