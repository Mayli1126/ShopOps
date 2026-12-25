package com.shopops.aftersales.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record InspectionRequest(String result, String notes, JsonNode evidence) {
}
