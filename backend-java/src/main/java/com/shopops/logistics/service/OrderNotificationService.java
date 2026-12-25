package com.shopops.logistics.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.id.UuidV7;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.logistics.repository.LogisticsRows.LogisticsRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * T10 ship notification only (D23 Q5): notifications(USER, ORDER_SHIPPED, CREATED). No PII/address
 * is written; delivered/completed notifications remain for later/T16.
 */
@Service
public class OrderNotificationService {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public OrderNotificationService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void writeOrderShipped(OrderRow order, LogisticsRow logistics, LocalDateTime now) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("order_id", order.id());
        payload.put("logistics_id", logistics.id());
        payload.put("tracking_no", logistics.trackingNo());
        payload.put("carrier", logistics.carrier());
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize ORDER_SHIPPED notification payload");
        }
        String title = "订单已发货";
        String content = "订单 " + order.id() + " 已发货，物流单号 " + logistics.trackingNo();
        jdbcTemplate.update(
                "INSERT INTO notifications (id, store_id, user_id, audience, notification_type, title, "
                        + "content, payload_json, status, read_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'USER', 'ORDER_SHIPPED', ?, ?, ?, 'CREATED', NULL, ?, ?)",
                UuidV7.nextString(), order.storeId(), order.userId(), title, content, payloadJson,
                Timestamp.valueOf(now), Timestamp.valueOf(now));
    }
}
