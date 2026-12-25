package com.shopops.approval.spi;

import com.fasterxml.jackson.databind.JsonNode;

public record ActionExecutionResult(JsonNode result) {
}
