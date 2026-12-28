package com.shopops.evalfixture.dto;

public record EvalCheck(
        String id,
        boolean mandatory,
        boolean passed,
        Object expected,
        Object actual,
        Object evidence) {
}
