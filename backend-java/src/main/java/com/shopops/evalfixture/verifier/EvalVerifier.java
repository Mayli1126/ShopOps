package com.shopops.evalfixture.verifier;

import com.shopops.evalfixture.dto.EvalCheck;

import java.util.List;

/** Versioned deterministic read-only verifier SPI. */
public interface EvalVerifier {
    String verifierId();

    List<EvalCheck> verify(EvalVerifierContext context);
}
