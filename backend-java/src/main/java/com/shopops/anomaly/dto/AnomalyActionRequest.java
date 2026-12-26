package com.shopops.anomaly.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record AnomalyActionRequest(String actionType, JsonNode params) {
}
