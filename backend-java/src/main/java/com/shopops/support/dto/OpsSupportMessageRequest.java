package com.shopops.support.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record OpsSupportMessageRequest(String content, JsonNode citations) {
}
