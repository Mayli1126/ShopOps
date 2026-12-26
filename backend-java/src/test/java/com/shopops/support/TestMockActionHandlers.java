package com.shopops.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionFailedContext;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Test-only mock ActionHandler beans for PUBLISH_PRODUCT (APPROVAL) and MARK_ORDER_RISK
 * (CONFIRMATION). They reuse existing anomaly_tickets (status stored in evidence_json.state) and
 * anomaly_actions tables so the 53-table Flyway schema invariant is untouched; they never exist in
 * production resources.
 */
@Configuration
@Profile("test")
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "true", matchIfMissing = true)
public class TestMockActionHandlers {
    private static final List<String> PUBLISH_ALLOWED_PROPOSE_STATES = List.of(
            "DRAFT", "PENDING_REVIEW", "REJECTED", "PUBLISH_FAILED");
    private static final List<String> RISK_ALLOWED_PROPOSE_STATES = List.of("OPEN", "RISK_MARKED");

    @Bean
    public ActionHandler testPublishProductHandler(JdbcTemplate jdbcTemplate,
                                                   ObjectMapper objectMapper,
                                                   MockActionTestControl control) {
        return new PublishProductHandler(jdbcTemplate, objectMapper, control);
    }

    @Bean
    public ActionHandler testMarkOrderRiskHandler(JdbcTemplate jdbcTemplate,
                                                  ObjectMapper objectMapper,
                                                  MockActionTestControl control) {
        return new MarkOrderRiskHandler(jdbcTemplate, objectMapper, control);
    }

    private static PendingRow lockPending(JdbcTemplate jdbc, String objectId, String storeId) {
        return jdbc.query("SELECT id, store_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(evidence_json, '$.state')) AS state, version "
                        + "FROM anomaly_tickets WHERE id = ? AND store_id = ? "
                        + "AND anomaly_type = 'T11_MOCK' FOR UPDATE",
                rs -> rs.next() ? new PendingRow(rs.getString("id"), rs.getString("store_id"),
                        rs.getString("state"), rs.getLong("version")) : null,
                objectId, storeId);
    }

    private static PendingRow readPending(JdbcTemplate jdbc, String objectId, String storeId) {
        return jdbc.query("SELECT id, store_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(evidence_json, '$.state')) AS state, version "
                        + "FROM anomaly_tickets WHERE id = ? AND store_id = ? "
                        + "AND anomaly_type = 'T11_MOCK'",
                rs -> rs.next() ? new PendingRow(rs.getString("id"), rs.getString("store_id"),
                        rs.getString("state"), rs.getLong("version")) : null,
                objectId, storeId);
    }

    private static void createPending(JdbcTemplate jdbc, String objectId, String storeId,
                                      String bizType, String state, long version, String payload,
                                      LocalDateTime now) {
        String evidence = "{\"state\":\"" + state + "\",\"biz_type\":\"" + bizType + "\"}";
        jdbc.update("INSERT INTO anomaly_tickets (id, store_id, anomaly_type, scope_type, scope_id, "
                        + "order_id, risk_level, priority, status, active_key, evidence_json, plan_json, "
                        + "first_detected_at, last_detected_at, version, created_at, updated_at) "
                        + "VALUES (?, ?, 'T11_MOCK', 'STORE', ?, NULL, 'LOW', 'P3', 'OPEN', NULL, ?, ?, ?, ?, ?, ?, ?)",
                objectId, storeId, storeId, evidence, payload,
                Timestamp.valueOf(now), Timestamp.valueOf(now), version,
                Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    private static void updateState(JdbcTemplate jdbc, String objectId, String storeId,
                                    String state, LocalDateTime now) {
        jdbc.update("UPDATE anomaly_tickets SET evidence_json = JSON_SET(evidence_json, '$.state', ?), "
                        + "updated_at = ? WHERE id = ? AND store_id = ? AND anomaly_type = 'T11_MOCK'",
                state, Timestamp.valueOf(now), objectId, storeId);
    }

    private static void updateStateAndVersion(JdbcTemplate jdbc, String objectId, String storeId,
                                              String state, long version, LocalDateTime now) {
        jdbc.update("UPDATE anomaly_tickets SET evidence_json = JSON_SET(evidence_json, '$.state', ?), "
                        + "version = ?, updated_at = ? WHERE id = ? AND store_id = ? "
                        + "AND anomaly_type = 'T11_MOCK'",
                state, version, Timestamp.valueOf(now), objectId, storeId);
    }

    private static void insertEffect(JdbcTemplate jdbc, String approvalId, String storeId,
                                     String objectId, String actionType, String resultJson,
                                     LocalDateTime now) {
        jdbc.update("INSERT INTO anomaly_actions (id, ticket_id, store_id, action_type, params_json, "
                        + "status, approval_id, result_json, created_by, executed_at, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, '{}', 'EXECUTED', ?, ?, NULL, ?, 0, ?, ?)",
                approvalId, objectId, storeId, actionType, approvalId, resultJson,
                Timestamp.valueOf(now), Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    private static String requireUuidText(JsonNode params, String field) {
        JsonNode node = params == null ? null : params.get(field);
        if (node == null || !node.isTextual()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "缺少 UUID 字段",
                    Map.of("field", "params." + field));
        }
        try {
            UUID.fromString(node.asText());
        } catch (IllegalArgumentException ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "字段必须为 UUID",
                    Map.of("field", "params." + field));
        }
        return node.asText();
    }

    private static class PublishProductHandler implements ActionHandler {
        private final JdbcTemplate jdbc;
        private final ObjectMapper objectMapper;
        private final MockActionTestControl control;

        PublishProductHandler(JdbcTemplate jdbc, ObjectMapper objectMapper,
                              MockActionTestControl control) {
            this.jdbc = jdbc;
            this.objectMapper = objectMapper;
            this.control = control;
        }

        @Override
        public String actionType() {
            return "PUBLISH_PRODUCT";
        }

        @Override
        public PreHookResult preHook(ActionPreHookContext ctx) {
            String productId = requireUuidText(ctx.rawParams(), "product_id");
            PendingRow row = lockPending(jdbc, productId, ctx.storeId());
            if (row == null) {
                String payload = ctx.rawParams() == null ? null : ctx.rawParams().toString();
                createPending(jdbc, productId, ctx.storeId(), "product", "PENDING_REVIEW", 0L,
                        payload, ctx.now());
                row = new PendingRow(productId, ctx.storeId(), "PENDING_REVIEW", 0L);
            } else {
                if (!PUBLISH_ALLOWED_PROPOSE_STATES.contains(row.state())) {
                    throw new ApiException(ErrorCode.STATE_CONFLICT, "商品当前状态不可发起发布",
                            Map.of("state", row.state()));
                }
                updateState(jdbc, productId, ctx.storeId(), "PENDING_REVIEW", ctx.now());
            }
            ObjectNode effective = ((ObjectNode) ctx.rawParams()).deepCopy();
            effective.put("version_no", row.version() + 1);
            effective.put("expected_version", row.version());
            String summary = ctx.summary() != null && !ctx.summary().isBlank()
                    ? ctx.summary() : "发布商品 " + productId;
            return new PreHookResult(effective, productId, row.version(), summary, ctx.evidence());
        }

        @Override
        public void validateDecision(ActionDecisionContext ctx) {
            PendingRow row = readPending(jdbc, ctx.bizId(), ctx.storeId());
            if (row == null) {
                return;
            }
            if (ctx.expectedBizVersion() != null && row.version() != ctx.expectedBizVersion()) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "商品版本已变化",
                        Map.of("expected_version", ctx.expectedBizVersion(),
                                "current_version", row.version()));
            }
            if (!"PENDING_REVIEW".equals(row.state())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "商品当前状态不可审批",
                        Map.of("state", row.state()));
            }
        }

        @Override
        public void onDecision(ActionDecisionContext ctx) {
            String target = switch (ctx.decisionStatus()) {
                case "APPROVED" -> "APPROVED";
                case "REJECTED" -> "REJECTED";
                case "REVISION_REQUESTED", "EXPIRED", "CANCELLED" -> "DRAFT";
                default -> null;
            };
            if (target == null) {
                return;
            }
            PendingRow row = readPending(jdbc, ctx.bizId(), ctx.storeId());
            if (row == null) {
                createPending(jdbc, ctx.bizId(), ctx.storeId(), "product", target,
                        ctx.expectedBizVersion() == null ? 0L : ctx.expectedBizVersion(), null, ctx.now());
            } else {
                updateState(jdbc, ctx.bizId(), ctx.storeId(), target, ctx.now());
            }
        }

        @Override
        public ActionExecutionResult execute(ActionExecutionContext ctx) {
            PendingRow row = lockPending(jdbc, ctx.bizId(), ctx.storeId());
            if (row == null) {
                createPending(jdbc, ctx.bizId(), ctx.storeId(), "product", "APPROVED",
                        ctx.expectedBizVersion() == null ? 0L : ctx.expectedBizVersion(), null, ctx.now());
                row = lockPending(jdbc, ctx.bizId(), ctx.storeId());
            }
            if (ctx.expectedBizVersion() != null && row.version() != ctx.expectedBizVersion()) {
                throw new ActionExecutionException("VERSION_CONFLICT", false, "商品版本已变化");
            }
            if (!"APPROVED".equals(row.state())) {
                throw new ActionExecutionException("STATE_CONFLICT", false, "商品当前状态不可发布");
            }
            long newVersion = row.version() + 1;
            ObjectNode result = objectMapper.createObjectNode();
            result.put("object_id", row.objectId());
            result.put("state", "ONLINE");
            result.put("version", newVersion);
            insertEffect(jdbc, ctx.approvalId(), ctx.storeId(), row.objectId(), actionType(),
                    result.toString(), ctx.now());
            checkInjectedFailure(row.objectId());
            updateStateAndVersion(jdbc, row.objectId(), ctx.storeId(), "ONLINE", newVersion, ctx.now());
            return new ActionExecutionResult(result);
        }

        private void checkInjectedFailure(String objectId) {
            String terminal = control.terminalFailure(objectId);
            if (terminal != null) {
                throw new ActionExecutionException(terminal, false,
                        "mock terminal failure for 13800138000");
            }
            if (control.consumeRetryableFailure(objectId)) {
                throw new ActionExecutionException("TOOL_TIMEOUT", true,
                        "mock retryable timeout 13800138000");
            }
        }

        @Override
        public void onExecutionFailed(ActionExecutionFailedContext ctx) {
            PendingRow row = readPending(jdbc, ctx.bizId(), ctx.storeId());
            if (row == null) {
                createPending(jdbc, ctx.bizId(), ctx.storeId(), "product", "PUBLISH_FAILED",
                        ctx.expectedBizVersion() == null ? 0L : ctx.expectedBizVersion(), null, ctx.now());
            } else {
                updateState(jdbc, ctx.bizId(), ctx.storeId(), "PUBLISH_FAILED", ctx.now());
            }
        }
    }

    private static class MarkOrderRiskHandler implements ActionHandler {
        private final JdbcTemplate jdbc;
        private final ObjectMapper objectMapper;
        private final MockActionTestControl control;

        MarkOrderRiskHandler(JdbcTemplate jdbc, ObjectMapper objectMapper,
                             MockActionTestControl control) {
            this.jdbc = jdbc;
            this.objectMapper = objectMapper;
            this.control = control;
        }

        @Override
        public String actionType() {
            return "MARK_ORDER_RISK";
        }

        @Override
        public PreHookResult preHook(ActionPreHookContext ctx) {
            String orderId = requireUuidText(ctx.rawParams(), "order_id");
            PendingRow row = lockPending(jdbc, orderId, ctx.storeId());
            if (row == null) {
                String payload = ctx.rawParams() == null ? null : ctx.rawParams().toString();
                createPending(jdbc, orderId, ctx.storeId(), "order", "OPEN", 0L, payload, ctx.now());
                row = new PendingRow(orderId, ctx.storeId(), "OPEN", 0L);
            } else if (!RISK_ALLOWED_PROPOSE_STATES.contains(row.state())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "订单当前状态不可标记风险",
                        Map.of("state", row.state()));
            }
            ObjectNode effective = ((ObjectNode) ctx.rawParams()).deepCopy();
            effective.put("expected_version", row.version());
            String summary = ctx.summary() != null && !ctx.summary().isBlank()
                    ? ctx.summary() : "标记订单风险 " + orderId;
            return new PreHookResult(effective, orderId, row.version(), summary, ctx.evidence());
        }

        @Override
        public void validateDecision(ActionDecisionContext ctx) {
            PendingRow row = readPending(jdbc, ctx.bizId(), ctx.storeId());
            if (row == null) {
                return;
            }
            if (ctx.expectedBizVersion() != null && row.version() != ctx.expectedBizVersion()) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "订单版本已变化",
                        Map.of("expected_version", ctx.expectedBizVersion(),
                                "current_version", row.version()));
            }
            if ("CANCELLED".equals(row.state())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "订单当前状态不可标记风险");
            }
        }

        @Override
        public ActionExecutionResult execute(ActionExecutionContext ctx) {
            PendingRow row = lockPending(jdbc, ctx.bizId(), ctx.storeId());
            if (row == null) {
                createPending(jdbc, ctx.bizId(), ctx.storeId(), "order", "OPEN",
                        ctx.expectedBizVersion() == null ? 0L : ctx.expectedBizVersion(), null, ctx.now());
                row = lockPending(jdbc, ctx.bizId(), ctx.storeId());
            }
            if (ctx.expectedBizVersion() != null && row.version() != ctx.expectedBizVersion()) {
                throw new ActionExecutionException("VERSION_CONFLICT", false, "订单版本已变化");
            }
            if (!"OPEN".equals(row.state())) {
                throw new ActionExecutionException("STATE_CONFLICT", false, "订单当前状态不可标记风险");
            }
            long newVersion = row.version() + 1;
            ObjectNode result = objectMapper.createObjectNode();
            result.put("order_id", row.objectId());
            result.put("risk_level", ctx.params().path("risk_level").asText());
            result.put("state", "RISK_MARKED");
            result.put("version", newVersion);
            insertEffect(jdbc, ctx.approvalId(), ctx.storeId(), row.objectId(), actionType(),
                    result.toString(), ctx.now());
            String terminal = control.terminalFailure(row.objectId());
            if (terminal != null) {
                throw new ActionExecutionException(terminal, false,
                        "mock terminal failure for 13800138000");
            }
            if (control.consumeRetryableFailure(row.objectId())) {
                throw new ActionExecutionException("TOOL_TIMEOUT", true,
                        "mock retryable timeout 13800138000");
            }
            updateStateAndVersion(jdbc, row.objectId(), ctx.storeId(), "RISK_MARKED", newVersion, ctx.now());
            return new ActionExecutionResult(result);
        }
    }

    private record PendingRow(String objectId, String storeId, String state, long version) {
    }
}
