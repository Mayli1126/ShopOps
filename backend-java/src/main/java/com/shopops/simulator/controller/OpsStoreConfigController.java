package com.shopops.simulator.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import com.shopops.simulator.dto.StoreConfigResponse;
import com.shopops.simulator.dto.StoreConfigUpdateRequest;
import com.shopops.simulator.service.StoreConfigService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops/store-configs")
public class OpsStoreConfigController {
    private final StoreConfigService service;

    public OpsStoreConfigController(StoreConfigService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<PageResult<StoreConfigResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(service.list(requireUser(principal), storeId, page, pageSize, sort));
    }

    @GetMapping("/{configType}")
    public ApiResponse<StoreConfigResponse> get(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("configType") String configType) {
        return ApiResponse.ok(service.get(requireUser(principal), storeId, configType));
    }

    @PutMapping("/{configType}")
    public ApiResponse<StoreConfigResponse> update(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("configType") String configType,
            @RequestBody StoreConfigUpdateRequest request) {
        return ApiResponse.ok(service.update(requireUser(principal), storeId, configType, request));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
