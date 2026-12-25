package com.shopops.store.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.store.dto.MemberCreateRequest;
import com.shopops.store.dto.MemberUpdateRequest;
import com.shopops.store.dto.OperationAcceptedResponse;
import com.shopops.store.dto.StoreCreateRequest;
import com.shopops.store.dto.StoreMemberResponse;
import com.shopops.store.dto.StoreResponse;
import com.shopops.store.dto.StoreUpdateRequest;
import com.shopops.store.service.StoreMemberService;
import com.shopops.store.service.StoreService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/stores")
public class StoreController {
    private final StoreService storeService;
    private final StoreMemberService storeMemberService;

    public StoreController(StoreService storeService, StoreMemberService storeMemberService) {
        this.storeService = storeService;
        this.storeMemberService = storeMemberService;
    }

    @GetMapping
    public ApiResponse<PageResult<StoreResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize) {
        String userId = requireUser(principal);
        PageQuery query = StoreService.validatePageQuery(page, pageSize);
        return ApiResponse.ok(storeService.list(userId, query));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<StoreResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @Valid @RequestBody StoreCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        StoreResponse created = storeService.create(requireUser(principal), request);
        return ResponseEntity.status(201).body(ApiResponse.ok(created));
    }

    @GetMapping("/{storeId}")
    public ApiResponse<StoreResponse> get(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("storeId") String storeId) {
        return ApiResponse.ok(storeService.get(requireUser(principal), storeId));
    }

    @PatchMapping("/{storeId}")
    public ApiResponse<StoreResponse> update(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("storeId") String storeId,
            @RequestBody StoreUpdateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        return ApiResponse.ok(storeService.update(requireUser(principal), storeId, request));
    }

    @GetMapping("/{storeId}/members")
    public ApiResponse<PageResult<StoreMemberResponse>> listMembers(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("storeId") String storeId,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize) {
        PageQuery query = StoreService.validatePageQuery(page, pageSize);
        return ApiResponse.ok(storeMemberService.list(requireUser(principal), storeId, query));
    }

    @PostMapping("/{storeId}/members")
    public ResponseEntity<ApiResponse<StoreMemberResponse>> addMember(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("storeId") String storeId,
            @Valid @RequestBody MemberCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        StoreMemberResponse created = storeMemberService.add(requireUser(principal), storeId, request);
        return ResponseEntity.status(201).body(ApiResponse.ok(created));
    }

    @PatchMapping("/{storeId}/members/{userId}")
    public ApiResponse<StoreMemberResponse> updateMember(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("storeId") String storeId,
            @PathVariable("userId") String userId,
            @RequestBody MemberUpdateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        return ApiResponse.ok(storeMemberService.update(requireUser(principal), storeId, userId, request));
    }

    @DeleteMapping("/{storeId}/members/{userId}")
    public ApiResponse<OperationAcceptedResponse> removeMember(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("storeId") String storeId,
            @PathVariable("userId") String userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        return ApiResponse.ok(storeMemberService.remove(requireUser(principal), storeId, userId));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }

    private static void validateIdempotencyKey(String value) {
        if (value != null && !value.isBlank() && (value.length() < 8 || value.length() > 128)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
        }
    }
}
