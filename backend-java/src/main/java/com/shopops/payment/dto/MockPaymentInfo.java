package com.shopops.payment.dto;

import java.util.List;

public record MockPaymentInfo(boolean available, String provider, List<String> outcomes) {
}
