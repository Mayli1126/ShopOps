package com.shopops.promotion.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.promotion.service.PromotionRiskService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/ops/promotion")
public class OpsPromotionRiskController {
    private final PromotionRiskService riskService;

    public OpsPromotionRiskController(PromotionRiskService riskService) {
        this.riskService = riskService;
    }

    @GetMapping("/risk")
    public ApiResponse<Map<String, Object>> risk(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "activity_id", required = false) String activityId,
            @RequestParam(value = "coupon_id", required = false) String couponId,
            @RequestParam(value = "sku_id", required = false) String skuId) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return ApiResponse.ok(riskService.risk(principal.userId(), storeId, activityId, couponId,
                skuId));
    }
}
