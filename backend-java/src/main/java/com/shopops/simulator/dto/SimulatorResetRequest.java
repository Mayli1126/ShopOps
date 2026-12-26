package com.shopops.simulator.dto;

import java.util.List;

public record SimulatorResetRequest(String batchId, String scope, List<String> storeIds) {
}
