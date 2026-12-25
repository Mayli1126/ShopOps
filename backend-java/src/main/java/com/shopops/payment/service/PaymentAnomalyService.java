package com.shopops.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.id.UuidV7;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Minimal T09 PAYMENT_EXCEPTION anomaly writer: writes/updates anomaly_tickets (HIGH/P1, active
 * dedupe key) + audit, does not emit anomaly.detected Outbox (T14 owns full anomaly workflow).
 */
@Service
public class PaymentAnomalyService {
    private static final String ANOMALY_TYPE = "PAYMENT_EXCEPTION";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SecurityAuditService securityAuditService;

    public PaymentAnomalyService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                 SecurityAuditService securityAuditService) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.securityAuditService = securityAuditService;
    }

    public void recordPaymentException(String storeId, String orderId, String reason,
                                       Map<String, Object> extraEvidence, String source,
                                       LocalDateTime now) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("reason", reason);
        evidence.put("order_id", orderId);
        if (extraEvidence != null) {
            evidence.putAll(extraEvidence);
        }
        String evidenceJson = toJson(evidence);
        String activeKey = "PAYMENT_EXCEPTION:ORDER:" + orderId;
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO anomaly_tickets (id, store_id, anomaly_type, scope_type, scope_id, "
                        + "order_id, risk_level, priority, status, active_key, evidence_json, plan_json, "
                        + "first_detected_at, last_detected_at, version, created_at, updated_at) "
                        + "VALUES (?, ?, 'PAYMENT_EXCEPTION', 'ORDER', ?, ?, 'HIGH', 'P1', 'OPEN', ?, ?, "
                        + "NULL, ?, ?, 0, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE evidence_json = VALUES(evidence_json), "
                        + "last_detected_at = VALUES(last_detected_at), updated_at = VALUES(updated_at), "
                        + "version = version + 1",
                UuidV7.nextString(), storeId, orderId, orderId, activeKey, evidenceJson,
                ts, ts, ts, ts);

        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("anomaly_type", ANOMALY_TYPE);
        auditAfter.put("order_id", orderId);
        auditAfter.put("reason", reason);
        auditAfter.put("risk_level", "HIGH");
        auditAfter.put("priority", "P1");
        if (extraEvidence != null) {
            if (extraEvidence.get("payment_id") != null) {
                auditAfter.put("payment_id", extraEvidence.get("payment_id"));
            }
            if (extraEvidence.get("attempt_no") != null) {
                auditAfter.put("attempt_no", extraEvidence.get("attempt_no"));
            }
        }
        securityAuditService.recordStore(storeId, "SYSTEM", null, source, "ORDER", orderId,
                "PAYMENT_EXCEPTION_RECORDED", null, auditAfter);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{\"reason\":\"SERIALIZATION_FAILED\"}";
        }
    }
}
