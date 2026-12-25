package com.shopops.logistics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.logistics.dto.LogisticsEventResponse;
import com.shopops.logistics.dto.LogisticsResponse;
import com.shopops.logistics.dto.ReviewResponse;
import com.shopops.logistics.repository.LogisticsRows.LogisticsEventRow;
import com.shopops.logistics.repository.LogisticsRows.LogisticsRow;
import com.shopops.logistics.repository.ReviewRows.ReviewRow;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** Maps logistics/review rows to D23 response DTOs (never exposes external_event_id). */
@Component
public class LogisticsViewMapper {
    private final LogisticsFeatureGuard featureGuard;
    private final ObjectMapper objectMapper;

    public LogisticsViewMapper(LogisticsFeatureGuard featureGuard, ObjectMapper objectMapper) {
        this.featureGuard = featureGuard;
        this.objectMapper = objectMapper;
    }

    public LogisticsResponse toResponse(LogisticsRow row, List<LogisticsEventRow> events) {
        List<LogisticsEventResponse> eventResponses = new ArrayList<>();
        if (events != null) {
            for (LogisticsEventRow event : events) {
                eventResponses.add(toEventResponse(event));
            }
        }
        return new LogisticsResponse(
                row.id(),
                row.storeId(),
                row.orderId(),
                row.shipmentType(),
                row.reshipmentId(),
                row.trackingNo(),
                row.carrier(),
                row.status(),
                LogisticsSupport.isoInstant(row.shippedAt()),
                LogisticsSupport.isoInstant(row.deliveredAt()),
                eventResponses,
                LogisticsSupport.isoInstant(row.createdAt()),
                LogisticsSupport.isoInstant(row.updatedAt()),
                featureGuard.mockInfo());
    }

    public com.shopops.logistics.dto.MockLogisticsInfo mockInfoForLogistics() {
        return featureGuard.mockInfo();
    }

    public LogisticsEventResponse toEventResponse(LogisticsEventRow row) {
        return new LogisticsEventResponse(
                row.id(),
                row.logisticsId(),
                row.eventCode(),
                LogisticsSupport.sanitizeDescription(row.description()),
                LogisticsSupport.isoInstant(row.eventTime()),
                LogisticsSupport.isoInstant(row.createdAt()));
    }

    public ReviewResponse toReviewResponse(ReviewRow row) {
        return new ReviewResponse(
                row.id(),
                row.orderItemId(),
                row.productId(),
                row.skuId(),
                row.userId(),
                row.rating(),
                row.content(),
                readImages(row.imagesJson()),
                row.status(),
                row.orderId(),
                row.storeId(),
                LogisticsSupport.isoInstant(row.createdAt()),
                LogisticsSupport.isoInstant(row.updatedAt()));
    }

    private List<String> readImages(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node == null || !node.isArray()) {
                return null;
            }
            List<String> values = new ArrayList<>();
            for (JsonNode item : node) {
                if (item.isTextual()) {
                    values.add(item.asText());
                }
            }
            return values;
        } catch (Exception ex) {
            return null;
        }
    }
}
