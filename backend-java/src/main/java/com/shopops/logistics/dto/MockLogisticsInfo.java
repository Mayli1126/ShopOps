package com.shopops.logistics.dto;

import java.util.List;

public record MockLogisticsInfo(boolean available, String provider, List<String> eventCodes) {
}
