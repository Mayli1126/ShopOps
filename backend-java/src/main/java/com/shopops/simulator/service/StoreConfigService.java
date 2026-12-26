package com.shopops.simulator.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.authz.StoreRole;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.simulator.dto.StoreConfigResponse;
import com.shopops.simulator.dto.StoreConfigUpdateRequest;
import com.shopops.simulator.repository.StoreConfigRepository;
import com.shopops.simulator.repository.StoreConfigRepository.StoreConfigRow;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** T19 store threshold config read/update with bundled config-defaults validation, merge, audit. */
@Service
public class StoreConfigService {
    public static final List<String> CONFIG_TYPES = List.of("INVENTORY", "AD", "DISPLAY", "ORDER",
            "REFUND", "ANOMALY", "APPROVAL", "AGENT", "IMPORT", "RAG", "EVAL", "OBSERVABILITY");
    private static final String SOURCE = OpsSupport.SOURCE_OPS_API;

    private final StoreConfigRepository repository;
    private final OpsSupport opsSupport;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final Map<String, KeyMeta> metaByKey = new LinkedHashMap<>();
    private final Map<String, ObjectNodeDefaults> defaultsByType = new LinkedHashMap<>();

    public StoreConfigService(StoreConfigRepository repository, OpsSupport opsSupport,
                              SecurityAuditService securityAuditService,
                              ObjectMapper objectMapper, JdbcTemplate jdbcTemplate,
                              PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.opsSupport = opsSupport;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        loadMetadata();
    }

    private void loadMetadata() {
        try (InputStream in = new ClassPathResource("seed/config-defaults.json").getInputStream()) {
            String raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            JsonNode root = objectMapper.readTree(raw);
            for (JsonNode item : root.path("keys")) {
                String key = item.path("key").asText();
                String configType = item.path("config_type").asText();
                String type = item.path("type").asText();
                JsonNode constraints = item.path("constraints");
                JsonNode defaultNode = item.path("default");
                metaByKey.put(key, new KeyMeta(key, configType, type, constraints));
                Map<String, Object> group = defaultsByType
                        .computeIfAbsent(configType, ignored -> new ObjectNodeDefaults())
                        .values;
                group.put(key, objectMapper.convertValue(defaultNode, Object.class));
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load bundled config defaults", ex);
        }
    }

    public StoreConfigResponse get(String userId, String storeId, String configType) {
        opsSupport.requireRead(userId, storeId);
        String type = validateConfigType(configType);
        StoreConfigRow row = repository.find(storeId, type).orElse(null);
        if (row == null) {
            return defaultResponse(storeId, type);
        }
        return toResponse(row);
    }

    public StoreConfigResponse update(String userId, String storeId, String configType,
                                      StoreConfigUpdateRequest request) {
        opsSupport.requireAnyRole(userId, storeId, List.of(StoreRole.STORE_ADMIN));
        String type = validateConfigType(configType);
        if (request == null || request.configJson() == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "config_json 不能为空",
                    Map.of("field", "config_json"));
        }
        Map<String, Object> provided = request.configJson();
        validateProvided(type, provided);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        return transactionTemplate.execute(tx -> {
            StoreConfigRow existing = repository.findForUpdate(storeId, type).orElse(null);
            Map<String, Object> base = existing == null
                    ? new LinkedHashMap<>(defaultsFor(type))
                    : parseConfigMap(existing.configJson());
            Map<String, Object> merged = new LinkedHashMap<>(base);
            merged.putAll(provided);
            String mergedJson = toJson(merged);
            StoreConfigRow saved;
            if (existing == null) {
                String id = UuidV7.nextString();
                saved = new StoreConfigRow(id, storeId, type, mergedJson, 1L, userId, now, now);
                try {
                    repository.insert(saved);
                } catch (org.springframework.dao.DataIntegrityViolationException ex) {
                    throw new ApiException(ErrorCode.STATE_CONFLICT, "配置并发创建冲突");
                }
                Map<String, Object> after = new LinkedHashMap<>();
                after.put("store_id", storeId);
                after.put("config_type", type);
                after.put("version", 1L);
                after.put("updated_by", userId);
                after.put("changed_keys", new ArrayList<>(provided.keySet()));
                securityAuditService.recordStore(storeId, "USER", userId, SOURCE,
                        "STORE_CONFIG", type, "STORE_CONFIG_UPDATED", null, after);
            } else {
                int updated = repository.update(existing.id(), existing.version(), mergedJson,
                        userId, now);
                if (updated != 1) {
                    throw new ApiException(ErrorCode.STATE_CONFLICT, "配置版本并发冲突");
                }
                saved = new StoreConfigRow(existing.id(), storeId, type, mergedJson,
                        existing.version() + 1, userId, existing.createdAt(), now);
                Map<String, Object> before = new LinkedHashMap<>();
                before.put("version", existing.version());
                before.put("changed_keys", new ArrayList<>(provided.keySet()));
                Map<String, Object> after = new LinkedHashMap<>();
                after.put("store_id", storeId);
                after.put("config_type", type);
                after.put("version", saved.version());
                after.put("updated_by", userId);
                after.put("changed_keys", new ArrayList<>(provided.keySet()));
                securityAuditService.recordStore(storeId, "USER", userId, SOURCE,
                        "STORE_CONFIG", type, "STORE_CONFIG_UPDATED", before, after);
            }
            return toResponse(saved);
        });
    }

    public PageResult<StoreConfigResponse> list(String userId, String storeId, Integer page,
                                                Integer pageSize, String sortRaw) {
        opsSupport.requireRead(userId, storeId);
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        OpsSupport.validateSort(sortRaw);
        Map<String, StoreConfigRow> rows = new LinkedHashMap<>();
        for (StoreConfigRow row : repository.list(storeId, "-created_at", 100, 0)) {
            rows.put(row.configType(), row);
        }
        List<StoreConfigResponse> all = new ArrayList<>();
        for (String type : CONFIG_TYPES) {
            StoreConfigRow row = rows.get(type);
            all.add(row == null ? defaultResponse(storeId, type) : toResponse(row));
            rows.remove(type);
        }
        int from = (int) Math.min(all.size(), query.offset());
        int to = (int) Math.min(all.size(), query.offset() + query.pageSize());
        return PageResult.of(new ArrayList<>(all.subList(from, to)), all.size(), query);
    }

    private String validateConfigType(String raw) {
        if (raw == null || !CONFIG_TYPES.contains(raw)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "configType 不合法",
                    Map.of("field", "configType", "allowed", String.join(",", CONFIG_TYPES)));
        }
        return raw;
    }

    private void validateProvided(String configType, Map<String, Object> provided) {
        if (provided.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "config_json 不能为空对象",
                    Map.of("field", "config_json"));
        }
        if ("DISPLAY".equals(configType) && defaultsFor(configType).isEmpty()) {
            for (Map.Entry<String, Object> entry : provided.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()
                        || entry.getKey().length() > 128) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "配置键不合法",
                            Map.of("field", "config_json." + entry.getKey()));
                }
                if (entry.getValue() == null) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "DISPLAY 配置值不能为 null",
                            Map.of("field", "config_json." + entry.getKey()));
                }
            }
            return;
        }
        for (Map.Entry<String, Object> entry : provided.entrySet()) {
            String key = entry.getKey();
            KeyMeta meta = metaByKey.get(key);
            if (meta == null || !configType.equals(meta.configType())) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR,
                        "配置键不属于该 config_type: " + configType,
                        Map.of("field", "config_json." + key));
            }
            Object value = entry.getValue();
            if (value == null) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "配置值不能为 null",
                        Map.of("field", "config_json." + key));
            }
            JsonNode node = objectMapper.valueToTree(value);
            switch (meta.type()) {
                case "integer" -> {
                    if (!node.isIntegralNumber()) {
                        throw invalid(key, "必须为整数");
                    }
                    long v = node.asLong();
                    checkRange(meta, key, v);
                }
                case "number" -> {
                    if (!node.isNumber()) {
                        throw invalid(key, "必须为数字");
                    }
                    double d = node.asDouble();
                    if (!Double.isFinite(d)) {
                        throw invalid(key, "必须为有限数字");
                    }
                    checkRange(meta, key, node.decimalValue());
                }
                case "boolean" -> {
                    if (!node.isBoolean()) {
                        throw invalid(key, "必须为布尔值");
                    }
                }
                case "string" -> {
                    if (!node.isTextual()) {
                        throw invalid(key, "必须为字符串");
                    }
                }
                case "integer_array" -> {
                    if (!node.isArray() || node.isEmpty()) {
                        throw invalid(key, "必须为非空整数数组");
                    }
                    long min = meta.constraints().has("items_minimum")
                            ? meta.constraints().get("items_minimum").asLong() : Long.MIN_VALUE;
                    for (JsonNode item : node) {
                        if (!item.isIntegralNumber() || item.asLong() < min
                                || item.asLong() > Integer.MAX_VALUE) {
                            throw invalid(key, "数组元素不合法");
                        }
                    }
                }
                default -> throw invalid(key, "不支持的配置类型");
            }
        }
    }

    private void checkRange(KeyMeta meta, String key, long value) {
        if (meta.constraints().has("minimum")
                && value < meta.constraints().get("minimum").asLong()) {
            throw invalid(key, "低于最小值 " + meta.constraints().get("minimum").asLong());
        }
        if (meta.constraints().has("maximum")
                && value > meta.constraints().get("maximum").asLong()) {
            throw invalid(key, "超过最大值 " + meta.constraints().get("maximum").asLong());
        }
    }

    private void checkRange(KeyMeta meta, String key, BigDecimal value) {
        if (meta.constraints().has("minimum")
                && value.compareTo(meta.constraints().get("minimum").decimalValue()) < 0) {
            throw invalid(key, "低于最小值");
        }
        if (meta.constraints().has("maximum")
                && value.compareTo(meta.constraints().get("maximum").decimalValue()) > 0) {
            throw invalid(key, "超过最大值");
        }
    }

    private static ApiException invalid(String key, String reason) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, "配置项 " + key + " " + reason,
                Map.of("field", "config_json." + key));
    }

    private Map<String, Object> defaultsFor(String configType) {
        ObjectNodeDefaults holder = defaultsByType.get(configType);
        return holder == null ? Map.of() : new LinkedHashMap<>(holder.values);
    }

    private StoreConfigResponse defaultResponse(String storeId, String configType) {
        String id = UUID.nameUUIDFromBytes(("store-config-default:" + storeId + ":" + configType)
                .getBytes(StandardCharsets.UTF_8)).toString();
        return new StoreConfigResponse(id, storeId, configType, defaultsFor(configType), 0L,
                null, null);
    }

    private StoreConfigResponse toResponse(StoreConfigRow row) {
        return new StoreConfigResponse(row.id(), row.storeId(), row.configType(),
                parseConfigMap(row.configJson()), row.version(), row.updatedBy(), row.updatedAt());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseConfigMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, LinkedHashMap.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "配置 JSON 读取失败");
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "配置 JSON 序列化失败");
        }
    }

    private record KeyMeta(String key, String configType, String type, JsonNode constraints) {
    }

    private static final class ObjectNodeDefaults {
        private final Map<String, Object> values = new LinkedHashMap<>();
    }
}
