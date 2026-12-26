package com.shopops.support.service;

import java.util.List;
import java.util.Set;

public final class SupportConstants {
    private SupportConstants() {
    }

    public static final Set<String> INTENTS = Set.of(
            "ORDER_STATUS", "LOGISTICS", "PRODUCT_INFO", "INVENTORY", "REFUND_RETURN",
            "MODIFY_ADDRESS", "COMPLAINT", "URGENT", "HUMAN");
    public static final Set<String> TICKET_STATUSES = Set.of(
            "OPEN", "PROCESSING", "WAITING_USER", "MANUAL", "RESOLVED", "CLOSED");
    public static final Set<String> PRIORITIES = Set.of("P1", "P2", "P3");
    public static final Set<String> NOTIFICATION_STATUSES = Set.of(
            "CREATED", "SENT", "READ", "FAILED");
    public static final List<String> STAFF_ROLES = List.of("STORE_ADMIN", "OPS", "CS");
}
