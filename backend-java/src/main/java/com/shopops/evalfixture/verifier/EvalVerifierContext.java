package com.shopops.evalfixture.verifier;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

public record EvalVerifierContext(
        String storeId,
        String evalRunId,
        String caseId,
        Integer repeatNo,
        Map<String, String> refMap,
        JsonNode expected) {
}
