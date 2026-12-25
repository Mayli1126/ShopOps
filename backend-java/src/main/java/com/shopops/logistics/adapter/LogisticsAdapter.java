package com.shopops.logistics.adapter;

import java.util.List;

/**
 * T10 logistics provider adapter. v1 Mock adapter; T12 return-logistics/reshipment can extend
 * through LogisticsExtension without modifying the ORIGINAL shipment flow.
 */
public interface LogisticsAdapter {
    String provider();

    ShipmentCreation createShipment(ShipmentCreateCommand command);

    boolean verifyCallbackSignature(String timestamp, String callbackId, byte[] rawBody,
                                    String signature);

    record ShipmentItem(String orderItemId, String skuId, int quantity) {
    }

    record ShipmentCreateCommand(String orderId, String carrier, List<ShipmentItem> items) {
    }

    record ShipmentCreation(String trackingNo, String status) {
    }
}
