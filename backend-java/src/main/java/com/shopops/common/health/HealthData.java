package com.shopops.common.health;

public record HealthData(String status, String service, String version) {
}
