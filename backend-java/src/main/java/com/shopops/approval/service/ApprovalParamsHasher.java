package com.shopops.approval.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.json.JsonCanonicalizer;
import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Approval params boundary rules: recursive system-field rejection, JCS canonicalization and
 * SHA-256 params hash, plus deterministic request_key derivation (D21 Q9).
 */
@Component
public class ApprovalParamsHasher {
    private static final Set<String> SYSTEM_FIELDS = Set.of(
            "user_id", "userid", "store_id", "storeid", "approval_id", "approvalid",
            "idempotency_key", "idempotencykey", "run_id", "runid", "agent_run_id", "agentrunid",
            "checkpoint_id", "checkpointid", "trace_id", "traceid", "requester_user_id",
            "requesteruserid", "store_role", "storerole", "platform_role", "platformrole");

    public void requireObject(JsonNode params, String field) {
        if (params == null || !params.isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "params 必须为 JSON 对象",
                    Map.of("field", field));
        }
    }

    public void assertNoSystemFields(JsonNode node, String baseField) {
        assertNoSystemFields(node, baseField, baseField);
    }

    private void assertNoSystemFields(JsonNode node, String path, String baseField) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = entry.getKey();
                String normalized = key.toLowerCase(Locale.ROOT);
                if (SYSTEM_FIELDS.contains(normalized)) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "参数不允许包含系统字段",
                            Map.of("field", path.isEmpty() ? key : path + "." + key));
                }
                assertNoSystemFields(entry.getValue(), path.isEmpty() ? key : path + "." + key,
                        baseField);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                assertNoSystemFields(node.get(i), path + "[" + i + "]", baseField);
            }
        }
    }

    public String canonicalize(JsonNode node, String field) {
        try {
            return JsonCanonicalizer.canonicalize(node);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "参数不符合规范 JSON 类型",
                    Map.of("field", field, "reason", ex.getMessage()));
        }
    }

    public String hash(JsonNode params) {
        return JsonCanonicalizer.sha256Hex(canonicalize(params, "params"));
    }

    public String hashCanonical(String canonical) {
        return JsonCanonicalizer.sha256Hex(canonical);
    }

    public String requestKey(String actionType, String storeId, String requesterUserId,
                             String idempotencyKey) {
        return "approval:" + JsonCanonicalizer.sha256Hex(
                actionType + "|" + storeId + "|" + requesterUserId + "|" + idempotencyKey);
    }
}
