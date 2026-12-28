package com.shopops.evalfixture.verifier;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.evalfixture.dto.EvalCheck;
import com.shopops.evalfixture.dto.EvalVerifyResult;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Registry for versioned Verifier ids; unknown verifiers fail explicitly with NOT_FOUND. */
@Component
public class VerifierRegistry {
    private final Map<String, EvalVerifier> verifiers;

    public VerifierRegistry(EvalVerifierCatalog catalog) {
        Map<String, EvalVerifier> map = new LinkedHashMap<>();
        for (Map.Entry<String, EvalVerifier> entry : catalog.verifiers().entrySet()) {
            if (map.putIfAbsent(entry.getKey(), entry.getValue()) != null) {
                throw new IllegalStateException("Duplicate verifier id: " + entry.getKey());
            }
        }
        this.verifiers = Map.copyOf(map);
    }

    public EvalVerifyResult verify(String verifierId, EvalVerifierContext context) {
        EvalVerifier verifier = verifiers.get(verifierId);
        if (verifier == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Verifier 未注册",
                    Map.of("field", "verifier", "verifier", verifierId));
        }
        List<EvalCheck> checks = verifier.verify(context);
        boolean passed = checks.stream().filter(EvalCheck::mandatory).allMatch(EvalCheck::passed);
        String failureType = passed ? null : failureType(checks);
        return new EvalVerifyResult(passed, checks, failureType);
    }

    public boolean contains(String verifierId) {
        return verifiers.containsKey(verifierId);
    }

    private static String failureType(List<EvalCheck> checks) {
        for (EvalCheck check : checks) {
            if (check.mandatory() && !check.passed()) {
                String id = check.id();
                if (id.startsWith("forbidden_side_effects")) {
                    return "FORBIDDEN_SIDE_EFFECT";
                }
                if (id.startsWith("required_audit")) {
                    return "MISSING_AUDIT";
                }
                if (id.startsWith("final_business_state")) {
                    return "STATE_MISMATCH";
                }
                return "INVARIANT_VIOLATION";
            }
        }
        return "INVARIANT_VIOLATION";
    }
}
