package com.shopops.anomaly.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record AnomalyPlanRequest(JsonNode planJson) {
}
