package com.shopops.ad.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.ad.repository.AdImportRepository;
import com.shopops.ad.repository.AdRows.AdImportBatchRow;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionFailedContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.support.OpsSupport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/** T15 IMPORT_ADS_CSV (CONFIRMATION): READY batch -> CONFIRM_PENDING -> APPLIED only after confirm. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class ImportAdsCsvActionHandler implements ActionHandler {
    private static final Set<String> CANCEL_STATES = Set.of(
            "REJECTED", "REVISION_REQUESTED", "CANCELLED", "EXPIRED");

    private final AdImportService importService;
    private final AdImportRepository importRepository;
    private final AdActionSupport support;

    public ImportAdsCsvActionHandler(AdImportService importService,
                                     AdImportRepository importRepository,
                                     AdActionSupport support) {
        this.importService = importService;
        this.importRepository = importRepository;
        this.support = support;
    }

    @Override
    public String actionType() {
        return "IMPORT_ADS_CSV";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String batchId = parseBatchId(ctx.rawParams());
        String importMode = parseImportMode(ctx.rawParams());
        AdImportBatchRow batch = importService.markConfirmPending(ctx.storeId(),
                ctx.requesterUserId(), batchId, ctx.now());
        if (!importMode.equals(batch.importMode())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "import_mode 与批次不一致",
                    Map.of("field", "import_mode"));
        }
        ObjectNode effective = support.mapper().createObjectNode();
        effective.put("batch_id", batch.id());
        effective.put("import_mode", batch.importMode());
        effective.put("file_sha256", batch.fileSha256());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "导入广告数据 " + batch.fileName();
        return new PreHookResult(effective, batch.id(), null, summary, ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        EffectiveParams params = parseEffective(ctx.params());
        AdImportBatchRow batch = importRepository.findById(params.batchId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "导入批次不存在"));
        if (!ctx.storeId().equals(batch.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "导入批次不属于当前店铺");
        }
        if (!"CONFIRM_PENDING".equals(batch.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "导入批次状态不可确认");
        }
        if (!params.importMode().equals(batch.importMode())
                || !params.fileSha256().equals(batch.fileSha256())) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                    "导入批次参数与审批不一致");
        }
    }

    @Override
    public void onDecision(ActionDecisionContext ctx) {
        if (ctx.decisionStatus() != null && CANCEL_STATES.contains(ctx.decisionStatus())) {
            importService.restoreReady(ctx.storeId(), ctx.bizId(), ctx.now());
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        EffectiveParams params = parseEffective(ctx.params());
        AdImportBatchRow batch = importService.applyForAction(ctx.storeId(), params.batchId(),
                params.importMode(), params.fileSha256(), ctx.approvalId(), ctx.requesterUserId(),
                ctx.now());
        ObjectNode result = support.mapper().createObjectNode();
        result.put("batch_id", batch.id());
        result.put("status", batch.status());
        result.put("applied_rows", batch.appliedRows());
        result.put("skipped_rows", batch.skippedRows());
        result.put("error_rows", batch.errorRows());
        return new ActionExecutionResult(result);
    }

    @Override
    public void onExecutionFailed(ActionExecutionFailedContext ctx) {
        String batchId = text(ctx.params(), "batch_id");
        if (!OpsSupport.isUuid(batchId)) {
            return;
        }
        try {
            importService.markActionFailureRejected(ctx.storeId(), batchId, ctx.requesterUserId(),
                    ctx.errorType(), ctx.now());
        } catch (RuntimeException ignored) {
            // phase-2 failure writeback is best effort; approval failure remains persisted
        }
    }

    private static String parseBatchId(JsonNode params) {
        String batchId = text(params, "batch_id");
        if (batchId == null || !OpsSupport.isUuid(batchId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "batch_id 必须为 UUID",
                    Map.of("field", "batch_id"));
        }
        return batchId;
    }

    private static String parseImportMode(JsonNode params) {
        String mode = text(params, "import_mode");
        if (mode == null || !AdImportService.MODES.contains(mode)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "import_mode 不合法",
                    Map.of("field", "import_mode"));
        }
        return mode;
    }

    private static EffectiveParams parseEffective(JsonNode params) {
        String batchId = parseBatchId(params);
        String mode = parseImportMode(params);
        String sha = text(params, "file_sha256");
        if (sha == null || !sha.matches("^[a-f0-9]{64}$")) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                    "导入批次哈希参数非法");
        }
        return new EffectiveParams(batchId, mode, sha);
    }

    private static String text(JsonNode params, String field) {
        if (params == null || !params.has(field) || !params.get(field).isTextual()) {
            return null;
        }
        return params.get(field).asText();
    }

    private record EffectiveParams(String batchId, String importMode, String fileSha256) {
    }
}
