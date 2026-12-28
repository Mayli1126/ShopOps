package com.shopops.evalfixture.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

public record EvalVerifyRequest(
        String evalRunId,
        String caseId,
        Integer repeatNo,
        String storeId,
        Map<String, String> refMap,
        JsonNode expected,
        String verifier) {
}
