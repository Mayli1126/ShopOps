package com.shopops.logistics.controller;

import com.shopops.common.web.ApiResponse;
import com.shopops.logistics.dto.LogisticsCallbackAck;
import com.shopops.logistics.service.LogisticsCallbackProcessor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** D5 logistics callback: no user JWT; signature/timestamp/idempotency are authoritative. */
@RestController
@RequestMapping("/api/callbacks/logistics")
public class LogisticsCallbackController {
    private final LogisticsCallbackProcessor callbackProcessor;

    public LogisticsCallbackController(LogisticsCallbackProcessor callbackProcessor) {
        this.callbackProcessor = callbackProcessor;
    }

    @PostMapping("/{provider}")
    public ApiResponse<LogisticsCallbackAck> callback(
            @PathVariable("provider") String provider,
            @RequestHeader(value = "X-Callback-Id", required = false) String callbackId,
            @RequestHeader(value = "X-Callback-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Callback-Signature", required = false) String signature,
            @RequestBody(required = false) byte[] rawBody) {
        return ApiResponse.ok(callbackProcessor.handle(provider, callbackId, timestamp, signature,
                rawBody));
    }
}
