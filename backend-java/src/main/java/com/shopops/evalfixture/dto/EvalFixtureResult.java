package com.shopops.evalfixture.dto;

import java.util.Map;

public record EvalFixtureResult(String storeId, Map<String, String> refMap) {
}
