package com.shopops.logistics.dto;

public record LogisticsCallbackAck(
        boolean received,
        boolean duplicate,
        String outcome,
        String callbackId,
        String trackingNo,
        String logisticsId,
        String orderId,
        String logisticsStatus,
        String orderStatus,
        String eventTime,
        String reason) {
}
