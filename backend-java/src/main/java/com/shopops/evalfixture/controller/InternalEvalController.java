package com.shopops.evalfixture.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.web.ApiResponse;
import com.shopops.evalfixture.dto.EvalCleanupRequest;
import com.shopops.evalfixture.dto.EvalFixtureRequest;
import com.shopops.evalfixture.dto.EvalFixtureResult;
import com.shopops.evalfixture.dto.EvalOperationAccepted;
import com.shopops.evalfixture.dto.EvalStoreCreateRequest;
import com.shopops.evalfixture.dto.EvalStoreResult;
import com.shopops.evalfixture.dto.EvalVerifyRequest;
import com.shopops.evalfixture.dto.EvalVerifyResult;
import com.shopops.evalfixture.service.EvalFixtureService;
import com.shopops.evalfixture.service.EvalStoreService;
import com.shopops.evalfixture.service.EvalVerifyService;
import com.shopops.internal.service.InternalAuthSupport;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal EVAL infrastructure APIs: X-Service-Token only, no user JWT. */
@RestController
@RequestMapping("/api/internal/eval")
public class InternalEvalController {
    private final InternalAuthSupport authSupport;
    private final EvalStoreService storeService;
    private final EvalFixtureService fixtureService;
    private final EvalVerifyService verifyService;

    public InternalEvalController(InternalAuthSupport authSupport, EvalStoreService storeService,
                                  EvalFixtureService fixtureService,
                                  EvalVerifyService verifyService) {
        this.authSupport = authSupport;
        this.storeService = storeService;
        this.fixtureService = fixtureService;
        this.verifyService = verifyService;
    }

    @PostMapping("/stores")
    public ResponseEntity<ApiResponse<EvalStoreResult>> createStore(
            @RequestHeader(value = "X-Service-Token", required = false) String serviceToken,
            @RequestBody(required = false) EvalStoreCreateRequest request) {
        authSupport.verifyServiceToken(serviceToken);
        return ResponseEntity.status(201).body(ApiResponse.ok(storeService.create(request)));
    }

    @PostMapping("/cleanup")
    public ApiResponse<EvalOperationAccepted> cleanup(
            @RequestHeader(value = "X-Service-Token", required = false) String serviceToken,
            @RequestBody(required = false) EvalCleanupRequest request) {
        authSupport.verifyServiceToken(serviceToken);
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        return ApiResponse.ok(storeService.cleanup(request.storeId(), request.evalRunId()));
    }

    @PostMapping("/fixtures")
    public ApiResponse<EvalFixtureResult> fixtures(
            @RequestHeader(value = "X-Service-Token", required = false) String serviceToken,
            @RequestBody(required = false) EvalFixtureRequest request) {
        authSupport.verifyServiceToken(serviceToken);
        return ApiResponse.ok(fixtureService.apply(request));
    }

    @PostMapping("/verify")
    public ApiResponse<EvalVerifyResult> verify(
            @RequestHeader(value = "X-Service-Token", required = false) String serviceToken,
            @RequestBody(required = false) EvalVerifyRequest request) {
        authSupport.verifyServiceToken(serviceToken);
        return ApiResponse.ok(verifyService.verify(request));
    }
}
