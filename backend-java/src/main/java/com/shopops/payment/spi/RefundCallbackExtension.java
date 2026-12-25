package com.shopops.payment.spi;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.payment.dto.PaymentCallbackAck;

import java.time.LocalDateTime;

/**
 * T12 extension point for verified refund callbacks. T09 registers no implementation; unsupported
 * non-payment event types are rejected with 400 VALIDATION_ERROR without being marked processed.
 */
public interface RefundCallbackExtension {
    boolean supports(String eventType);

    PaymentCallbackAck handle(String provider, String callbackId, JsonNode envelope,
                              LocalDateTime now);
}
