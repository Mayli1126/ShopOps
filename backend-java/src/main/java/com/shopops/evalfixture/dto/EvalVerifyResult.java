package com.shopops.evalfixture.dto;

import java.util.List;

public record EvalVerifyResult(boolean passed, List<EvalCheck> checks, String failureType) {
}
