package com.shopops.simulator.dto;

import java.util.Map;

public record StoreConfigUpdateRequest(Map<String, Object> configJson) {
}
