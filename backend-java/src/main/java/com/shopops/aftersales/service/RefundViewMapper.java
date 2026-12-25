package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.aftersales.dto.RefundItemResponse;
import com.shopops.aftersales.dto.RefundResponse;
import com.shopops.aftersales.dto.ReturnOrderResponse;
import com.shopops.aftersales.repository.RefundItemRepository;
import com.shopops.aftersales.repository.RefundRows.RefundItemRow;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.aftersales.repository.ReturnOrderRepository;
import com.shopops.aftersales.repository.ReturnOrderRows.ReturnOrderRow;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** Maps refund/return rows to D24 Refund/ReturnOrder responses. */
@Component
public class RefundViewMapper {
    private final RefundItemRepository refundItemRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final ObjectMapper objectMapper;

    public RefundViewMapper(RefundItemRepository refundItemRepository,
                            ReturnOrderRepository returnOrderRepository,
                            ObjectMapper objectMapper) {
        this.refundItemRepository = refundItemRepository;
        this.returnOrderRepository = returnOrderRepository;
        this.objectMapper = objectMapper;
    }

    public RefundResponse toResponse(RefundRow row) {
        List<RefundItemResponse> items = new ArrayList<>();
        for (RefundItemRow item : refundItemRepository.listByRefundId(row.id())) {
            items.add(new RefundItemResponse(
                    item.orderItemId(),
                    item.quantity(),
                    item.amountCents(),
                    item.productId(),
                    item.skuId(),
                    item.title(),
                    readJson(item.specJson())));
        }
        ReturnOrderResponse returnOrder = returnOrderRepository.findByRefundId(row.id())
                .map(this::toReturnOrderResponse).orElse(null);
        return new RefundResponse(
                row.id(),
                row.orderId(),
                row.storeId(),
                row.refundType(),
                row.status(),
                row.reasonCode(),
                row.reasonText(),
                row.amountCents(),
                row.itemRefundCents(),
                row.freightRefundCents(),
                row.approvalId(),
                row.requesterUserId(),
                row.paymentRefundNo(),
                row.externalRefundNo(),
                row.failureReason(),
                row.completedAt(),
                items,
                returnOrder,
                row.createdAt(),
                row.updatedAt());
    }

    public ReturnOrderResponse toReturnOrderResponse(ReturnOrderRow row) {
        return new ReturnOrderResponse(
                row.id(),
                row.refundId(),
                row.storeId(),
                row.orderId(),
                row.trackingNo(),
                row.status(),
                row.shippedAt(),
                row.receivedAt(),
                row.inspectionResult(),
                row.inspectedBy(),
                row.inspectedAt(),
                row.notes(),
                row.createdAt(),
                row.updatedAt());
    }

    private JsonNode readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && !node.isNull() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }
}
