package com.shopops.inventory.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import com.shopops.inventory.dto.PurchaseOrderResponse;
import com.shopops.inventory.dto.PurchaseReceiptRequest;
import com.shopops.inventory.service.PurchaseOrderService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops/purchase-orders")
public class PurchaseOrderController {
    private final PurchaseOrderService purchaseOrderService;

    public PurchaseOrderController(PurchaseOrderService purchaseOrderService) {
        this.purchaseOrderService = purchaseOrderService;
    }

    @GetMapping
    public ApiResponse<PageResult<PurchaseOrderResponse>> listPurchaseOrders(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "sku_id", required = false) String skuId,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(purchaseOrderService.listPurchaseOrders(requireUser(principal),
                storeId, status, skuId, page, pageSize, sort));
    }

    @PostMapping("/{id}/receipts")
    public ResponseEntity<ApiResponse<PurchaseOrderResponse>> confirmReceipt(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String purchaseOrderId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody PurchaseReceiptRequest request) {
        PurchaseOrderResponse response = purchaseOrderService.confirmReceipt(
                requireUser(principal), storeId, purchaseOrderId, idempotencyKey, request);
        return ResponseEntity.status(201).body(ApiResponse.ok(response));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
