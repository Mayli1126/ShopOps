package com.shopops.logistics.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.CsvExportSupport;
import com.shopops.common.web.PageResult;
import org.springframework.http.ResponseEntity;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import com.shopops.logistics.dto.LogisticsResponse;
import com.shopops.logistics.dto.MockLogisticsEventRequest;
import com.shopops.logistics.dto.MockLogisticsEventResponse;
import com.shopops.logistics.dto.ShipOrderRequest;
import com.shopops.logistics.service.LogisticsQueryService;
import com.shopops.logistics.service.MockLogisticsEventService;
import com.shopops.logistics.service.ShipmentService;
import com.shopops.order.dto.OrderResponse;
import com.shopops.order.service.OrderService;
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
@RequestMapping("/api/ops/orders")
public class OpsOrderController {
    private final OrderService orderService;
    private final ShipmentService shipmentService;
    private final LogisticsQueryService logisticsQueryService;
    private final MockLogisticsEventService mockLogisticsEventService;

    public OpsOrderController(OrderService orderService,
                              ShipmentService shipmentService,
                              LogisticsQueryService logisticsQueryService,
                              MockLogisticsEventService mockLogisticsEventService) {
        this.orderService = orderService;
        this.shipmentService = shipmentService;
        this.logisticsQueryService = logisticsQueryService;
        this.mockLogisticsEventService = mockLogisticsEventService;
    }

    @GetMapping
    public ApiResponse<PageResult<OrderResponse>> list(
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "risk_level", required = false) String riskLevel,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(orderService.listStoreOrders(storeId, from, to, status, riskLevel,
                page, pageSize, sort));
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> exportOrders(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "risk_level", required = false) String riskLevel,
            @RequestParam(value = "sort", required = false) String sort) {
        requireUser(principal);
        List<List<Object>> rows = new ArrayList<>();
        int page = 1;
        int pageSize = 100;
        while (rows.size() < 5000) {
            PageResult<OrderResponse> batch = orderService.listStoreOrders(
                    storeId, from, to, status, riskLevel, page, pageSize, sort);
            if (batch.items().isEmpty()) {
                break;
            }
            for (OrderResponse order : batch.items()) {
                if (rows.size() >= 5000) {
                    break;
                }
                // Deliberately omit customer PII (phone, recipient name, street address) from CSV exports.
                rows.add(List.of(
                        nullSafe(order.id()),
                        nullSafe(order.status()),
                        nullSafe(order.riskLevel()),
                        nullSafe(order.orderSource()),
                        formatYuan(order.payableCents()),
                        formatYuan(order.discountCents()),
                        formatYuan(order.freightCents()),
                        formatYuan(order.refundedCents()),
                        order.items() == null ? 0 : order.items().size(),
                        nullSafe(order.createdAt()),
                        nullSafe(order.paidAt()),
                        nullSafe(order.shippedAt()),
                        nullSafe(order.completedAt())
                ));
            }
            if ((long) page * pageSize >= batch.total()) {
                break;
            }
            page++;
        }
        return CsvExportSupport.buildCsvResponse(
                "shopops-orders.csv",
                List.of("订单ID", "状态", "风险等级", "来源", "应付金额(元)", "优惠金额(元)",
                        "运费(元)", "已退金额(元)", "明细行数", "下单时间", "支付时间",
                        "发货时间", "完成时间"),
                rows);
    }

    private static Object nullSafe(Object value) {
        return value == null ? "" : value;
    }

    private static String formatYuan(long cents) {
        return BigDecimal.valueOf(cents).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                .toPlainString();
    }

    @GetMapping("/{id}")
    public ApiResponse<OrderResponse> detail(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String orderId) {
        return ApiResponse.ok(orderService.getStoreOrder(requireUser(principal), storeId, orderId));
    }

    @GetMapping("/{id}/logistics")
    public ApiResponse<LogisticsResponse> logistics(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String orderId) {
        return ApiResponse.ok(logisticsQueryService.getForStore(
                requireUser(principal), storeId, orderId));
    }

    @PostMapping("/{id}/ship")
    public ApiResponse<LogisticsResponse> ship(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String orderId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody(required = false) ShipOrderRequest request) {
        return ApiResponse.ok(shipmentService.ship(requireUser(principal), storeId, orderId,
                idempotencyKey, request));
    }

    @PostMapping("/{id}/logistics/mock-event")
    public ApiResponse<MockLogisticsEventResponse> mockEvent(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String orderId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody MockLogisticsEventRequest request) {
        return ApiResponse.ok(mockLogisticsEventService.trigger(requireUser(principal), storeId,
                orderId, idempotencyKey, request));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
