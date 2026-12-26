package com.shopops.support.dto;

public record SupportTicketCreateRequest(String orderId, String intent, String content) {
}
