package com.shopops.inventory.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.CsvExportSupport;
import com.shopops.common.web.PageResult;
import org.springframework.http.ResponseEntity;
import java.util.ArrayList;
import java.util.List;
import com.shopops.inventory.dto.InventoryAlertCloseRequest;
import com.shopops.inventory.dto.InventoryAlertResponse;
import com.shopops.inventory.dto.InventoryPolicyResponse;
import com.shopops.inventory.dto.InventoryPolicyUpdateRequest;
import com.shopops.inventory.dto.InventoryResponse;
import com.shopops.inventory.service.InventoryAlertService;
import com.shopops.inventory.service.InventoryService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops/inventory")
public class InventoryController {
    private final InventoryService inventoryService;
    private final InventoryAlertService alertService;

    public InventoryController(InventoryService inventoryService,
                               InventoryAlertService alertService) {
        this.inventoryService = inventoryService;
        this.alertService = alertService;
    }

    @GetMapping
    public ApiResponse<PageResult<InventoryResponse>> listInventory(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "sku_id", required = false) String skuId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(inventoryService.listInventory(requireUser(principal), storeId,
                skuId, status, page, pageSize, sort));
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> exportInventory(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "sku_id", required = false) String skuId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "sort", required = false) String sort) {
        String userId = requireUser(principal);
        List<List<Object>> rows = new ArrayList<>();
        int page = 1;
        int pageSize = 100;
        while (rows.size() < 5000) {
            PageResult<InventoryResponse> batch = inventoryService.listInventory(
                    userId, storeId, skuId, status, page, pageSize, sort);
            if (batch.items().isEmpty()) {
                break;
            }
            for (InventoryResponse item : batch.items()) {
                if (rows.size() >= 5000) {
                    break;
                }
                rows.add(List.of(
                        nullSafe(item.skuCode()),
                        nullSafe(item.productTitle()),
                        nullSafe(item.specJson()),
                        item.onHand(),
                        item.reserved(),
                        item.locked(),
                        item.available(),
                        nullSafe(item.onOrderQty()),
                        nullSafe(item.targetStock()),
                        nullSafe(item.paidQty7d()),
                        nullSafe(item.netSalesQty7d()),
                        nullSafe(item.sellableDays()),
                        nullSafe(item.suggestedQty()),
                        item.alertTypes() == null ? "" : String.join("|", item.alertTypes()),
                        nullSafe(item.updatedAt())
                ));
            }
            if ((long) page * pageSize >= batch.total()) {
                break;
            }
            page++;
        }
        return CsvExportSupport.buildCsvResponse(
                "shopops-inventory.csv",
                List.of("SKU编码", "商品名称", "规格", "在库", "预占", "锁定", "可用",
                        "在途", "目标库存", "近7天支付件数", "近7天净销", "可售天数",
                        "建议补货", "预警类型", "更新时间"),
                rows);
    }

    private static Object nullSafe(Object value) {
        return value == null ? "" : value;
    }

    @GetMapping("/{skuId}")
    public ApiResponse<InventoryResponse> getInventory(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("skuId") String skuId) {
        return ApiResponse.ok(inventoryService.getInventory(requireUser(principal), storeId, skuId));
    }

    @GetMapping("/alerts")
    public ApiResponse<PageResult<InventoryAlertResponse>> listAlerts(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "alert_type", required = false) String alertType,
            @RequestParam(value = "sku_id", required = false) String skuId,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(alertService.listAlerts(requireUser(principal), storeId, status,
                alertType, skuId, page, pageSize, sort));
    }

    @PostMapping("/alerts/{id}/ack")
    public ApiResponse<InventoryAlertResponse> acknowledgeAlert(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String alertId) {
        return ApiResponse.ok(alertService.acknowledge(requireUser(principal), storeId, alertId));
    }

    @PostMapping("/alerts/{id}/close")
    public ApiResponse<InventoryAlertResponse> closeAlert(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String alertId,
            @RequestBody InventoryAlertCloseRequest request) {
        return ApiResponse.ok(alertService.close(requireUser(principal), storeId, alertId, request));
    }

    @GetMapping("/policies")
    public ApiResponse<PageResult<InventoryPolicyResponse>> listPolicies(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "sku_id", required = false) String skuId,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize) {
        return ApiResponse.ok(inventoryService.listPolicies(requireUser(principal), storeId,
                skuId, page, pageSize));
    }

    @PutMapping("/policies/{skuId}")
    public ApiResponse<InventoryPolicyResponse> updatePolicy(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("skuId") String skuId,
            @RequestBody InventoryPolicyUpdateRequest request) {
        return ApiResponse.ok(inventoryService.updatePolicy(requireUser(principal), storeId,
                skuId, request));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
