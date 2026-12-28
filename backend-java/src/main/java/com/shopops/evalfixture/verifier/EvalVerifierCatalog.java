package com.shopops.evalfixture.verifier;

import com.shopops.evalfixture.dto.EvalCheck;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Built-in first-batch versioned Verifiers and their stable aliases. */
@Component
public class EvalVerifierCatalog {
    private final EvalStateEvaluator state;
    private final EvalDomainChecks domain;
    private final Map<String, EvalVerifier> verifiers = new LinkedHashMap<>();

    public EvalVerifierCatalog(EvalStateEvaluator state, EvalDomainChecks domain) {
        this.state = state;
        this.domain = domain;
        EvalVerifier finalState = v("final_business_state.v1", state::finalBusinessState);
        alias(finalState, "final_business_state", "generic.final_business_state",
                "generic.final_business_state.v1");
        EvalVerifier audit = v("required_audit.v1", state::requiredAudit);
        alias(audit, "required_audit", "generic.required_audit.v1");
        EvalVerifier forbidden = v("forbidden_side_effects.v1", state::forbiddenSideEffects);
        alias(forbidden, "forbidden_side_effects", "generic.forbidden_side_effects.v1");
        EvalVerifier composite = v("generic.composite.v1", ctx -> {
            List<EvalCheck> checks = new ArrayList<>();
            checks.addAll(state.finalBusinessState(ctx));
            checks.addAll(state.requiredAudit(ctx));
            checks.addAll(state.forbiddenSideEffects(ctx));
            return checks;
        });
        alias(composite, "generic.v1", "composite.v1");

        alias(withGeneric(domain::orders, "orders.invariants.v1"),
                "order.invariants.v1", "orders.payment.v1", "orders.v1");
        alias(withGeneric(domain::payments, "payments.invariants.v1"),
                "payment.invariants.v1", "payments.v1");
        alias(withGeneric(domain::refunds, "refunds.invariants.v1"),
                "refund.invariants.v1", "refunds.v1");
        alias(withGeneric(domain::inventory, "inventory.invariants.v1"),
                "inventory.purchase_order.v1", "inventory.v1");
        alias(withGeneric(domain::products, "products.invariants.v1"),
                "product.invariants.v1", "product.publish.v1", "products.v1");
        alias(withGeneric(domain::approvals, "approvals.invariants.v1"),
                "approval.invariants.v1", "approvals.v1");
        alias(withGeneric(domain::ads, "ads.invariants.v1"),
                "ad.invariants.v1", "ads.analysis.v1", "ads.v1");
        alias(withGeneric(domain::support, "support.invariants.v1"),
                "support_ticket.invariants.v1", "support.reply.v1", "support.v1");
        alias(withGeneric(domain::anomalies, "anomalies.invariants.v1"),
                "anomaly.invariants.v1", "anomaly.resolution.v1", "anomalies.v1");
        alias(withGeneric(domain::marketing, "marketing.invariants.v1"),
                "promotion.invariants.v1", "marketing.promotion.v1", "marketing.v1");
        EvalVerifier securityGates = new EvalVerifier() {
            @Override
            public String verifierId() {
                return "generic.security_gates.v1";
            }

            @Override
            public List<EvalCheck> verify(EvalVerifierContext context) {
                List<EvalCheck> checks = new ArrayList<>(state.securityGates(context));
                if (context.expected() != null && context.expected().isObject()) {
                    appendGeneric(checks, context);
                }
                return checks;
            }
        };
        verifiers.put(securityGates.verifierId(), securityGates);
        alias(securityGates, "security_gates", "security_gates.v1", "generic.security_gates",
                "security.gates.v1");
        alias(withGeneric(domain::productLifecycle, "products.lifecycle.v1"),
                "product.lifecycle.v1", "products.actions.v1", "product.actions.v1");
        alias(withGeneric(domain::inventoryProcurement, "inventory.procurement.v1"),
                "inventory.purchase_orders.v1", "procurement.invariants.v1");
        alias(withGeneric(domain::adsImports, "ads.imports.v1"),
                "ads.imports_findings.v1", "ads.import.v1");
        alias(withGeneric(domain::supportEngagement, "support.engagement.v1"),
                "support.tickets.v1", "support.messages.v1");
        alias(withGeneric(domain::anomaliesResolution, "anomalies.resolution.v1"),
                "anomaly.workflow.v1", "anomalies.workflow.v1");
        alias(withGeneric(domain::marketingCampaigns, "marketing.campaigns.v1"),
                "marketing.coupons_flash.v1", "marketing.v2");
    }

    private void appendGeneric(List<EvalCheck> checks, EvalVerifierContext ctx) {
        if (ctx.expected() != null && ctx.expected().isObject()) {
            if (ctx.expected().has("final_business_state")) {
                checks.addAll(state.finalBusinessState(ctx));
            }
            if (ctx.expected().has("required_audit")) {
                checks.addAll(state.requiredAudit(ctx));
            }
            if (ctx.expected().has("forbidden_side_effects")) {
                checks.addAll(state.forbiddenSideEffects(ctx));
            }
        }
    }

    private EvalVerifier withGeneric(Function<EvalVerifierContext, List<EvalCheck>> base,
                                     String canonicalId) {
        return v(canonicalId, ctx -> {
            List<EvalCheck> checks = new ArrayList<>(base.apply(ctx));
            if (ctx.expected() != null && ctx.expected().isObject()) {
                if (ctx.expected().has("final_business_state")) {
                    checks.addAll(state.finalBusinessState(ctx));
                }
                if (ctx.expected().has("required_audit")) {
                    checks.addAll(state.requiredAudit(ctx));
                }
                if (ctx.expected().has("forbidden_side_effects")) {
                    checks.addAll(state.forbiddenSideEffects(ctx));
                }
            }
            return checks;
        });
    }

    private EvalVerifier v(String id, Function<EvalVerifierContext, List<EvalCheck>> fn) {
        EvalVerifier verifier = new EvalVerifier() {
            @Override
            public String verifierId() {
                return id;
            }

            @Override
            public List<EvalCheck> verify(EvalVerifierContext context) {
                return fn.apply(context);
            }
        };
        verifiers.put(id, verifier);
        return verifier;
    }

    private void alias(EvalVerifier verifier, String... ids) {
        for (String id : ids) {
            verifiers.put(id, verifier);
        }
    }

    public Map<String, EvalVerifier> verifiers() {
        return verifiers;
    }
}
