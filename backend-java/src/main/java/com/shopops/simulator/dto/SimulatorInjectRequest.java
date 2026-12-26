package com.shopops.simulator.dto;

import java.util.Map;

public record SimulatorInjectRequest(String storeId, String type, Map<String, Object> params) {
}
