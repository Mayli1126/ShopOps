package com.shopops.logistics.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StoreRole;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.logistics.adapter.LogisticsAdapter;
import com.shopops.logistics.adapter.LogisticsAdapterRegistry;
import com.shopops.logistics.adapter.MockLogisticsAdapter;
import com.shopops.logistics.dto.LogisticsCallbackAck;
import com.shopops.logistics.dto.MockLogisticsEventRequest;
import com.shopops.logistics.dto.MockLogisticsEventResponse;
import com.shopops.logistics.repository.LogisticsRepository;
import com.shopops.logistics.repository.LogisticsRows.LogisticsRow;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Dev/test-only ops mock logistics event trigger (D23 Q3/Q14): gated by Mock adapter + explicit
 * property + env allowlist (otherwise 404), requires STORE_ADMIN/OPS, builds a real D5-signed
 * callback locally and dispatches it through the real LogisticsCallbackProcessor. Secret,
 * signature and raw body never leave this service.
 */
@Service
public class MockLogisticsEventService {
    private static final Logger log = LoggerFactory.getLogger(MockLogisticsEventService.class);
    private static final String SOURCE = "OPS_API";
    private static final Map<String, String> EVENT_TYPES = Map.of(
            "PICKED_UP", "logistics.picked_up",
            "IN_TRANSIT", "logistics.in_transit",
            "OUT_FOR_DELIVERY", "logistics.out_for_delivery",
            "DELIVERED", "logistics.delivered",
            "EXCEPTION", "logistics.exception");

    private final LogisticsFeatureGuard featureGuard;
    private final StoreAuthzService authzService;
    private final OrderRepository orderRepository;
    private final LogisticsRepository logisticsRepository;
    private final LogisticsAdapterRegistry adapterRegistry;
    private final LogisticsCallbackProcessor callbackProcessor;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;

    public MockLogisticsEventService(LogisticsFeatureGuard featureGuard,
                                     StoreAuthzService authzService,
                                     OrderRepository orderRepository,
                                     LogisticsRepository logisticsRepository,
                                     LogisticsAdapterRegistry adapterRegistry,
                                     LogisticsCallbackProcessor callbackProcessor,
                                     HttpIdempotencyCoordinator idempotencyCoordinator,
                                     SecurityAuditService securityAuditService,
                                     ObjectMapper objectMapper) {
        this.featureGuard = featureGuard;
        this.authzService = authzService;
        this.orderRepository = orderRepository;
        this.logisticsRepository = logisticsRepository;
        this.adapterRegistry = adapterRegistry;
        this.callbackProcessor = callbackProcessor;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
    }

    public MockLogisticsEventResponse trigger(String userId, String storeId, String orderId,
                                              String idempotencyKey,
                                              MockLogisticsEventRequest request) {
        if (!featureGuard.isMockTriggerEnabled()) {
            throw new ApiException(ErrorCode.NOT_FOUND, "资源不存在");
        }
        if (!authzService.hasAnyRole(userId, storeId, List.of(StoreRole.STORE_ADMIN, StoreRole.OPS))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "当前角色无权模拟物流事件");
        }
        if (!LogisticsSupport.isUuid(orderId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        validateIdempotencyKey(idempotencyKey);
        ValidatedEvent input = validateRequest(request);
        OrderRow order = orderRepository.findById(orderId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!storeId.equals(order.storeId())) {
            securityAuditService.recordAccessDenied(order.storeId(), userId,
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "order_belongs_to_other_store", null);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        LogisticsRow logistics = logisticsRepository.findOriginalByOrderId(orderId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "物流单不存在"));

        String scope = "POST:/api/ops/orders/" + orderId + "/logistics/mock-event:" + userId;
        String requestHash = requestHash(input);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, requestHash, "LOGISTICS");
        if (claim.replay()) {
            return parseStoredResponse(claim.responseBodyJson());
        }
        try {
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            LogisticsAdapter adapter = adapterRegistry.find("mock").orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "资源不存在"));
            if (!(adapter instanceof MockLogisticsAdapter mockAdapter)) {
                throw new ApiException(ErrorCode.NOT_FOUND, "资源不存在");
            }
            String callbackId = UuidV7.nextString();
            String timestamp = String.valueOf(now.toEpochSecond(ZoneOffset.UTC));
            byte[] rawBody = buildRawBody(callbackId, input, logistics, now);
            String signature = mockAdapter.signCallback(timestamp, callbackId, rawBody);
            LogisticsCallbackAck ack = callbackProcessor.handle("mock", callbackId, timestamp,
                    signature, rawBody, now);
            MockLogisticsEventResponse response = new MockLogisticsEventResponse(
                    callbackId,
                    ack.orderId() == null ? orderId : ack.orderId(),
                    ack.logisticsId() == null ? logistics.id() : ack.logisticsId(),
                    ack.trackingNo() == null ? logistics.trackingNo() : ack.trackingNo(),
                    input.eventCode(),
                    ack.eventTime() == null ? LogisticsSupport.isoInstant(now) : ack.eventTime(),
                    ack.logisticsStatus() == null ? logistics.status() : ack.logisticsStatus(),
                    ack.orderStatus() == null ? order.status() : ack.orderStatus(),
                    ack.outcome(),
                    ack.reason());
            try {
                idempotencyCoordinator.complete(scope, idempotencyKey, 200, response,
                        "LOGISTICS", logistics.id());
            } catch (RuntimeException ex) {
                log.warn("Failed to complete mock logistics idempotency record: {}",
                        ex.getClass().getSimpleName());
            }
            return response;
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private byte[] buildRawBody(String callbackId, ValidatedEvent input, LogisticsRow logistics,
                                LocalDateTime now) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("event_id", callbackId);
        root.put("event_type", EVENT_TYPES.get(input.eventCode()));
        root.put("occurred_at", LogisticsSupport.isoInstant(now));
        root.put("provider", "mock");
        ObjectNode payload = root.putObject("payload");
        payload.put("tracking_no", logistics.trackingNo());
        payload.put("event_time", LogisticsSupport.isoInstant(now));
        if (input.description() != null) {
            payload.put("description", input.description());
        }
        try {
            return objectMapper.writeValueAsBytes(root);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to build mock logistics callback body");
        }
    }

    private ValidatedEvent validateRequest(MockLogisticsEventRequest request) {
        if (request == null || request.eventCode() == null || request.eventCode().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "event_code 不能为空",
                    Map.of("field", "event_code"));
        }
        String eventCode = request.eventCode().trim();
        if (!LogisticsSupport.MOCK_EVENT_CODES.contains(eventCode)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "不支持的 event_code",
                    Map.of("field", "event_code", "allowed", "PICKED_UP,IN_TRANSIT,OUT_FOR_DELIVERY,DELIVERED,EXCEPTION"));
        }
        String description = null;
        if (request.description() != null) {
            if (request.description().length() > 512) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "description 长度不能超过 512",
                        Map.of("field", "description"));
            }
            description = LogisticsSupport.sanitizeDescription(request.description());
        }
        return new ValidatedEvent(eventCode, description);
    }

    private String requestHash(ValidatedEvent input) {
        Map<String, Object> canonical = new TreeMap<>();
        canonical.put("description", input.description());
        canonical.put("event_code", input.eventCode());
        try {
            return LogisticsSupport.sha256Hex(objectMapper.writeValueAsString(canonical));
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to hash mock logistics request");
        }
    }

    private MockLogisticsEventResponse parseStoredResponse(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, MockLogisticsEventResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored mock logistics response");
        }
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
        }
    }

    private record ValidatedEvent(String eventCode, String description) {
    }
}
