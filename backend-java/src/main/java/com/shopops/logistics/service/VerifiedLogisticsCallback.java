package com.shopops.logistics.service;

import java.time.Instant;
import java.time.LocalDateTime;

/** D5-signature-verified and structurally validated logistics callback. */
public record VerifiedLogisticsCallback(
        String provider,
        String callbackId,
        String eventId,
        String eventType,
        String eventCode,
        String trackingNo,
        Instant eventTimeInstant,
        LocalDateTime eventTime,
        String description) {
}
