package com.shopops.approval.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Loads the bundled Action Registry snapshot (contract/action-registry.json) and validates it at
 * startup: mode/roles/biz_type, required metadata, and supported params_schema keywords.
 */
@Component
public class ActionRegistry {
    private static final String RESOURCE = "contract/action-registry.json";
    private static final Set<String> MODES = Set.of("APPROVAL", "CONFIRMATION");
    private static final Set<String> ROLES = Set.of("STORE_ADMIN", "OPS", "CS", "APPROVER");
    private static final Set<String> BIZ_TYPES = Set.of(
            "ad_campaign", "ad_import_batch", "coupon", "flash_sale_activity", "inventory",
            "order", "product", "sku", "support_ticket");

    private final String version;
    private final List<ActionDef> actions;
    private final Map<String, ActionDef> actionsByType;
    private final List<DirectActionDef> directActions;

    public ActionRegistry(ObjectMapper objectMapper, ActionParamsSchemaValidator schemaValidator) {
        try (InputStream input = new ClassPathResource(RESOURCE).getInputStream()) {
            JsonNode root = objectMapper.readTree(input);
            if (root == null || !root.isObject()) {
                throw new IllegalStateException("Action registry root must be an object");
            }
            this.version = root.path("version").asText("");
            if (version.isBlank()) {
                throw new IllegalStateException("Action registry missing version");
            }
            this.actions = loadActions(root.path("actions"), schemaValidator);
            Map<String, ActionDef> byType = new LinkedHashMap<>();
            Set<String> actionKeys = new HashSet<>();
            for (ActionDef action : actions) {
                if (!actionKeys.add(action.actionType())) {
                    throw new IllegalStateException("Duplicate action_type: " + action.actionType());
                }
                byType.put(action.actionType(), action);
            }
            this.actionsByType = Collections.unmodifiableMap(byType);
            this.directActions = loadDirectActions(root.path("direct_actions"));
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load " + RESOURCE, ex);
        }
    }

    public String version() {
        return version;
    }

    public List<ActionDef> actions() {
        return actions;
    }

    public List<DirectActionDef> directActions() {
        return directActions;
    }

    public Optional<ActionDef> find(String actionType) {
        return Optional.ofNullable(actionType == null ? null : actionsByType.get(actionType));
    }

    public ActionDef require(String actionType) {
        return find(actionType).orElseThrow(() -> new IllegalArgumentException(
                "Unknown action_type: " + actionType));
    }

    public static String riskLevel(String mode) {
        return "APPROVAL".equals(mode) ? "HIGH" : "MEDIUM";
    }

    private static List<ActionDef> loadActions(JsonNode nodes, ActionParamsSchemaValidator validator) {
        if (nodes == null || !nodes.isArray() || nodes.isEmpty()) {
            throw new IllegalStateException("Action registry has no actions");
        }
        List<ActionDef> result = new ArrayList<>();
        for (JsonNode node : nodes) {
            if (!node.isObject()) {
                throw new IllegalStateException("Action entry must be an object");
            }
            String actionType = requiredText(node, "action_type");
            String mode = requiredText(node, "mode");
            if (!MODES.contains(mode)) {
                throw new IllegalStateException("Invalid mode for " + actionType + ": " + mode);
            }
            List<String> roles = textList(node.get("required_roles"), "required_roles", actionType);
            if (roles.isEmpty()) {
                throw new IllegalStateException("required_roles must not be empty for " + actionType);
            }
            for (String role : roles) {
                if (!ROLES.contains(role)) {
                    throw new IllegalStateException("Invalid role for " + actionType + ": " + role);
                }
            }
            String bizType = requiredText(node, "biz_type");
            if (!BIZ_TYPES.contains(bizType)) {
                throw new IllegalStateException("Invalid biz_type for " + actionType + ": " + bizType);
            }
            boolean humanDirectAllowed = node.path("human_direct_allowed").asBoolean(false);
            JsonNode paramsSchema = node.get("params_schema");
            if (paramsSchema == null || !paramsSchema.isObject()) {
                throw new IllegalStateException("Missing params_schema for " + actionType);
            }
            validator.validateSchema(paramsSchema, actionType + ".params_schema");
            List<String> bindings = textList(node.get("bindings"), "bindings", actionType);
            List<String> injected = textList(node.get("prehook_injected_fields"),
                    "prehook_injected_fields", actionType);
            JsonNode decisionHook = node.get("decision_hook");
            JsonNode executor = node.get("executor");
            if (executor == null || !executor.isObject()) {
                throw new IllegalStateException("Missing executor for " + actionType);
            }
            List<String> failureTypes = textList(node.get("failure_types"), "failure_types", actionType);
            String idempotencyBasis = node.path("idempotency_basis").asText(null);
            String expiryConfigKey = node.path("expiry_config_key").asText(null);
            JsonNode pendingState = node.get("pending_object_state");
            if (pendingState == null || !pendingState.isObject()) {
                throw new IllegalStateException("Missing pending_object_state for " + actionType);
            }
            result.add(new ActionDef(actionType, mode, List.copyOf(roles), bizType,
                    humanDirectAllowed, paramsSchema, List.copyOf(bindings), List.copyOf(injected),
                    decisionHook, executor, List.copyOf(failureTypes), idempotencyBasis,
                    expiryConfigKey, pendingState));
        }
        return List.copyOf(result);
    }

    private static List<DirectActionDef> loadDirectActions(JsonNode nodes) {
        if (nodes == null || !nodes.isArray()) {
            throw new IllegalStateException("Action registry missing direct_actions array");
        }
        List<DirectActionDef> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonNode node : nodes) {
            String id = requiredText(node, "id");
            if (!ids.add(id)) {
                throw new IllegalStateException("Duplicate direct action id: " + id);
            }
            String kind = requiredText(node, "kind");
            String description = requiredText(node, "description");
            List<String> roles = textList(node.get("required_roles"), "required_roles", id);
            for (String role : roles) {
                if (!ROLES.contains(role)) {
                    throw new IllegalStateException("Invalid direct action role: " + role);
                }
            }
            String sourceClause = node.path("source_clause").asText(null);
            result.add(new DirectActionDef(id, kind, description, List.copyOf(roles), sourceClause));
        }
        return List.copyOf(result);
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalStateException("Missing required field '" + field + "' in action registry");
        }
        return value.asText();
    }

    private static List<String> textList(JsonNode node, String field, String owner) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalStateException(field + " must be an array for " + owner);
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isTextual()) {
                throw new IllegalStateException(field + " items must be strings for " + owner);
            }
            result.add(item.asText());
        }
        return result;
    }

    public record ActionDef(
            String actionType,
            String mode,
            List<String> requiredRoles,
            String bizType,
            boolean humanDirectAllowed,
            JsonNode paramsSchema,
            List<String> bindings,
            List<String> prehookInjectedFields,
            JsonNode decisionHook,
            JsonNode executor,
            List<String> failureTypes,
            String idempotencyBasis,
            String expiryConfigKey,
            JsonNode pendingObjectState) {
    }

    public record DirectActionDef(
            String id,
            String kind,
            String description,
            List<String> requiredRoles,
            String sourceClause) {
    }
}
