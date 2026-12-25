package com.shopops.logistics.service;

import com.shopops.authz.Permission;
import com.shopops.authz.StoreAuthzService;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.logistics.dto.LogisticsResponse;
import com.shopops.logistics.repository.LogisticsRepository;
import com.shopops.logistics.repository.LogisticsRows.LogisticsRow;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;

/** Owner/ops logistics queries; query methods are reusable by future T14/T24 read surfaces. */
@Service
public class LogisticsQueryService {
    private final OrderRepository orderRepository;
    private final LogisticsRepository logisticsRepository;
    private final LogisticsViewMapper viewMapper;
    private final StoreAuthzService authzService;
    private final SecurityAuditService securityAuditService;

    public LogisticsQueryService(OrderRepository orderRepository,
                                 LogisticsRepository logisticsRepository,
                                 LogisticsViewMapper viewMapper,
                                 StoreAuthzService authzService,
                                 SecurityAuditService securityAuditService) {
        this.orderRepository = orderRepository;
        this.logisticsRepository = logisticsRepository;
        this.viewMapper = viewMapper;
        this.authzService = authzService;
        this.securityAuditService = securityAuditService;
    }

    public LogisticsResponse getForOwner(String userId, String orderId) {
        if (!LogisticsSupport.isUuid(orderId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        orderRepository.findOwnedById(orderId, userId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        LogisticsRow logistics = logisticsRepository.findOriginalByOrderId(orderId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "物流单不存在"));
        return viewMapper.toResponse(logistics,
                logisticsRepository.listEventsByLogisticsId(logistics.id()));
    }

    public LogisticsResponse getForStore(String userId, String storeId, String orderId) {
        if (!LogisticsSupport.isUuid(orderId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        OrderRow order = orderRepository.findById(orderId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!storeId.equals(order.storeId())) {
            securityAuditService.recordAccessDenied(order.storeId(), userId,
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "order_belongs_to_other_store", null);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        if (!authzService.hasPermission(userId, storeId, Permission.OPS_READ)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "无权读取物流");
        }
        LogisticsRow logistics = logisticsRepository.findOriginalByOrderId(orderId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "物流单不存在"));
        return viewMapper.toResponse(logistics,
                logisticsRepository.listEventsByLogisticsId(logistics.id()));
    }

    /** Store-scoped lookup by tracking number for future T14/T24 consumers. */
    public Optional<LogisticsResponse> getForStoreByTrackingNo(String userId, String storeId,
                                                               String trackingNo) {
        if (trackingNo == null || trackingNo.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "tracking_no 不能为空",
                    Map.of("field", "tracking_no"));
        }
        LogisticsRow logistics = logisticsRepository.findByTrackingNo(trackingNo.trim()).orElse(null);
        if (logistics == null) {
            return Optional.empty();
        }
        if (!storeId.equals(logistics.storeId())) {
            securityAuditService.recordAccessDenied(logistics.storeId(), userId,
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "logistics_belongs_to_other_store", null);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        return Optional.of(viewMapper.toResponse(logistics,
                logisticsRepository.listEventsByLogisticsId(logistics.id())));
    }
}
