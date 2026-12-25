package com.shopops.logistics.service;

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
 * T09/T10 boundary anomaly writer for LOGISTICS_STALLED: upserts anomaly_tickets + audit only;
 * no anomaly.detected Outbox and no auto-close (T14 owns full anomaly workflow).
 */
@Service
public class LogisticsAnomalyService {
    private static final String ANOMALY_TYPE = "LOGISTICS_STALLED";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SecurityAuditService securityAuditService;

    public LogisticsAnomalyService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                   SecurityAuditService securityAuditService) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.securityAuditService = securityAuditService;
    }

    public void recordStalled(String storeId, String orderId, Map<String, Object> evidence,
                              String riskLevel, String priority, String source, LocalDateTime now) {
        String evidenceJson;
        try {
            evidenceJson = objectMapper.writeValueAsString(evidence);
        } catch (JsonProcessingException ex) {
            evidenceJson = "{\"reason\":\"STALLED\"}";
        }
        String activeKey = "LOGISTICS_STALLED:ORDER:" + orderId;
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO anomaly_tickets (id, store_id, anomaly_type, scope_type, scope_id, "
                        + "order_id, risk_level, priority, status, active_key, evidence_json, plan_json, "
                        + "first_detected_at, last_detected_at, version, created_at, updated_at) "
                        + "VALUES (?, ?, 'LOGISTICS_STALLED', 'ORDER', ?, ?, ?, ?, 'OPEN', ?, ?, NULL, "
                        + "?, ?, 0, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE evidence_json = VALUES(evidence_json), "
                        + "risk_level = VALUES(risk_level), priority = VALUES(priority), "
                        + "last_detected_at = VALUES(last_detected_at), updated_at = VALUES(updated_at), "
                        + "version = version + 1",
                UuidV7.nextString(), storeId, orderId, orderId, riskLevel, priority, activeKey,
                evidenceJson, ts, ts, ts, ts);

        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("anomaly_type", ANOMALY_TYPE);
        auditAfter.put("order_id", orderId);
        auditAfter.put("logistics_id", evidence.get("logistics_id"));
        auditAfter.put("tracking_no", evidence.get("tracking_no"));
        auditAfter.put("status", evidence.get("status"));
        auditAfter.put("risk_level", riskLevel);
        auditAfter.put("priority", priority);
        auditAfter.put("reason", "STALLED");
        securityAuditService.recordStore(storeId, "SYSTEM", null, source, "ORDER", orderId,
                "LOGISTICS_STALLED", null, auditAfter);
    }
}
