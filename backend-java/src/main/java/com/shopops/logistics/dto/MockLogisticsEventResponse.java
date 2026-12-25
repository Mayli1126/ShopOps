package com.shopops.logistics.dto;

public record MockLogisticsEventResponse(
        String callbackId,
        String orderId,
        String logisticsId,
        String trackingNo,
        String eventCode,
        String eventTime,
        String logisticsStatus,
        String orderStatus,
        String outcome,
        String reason) {
}
