package com.shopops.aftersales.service;

import com.shopops.aftersales.dto.RefundResponse;
import com.shopops.aftersales.repository.RefundRepository;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.order.repository.OrderRepository;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;

/** D24 refund read surfaces: owner detail and store-scoped ops list/detail. */
@Service
public class RefundQueryService {
    private static final int MAX_PAGE_SIZE = 100;

    private final OrderRepository orderRepository;
    private final RefundRepository refundRepository;
    private final RefundViewMapper viewMapper;
    private final SecurityAuditService securityAuditService;

    public RefundQueryService(OrderRepository orderRepository,
                              RefundRepository refundRepository,
                              RefundViewMapper viewMapper,
                              SecurityAuditService securityAuditService) {
        this.orderRepository = orderRepository;
        this.refundRepository = refundRepository;
        this.viewMapper = viewMapper;
        this.securityAuditService = securityAuditService;
    }

    public RefundResponse getOwner(String userId, String refundId) {
        if (!RefundSupport.isUuid(refundId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "退款单不存在");
        }
        RefundRow refund = refundRepository.findById(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        orderRepository.findOwnedById(refund.orderId(), userId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        return viewMapper.toResponse(refund);
    }

    public PageResult<RefundResponse> listOps(String userId, String storeId, String fromRaw,
                                              String toRaw, String statusRaw, String typeRaw,
                                              Integer page, Integer pageSize, String sortRaw) {
        PageQuery query = validatePage(page, pageSize);
        String sort = validateSort(sortRaw);
        String status = validateStatus(statusRaw);
        String type = validateType(typeRaw);
        LocalDateTime from = parseDateTime(fromRaw, "from");
        LocalDateTime to = parseDateTime(toRaw, "to");
        if (from != null && to != null) {
            if (from.isAfter(to)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 不能晚于 to",
                        java.util.Map.of("field", "from"));
            }
            if (Duration.between(from, to).toDays() > 366) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "时间范围不能超过 366 天",
                        java.util.Map.of("field", "from"));
            }
        }
        long total = refundRepository.countByStore(storeId, from, to, status, type);
        List<RefundResponse> items = refundRepository
                .listByStore(storeId, from, to, status, type, sort, query.pageSize(), query.offset())
                .stream().map(viewMapper::toResponse).toList();
        return PageResult.of(items, total, query);
    }

    public RefundResponse getOps(String userId, String storeId, String refundId) {
        RefundRow refund = requireStoreRefund(userId, storeId, refundId);
        return viewMapper.toResponse(refund);
    }

    public RefundRow requireStoreRefund(String userId, String storeId, String refundId) {
        if (!RefundSupport.isUuid(refundId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "退款单不存在");
        }
        RefundRow refund = refundRepository.findById(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        if (!storeId.equals(refund.storeId())) {
            securityAuditService.recordAccessDenied(refund.storeId(), userId,
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "refund_belongs_to_other_store", null);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                    ErrorCode.CROSS_STORE_ACCESS.description());
        }
        return refund;
    }

    private static PageQuery validatePage(Integer page, Integer pageSize) {
        PageQuery query = PageQuery.of(page, pageSize);
        if (query.page() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "page 必须大于等于 1",
                    java.util.Map.of("field", "page"));
        }
        if (query.pageSize() < 1 || query.pageSize() > MAX_PAGE_SIZE) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "page_size 超出范围",
                    java.util.Map.of("field", "page_size"));
        }
        return query;
    }

    private static String validateSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return "-created_at";
        }
        String value = sort.trim();
        if (!"created_at".equals(value) && !"-created_at".equals(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "排序字段仅支持 created_at",
                    java.util.Map.of("field", "sort", "allowed", "created_at,-created_at"));
        }
        return value;
    }

    private static String validateStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (!RefundSupport.STATUSES.contains(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "未知退款状态",
                    java.util.Map.of("field", "status"));
        }
        return value;
    }

    private static String validateType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (!RefundSupport.REFUND_TYPES.contains(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "未知退款类型",
                    java.util.Map.of("field", "refund_type"));
        }
        return value;
    }

    private static LocalDateTime parseDateTime(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value.trim()).withOffsetSameInstant(ZoneOffset.UTC)
                    .toLocalDateTime();
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDateTime.parse(value.trim());
            } catch (DateTimeParseException ex) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "时间格式不合法",
                        java.util.Map.of("field", field));
            }
        }
    }
}
