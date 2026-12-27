package com.shopops.internal.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Loads the frozen Tool Registry contracts bundled from specs/tools/*.json. */
@Component
public class ToolRegistry {
    private static final String PATTERN = "classpath*:contract/tools/*.json";

    private final Map<String, ToolDefinition> tools;

    public ToolRegistry(ObjectMapper objectMapper) {
        this.tools = Collections.unmodifiableMap(load(objectMapper));
        if (this.tools.size() != 62) {
            throw new IllegalStateException("Expected 62 tool contracts, loaded " + this.tools.size());
        }
        long javaCount = this.tools.values().stream().filter(ToolDefinition::javaHandler).count();
        if (javaCount != 59) {
            throw new IllegalStateException("Expected 59 JAVA tools, loaded " + javaCount);
        }
    }

    private Map<String, ToolDefinition> load(ObjectMapper objectMapper) {
        Map<String, ToolDefinition> result = new LinkedHashMap<>();
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources(PATTERN);
            for (Resource resource : resources) {
                try (InputStream in = resource.getInputStream()) {
                    JsonNode root = objectMapper.readTree(in);
                    String name = text(root, "name");
                    if (name == null || result.containsKey(name)) {
                        throw new IllegalStateException("Missing or duplicate tool name in "
                                + resource.getFilename());
                    }
                    List<String> roles = strings(root.path("required_roles"));
                    List<String> errors = strings(root.path("error_types"));
                    ToolDefinition def = new ToolDefinition(
                            name,
                            text(root, "version"),
                            text(root, "description"),
                            text(root, "handler"),
                            text(root, "access_type"),
                            text(root, "risk_level"),
                            roles,
                            text(root, "hitl_mode"),
                            text(root, "action_type"),
                            root.path("timeout_ms").asLong(5000L),
                            root.path("idempotency_required").asBoolean(false),
                            errors,
                            root.get("input_schema"),
                            root.get("output_schema"));
                    if (def.inputSchema() == null || def.outputSchema() == null) {
                        throw new IllegalStateException("Tool schema missing: " + name);
                    }
                    result.put(name, def);
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load tool contracts", ex);
        }
        return result;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        if (array != null && array.isArray()) {
            for (JsonNode item : array) {
                if (item.isTextual()) {
                    values.add(item.asText());
                }
            }
        }
        return List.copyOf(values);
    }

    public List<ToolDefinition> all() {
        return List.copyOf(tools.values());
    }

    public Optional<ToolDefinition> find(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    public Optional<ToolDefinition> findJava(String name) {
        return find(name).filter(ToolDefinition::javaHandler);
    }

    public int size() {
        return tools.size();
    }
}
