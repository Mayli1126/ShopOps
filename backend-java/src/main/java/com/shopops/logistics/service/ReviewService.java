package com.shopops.logistics.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.logistics.dto.ReviewRequest;
import com.shopops.logistics.dto.ReviewResponse;
import com.shopops.logistics.repository.ReviewRepository;
import com.shopops.logistics.repository.ReviewRows.ReviewRow;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Product review creation (D23 Q7): owner only, COMPLETED orders only, one review per order item,
 * idempotent replay with the same Idempotency-Key; audit never includes full review content.
 */
@Service
public class ReviewService {
    private static final String SOURCE = "MALL_API";

    private final OrderRepository orderRepository;
    private final ReviewRepository reviewRepository;
    private final LogisticsViewMapper viewMapper;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public ReviewService(OrderRepository orderRepository,
                         ReviewRepository reviewRepository,
                         LogisticsViewMapper viewMapper,
                         HttpIdempotencyCoordinator idempotencyCoordinator,
                         SecurityAuditService securityAuditService,
                         ObjectMapper objectMapper,
                         PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.reviewRepository = reviewRepository;
        this.viewMapper = viewMapper;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public Result createReview(String userId, String orderId, String idempotencyKey,
                               ReviewRequest request) {
        if (!LogisticsSupport.isUuid(orderId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        validateIdempotencyKey(idempotencyKey);
        ValidatedReview input = validateRequest(request);
        String scope = "POST:/api/mall/orders/" + orderId + "/reviews:" + userId;
        String requestHash = requestHash(input);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                null, scope, idempotencyKey, requestHash, "REVIEW");
        if (claim.replay()) {
            ReviewResponse replay = parseStoredResponse(claim.responseBodyJson());
            return new Result(replay, claim.responseStatus() == null ? 201 : claim.responseStatus());
        }
        try {
            ReviewResponse response = transactionTemplate.execute(tx ->
                    createInTx(userId, orderId, input, scope, idempotencyKey));
            return new Result(response, 201);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private ReviewResponse createInTx(String userId, String orderId, ValidatedReview input,
                                      String scope, String idempotencyKey) {
        OrderRow order = orderRepository.findOwnedByIdForUpdate(orderId, userId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!"COMPLETED".equals(order.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "仅已完成订单可评价",
                    Map.of("status", order.status()));
        }
        OrderItemRow item = orderRepository.findOrderItem(orderId, input.orderItemId()).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单明细不存在"));
        if (reviewRepository.findByOrderItemId(input.orderItemId()).isPresent()) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "该订单明细已评价");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String reviewId = UuidV7.nextString();
        String imagesJson = serialiseImages(input.images());
        ReviewRow row = new ReviewRow(reviewId, order.storeId(), orderId, item.id(), item.productId(),
                item.skuId(), userId, input.rating(), input.content(), imagesJson, "PUBLISHED",
                now, now);
        try {
            reviewRepository.insert(row);
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "该订单明细已评价");
        }
        ReviewResponse response = viewMapper.toReviewResponse(row);

        Map<String, Object> after = new java.util.LinkedHashMap<>();
        after.put("review_id", reviewId);
        after.put("order_id", orderId);
        after.put("order_item_id", item.id());
        after.put("product_id", item.productId());
        after.put("sku_id", item.skuId());
        after.put("rating", input.rating());
        after.put("has_content", input.content() != null && !input.content().isBlank());
        after.put("content_length", input.content() == null ? 0 : input.content().length());
        after.put("image_count", input.images() == null ? 0 : input.images().size());
        after.put("status", "PUBLISHED");
        securityAuditService.recordStore(order.storeId(), "USER", userId, SOURCE, "REVIEW",
                reviewId, "REVIEW_CREATED", null, after);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 201, response,
                "REVIEW", reviewId);
        return response;
    }

    private ValidatedReview validateRequest(ReviewRequest request) {
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空",
                    Map.of("field", "body"));
        }
        if (request.orderItemId() == null || request.orderItemId().isBlank()
                || !LogisticsSupport.isUuid(request.orderItemId())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "order_item_id 必须为 UUID",
                    Map.of("field", "order_item_id"));
        }
        Integer rating = request.rating();
        if (rating == null || rating < 1 || rating > 5) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "rating 必须为 1-5 的整数",
                    Map.of("field", "rating"));
        }
        String content = request.content();
        if (content != null && content.length() > 2000) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "content 长度不能超过 2000",
                    Map.of("field", "content"));
        }
        List<String> images = request.images();
        if (images != null) {
            if (images.size() > 9) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "images 最多 9 个",
                        Map.of("field", "images"));
            }
            for (String image : images) {
                if (image == null || image.length() > 1024) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "images 元素长度不能超过 1024",
                            Map.of("field", "images"));
                }
            }
        }
        return new ValidatedReview(request.orderItemId(), rating, content, images);
    }

    private String requestHash(ValidatedReview input) {
        Map<String, Object> canonical = new TreeMap<>();
        canonical.put("content", input.content());
        canonical.put("images", input.images());
        canonical.put("order_item_id", input.orderItemId());
        canonical.put("rating", input.rating());
        try {
            return LogisticsSupport.sha256Hex(objectMapper.writeValueAsString(canonical));
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to hash review request");
        }
    }

    private String serialiseImages(List<String> images) {
        if (images == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(images);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize review images");
        }
    }

    private ReviewResponse parseStoredResponse(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, ReviewResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored review response");
        }
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
        }
    }

    private record ValidatedReview(String orderItemId, int rating, String content,
                                   List<String> images) {
    }

    public record Result(ReviewResponse review, int httpStatus) {
    }
}
