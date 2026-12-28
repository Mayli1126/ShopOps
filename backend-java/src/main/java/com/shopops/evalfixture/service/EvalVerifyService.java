package com.shopops.evalfixture.service;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.support.OpsSupport;
import com.shopops.evalfixture.dto.EvalVerifyRequest;
import com.shopops.evalfixture.dto.EvalVerifyResult;
import com.shopops.evalfixture.service.EvalStoreService.StoreInfo;
import com.shopops.evalfixture.verifier.EvalVerifierContext;
import com.shopops.evalfixture.verifier.VerifierRegistry;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** Read-only deterministic verification entrypoint for EVAL stores. */
@Service
public class EvalVerifyService {
    private final EvalStoreService storeService;
    private final VerifierRegistry verifierRegistry;

    public EvalVerifyService(EvalStoreService storeService, VerifierRegistry verifierRegistry) {
        this.storeService = storeService;
        this.verifierRegistry = verifierRegistry;
    }

    public EvalVerifyResult verify(EvalVerifyRequest request) {
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        if (request.evalRunId() == null || request.evalRunId().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "eval_run_id 不能为空",
                    Map.of("field", "eval_run_id"));
        }
        String evalRunId = request.evalRunId().trim();
        if (request.caseId() == null || request.caseId().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "case_id 不能为空",
                    Map.of("field", "case_id"));
        }
        if (request.repeatNo() == null || request.repeatNo() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "repeat_no 必须为非负整数",
                    Map.of("field", "repeat_no"));
        }
        if (request.refMap() == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "ref_map 不能为空",
                    Map.of("field", "ref_map"));
        }
        Map<String, String> refMap = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : request.refMap().entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()
                    || entry.getValue() == null || entry.getValue().isBlank()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "ref_map 键值必须为非空字符串",
                        Map.of("field", "ref_map"));
            }
            refMap.put(entry.getKey(), entry.getValue());
        }
        if (request.expected() == null || !request.expected().isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected 必须为对象",
                    Map.of("field", "expected"));
        }
        if (request.verifier() == null || request.verifier().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "verifier 不能为空",
                    Map.of("field", "verifier"));
        }
        StoreInfo store = storeService.requireEvalStore(request.storeId(), true);
        if (store.evalRunId() != null && !store.evalRunId().equals(evalRunId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "eval_run_id 与店铺不匹配");
        }
        EvalVerifierContext context = new EvalVerifierContext(store.id(), evalRunId,
                request.caseId().trim(), request.repeatNo(), Map.copyOf(refMap),
                request.expected());
        return verifierRegistry.verify(request.verifier().trim(), context);
    }
}
