package com.shopops.audit.controller;

import com.shopops.audit.dto.AuditLogResponse;
import com.shopops.audit.service.AuditQueryService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops/audit-logs")
public class OpsAuditLogController {
    private final AuditQueryService queryService;

    public OpsAuditLogController(AuditQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping
    public ApiResponse<PageResult<AuditLogResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "biz_type", required = false) String bizType,
            @RequestParam(value = "biz_id", required = false) String bizId,
            @RequestParam(value = "action", required = false) String action,
            @RequestParam(value = "actor_type", required = false) String actorType,
            @RequestParam(value = "actor_id", required = false) String actorId,
            @RequestParam(value = "trace_id", required = false) String traceId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return ApiResponse.ok(queryService.list(principal.userId(), storeId, bizType, bizId,
                action, actorType, actorId, traceId, from, to, page, pageSize, sort));
    }
}
