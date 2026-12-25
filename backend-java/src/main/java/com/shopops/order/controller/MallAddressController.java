package com.shopops.order.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import com.shopops.order.dto.AddressRequest;
import com.shopops.order.dto.AddressResponse;
import com.shopops.order.dto.AddressUpdateRequest;
import com.shopops.order.service.AddressService;
import com.shopops.store.dto.OperationAcceptedResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mall/addresses")
public class MallAddressController {
    private final AddressService addressService;

    public MallAddressController(AddressService addressService) {
        this.addressService = addressService;
    }

    @GetMapping
    public ApiResponse<PageResult<AddressResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize) {
        return ApiResponse.ok(addressService.list(requireUser(principal), page, pageSize));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<AddressResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestBody AddressRequest request) {
        return ResponseEntity.status(201).body(ApiResponse.ok(
                addressService.create(requireUser(principal), request)));
    }

    @PatchMapping("/{id}")
    public ApiResponse<AddressResponse> update(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id,
            @RequestBody AddressUpdateRequest request) {
        return ApiResponse.ok(addressService.update(requireUser(principal), id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<OperationAcceptedResponse> delete(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id) {
        return ApiResponse.ok(addressService.delete(requireUser(principal), id));
    }

    @PostMapping("/{id}/default")
    public ApiResponse<AddressResponse> setDefault(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id) {
        return ApiResponse.ok(addressService.setDefault(requireUser(principal), id));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
