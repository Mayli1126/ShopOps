package com.shopops.evalfixture.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record EvalFixtureRequest(String storeId, String caseId, JsonNode fixture, String clock) {
}
