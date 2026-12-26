package com.shopops.ad.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.ad.dto.AdImportBatchResponse;
import com.shopops.ad.dto.AdImportErrorResponse;
import com.shopops.ad.dto.AdImportRejectRequest;
import com.shopops.ad.repository.AdCampaignRepository;
import com.shopops.ad.repository.AdImportRepository;
import com.shopops.ad.repository.AdMetricsRepository;
import com.shopops.ad.repository.AdRows.AdCampaignRow;
import com.shopops.ad.repository.AdRows.AdImportBatchRow;
import com.shopops.ad.repository.AdRows.AdMetricRow;
import com.shopops.ad.service.ImportConfigService.ImportConfig;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T15 ad CSV upload validation, batch query, idempotent manual/action apply and reject. */
@Service
public class AdImportService {
    public static final String MODE_REJECT_DUPLICATE = "REJECT_DUPLICATE";
    public static final String MODE_OVERWRITE = "OVERWRITE";
    public static final String MODE_APPEND_NEW_ONLY = "APPEND_NEW_ONLY";
    public static final Set<String> MODES = Set.of(
            MODE_REJECT_DUPLICATE, MODE_OVERWRITE, MODE_APPEND_NEW_ONLY);
    public static final Set<String> STATUSES = Set.of(
            "UPLOADED", "VALIDATING", "READY", "CONFIRM_PENDING", "APPLIED", "REJECTED", "FAILED");
    private static final List<String> EXPECTED_HEADER = List.of(
            "campaign_id", "stat_date", "impressions", "clicks", "spend_cents", "conversions",
            "revenue_cents");

    private final AdImportRepository importRepository;
    private final AdMetricsRepository metricsRepository;
    private final AdCampaignRepository campaignRepository;
    private final ImportConfigService importConfigService;
    private final OpsSupport support;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final String importDir;

    public AdImportService(AdImportRepository importRepository,
                           AdMetricsRepository metricsRepository,
                           AdCampaignRepository campaignRepository,
                           ImportConfigService importConfigService,
                           OpsSupport support,
                           HttpIdempotencyCoordinator idempotencyCoordinator,
                           SecurityAuditService securityAuditService,
                           OutboxEventService outboxEventService,
                           ObjectMapper objectMapper,
                           PlatformTransactionManager transactionManager,
                           @Value("${shopops.ads.import-dir:}") String importDir) {
        this.importRepository = importRepository;
        this.metricsRepository = metricsRepository;
        this.campaignRepository = campaignRepository;
        this.importConfigService = importConfigService;
        this.support = support;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.importDir = importDir == null || importDir.isBlank()
                ? Paths.get(System.getProperty("java.io.tmpdir"), "shopops-ad-imports").toString()
                : importDir;
    }

    public AdImportBatchResponse upload(String userId, String storeId, String idempotencyKey,
                                        MultipartFile file, String importModeRaw) {
        support.requireWriteRole(userId, storeId);
        String importMode = importModeRaw == null || importModeRaw.isBlank()
                ? MODE_REJECT_DUPLICATE
                : OpsSupport.validateEnum(importModeRaw, "import_mode", MODES, false);
        if (file == null) {
            throw new ApiException(ErrorCode.FILE_INVALID, "上传文件不能为空",
                    Map.of("field", "file"));
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new ApiException(ErrorCode.FILE_INVALID, "无法读取上传文件");
        }
        String sha = sha256Hex(bytes);
        String scope = "POST:/api/ops/ads/imports:" + userId;
        String hash = JsonCanonicalizer.sha256Hex(sha + "|" + importMode);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, hash, "AD_IMPORT_BATCH");
        if (claim.replay()) {
            return parseReplay(claim.responseBodyJson());
        }
        try {
            AdImportBatchResponse response = transactionTemplate.execute(tx ->
                    uploadInTx(userId, storeId, file.getOriginalFilename(), bytes, sha,
                            importMode, scope, idempotencyKey));
            if (response == null) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "导入批次创建失败");
            }
            return response;
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private AdImportBatchResponse uploadInTx(String userId, String storeId, String originalName,
                                             byte[] bytes, String sha, String importMode,
                                             String scope, String idempotencyKey) {
        AdImportBatchRow existing = importRepository.findByStoreShaMode(storeId, sha, importMode)
                .orElse(null);
        if (existing != null) {
            AdImportBatchResponse response = toResponse(existing, true);
            idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 201, response,
                    "AD_IMPORT_BATCH", existing.id());
            return response;
        }
        ImportConfig config = importConfigService.load(storeId);
        if (bytes.length == 0) {
            throw fileInvalid("文件内容不能为空");
        }
        if (bytes.length > config.maxBytes()) {
            throw fileInvalid("文件大小超过限制");
        }
        ParsedCsv parsed = parseCsv(storeId, bytes, config.maxRows());
        String fileName = originalName == null || originalName.isBlank()
                ? "upload.csv" : OpsSupport.truncate(originalName.trim(), 255);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String batchId = UuidV7.nextString();
        boolean rejected = !parsed.errors().isEmpty();
        String status = rejected ? "REJECTED" : "READY";
        int errorRows = parsed.errors().size();
        String storagePath = null;
        if (!rejected) {
            storagePath = writeFile(batchId, bytes);
        }
        importRepository.insertBatch(batchId, storeId, fileName, sha, importMode, status,
                parsed.rows().size() + errorRows, 0, 0, errorRows, storagePath, userId,
                rejected ? now : null, now);
        for (CsvError error : parsed.errors()) {
            importRepository.insertError(UuidV7.nextString(), storeId, batchId, error.rowNo(),
                    error.errorCode(), OpsSupport.truncate(error.message(), 512), null, now);
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("batch_id", batchId);
        after.put("file_name", fileName);
        after.put("file_sha256", sha);
        after.put("import_mode", importMode);
        after.put("status", status);
        after.put("total_rows", parsed.rows().size() + errorRows);
        after.put("error_rows", errorRows);
        securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                "AD_IMPORT_BATCH", batchId, rejected ? "AD_IMPORT_BATCH_REJECTED"
                        : "AD_IMPORT_BATCH_UPLOADED", null, after);
        if (rejected) {
            emitImportCompleted(storeId, batchId, importMode, "REJECTED", 0, errorRows);
        }
        AdImportBatchRow saved = importRepository.findById(batchId).orElseThrow(() ->
                new ApiException(ErrorCode.INTERNAL_ERROR, "导入批次不存在"));
        AdImportBatchResponse response = toResponse(saved, true);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 201, response,
                "AD_IMPORT_BATCH", batchId);
        return response;
    }

    public PageResult<AdImportBatchResponse> list(String userId, String storeId, String statusRaw,
                                                  Integer page, Integer pageSize, String sort) {
        support.requireRead(userId, storeId);
        String status = OpsSupport.validateEnum(statusRaw, "status", STATUSES, true);
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sortValue = OpsSupport.validateSort(sort);
        long total = importRepository.count(storeId, status);
        List<AdImportBatchResponse> items = importRepository
                .list(storeId, status, sortValue, query.pageSize(), query.offset()).stream()
                .map(row -> toResponse(row, true))
                .toList();
        return PageResult.of(items, total, query);
    }

    public AdImportBatchResponse get(String userId, String storeId, String batchId) {
        support.requireRead(userId, storeId);
        OpsSupport.requireUuidPath(batchId, "导入批次不存在");
        AdImportBatchRow batch = importRepository.findById(batchId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "导入批次不存在"));
        if (!storeId.equals(batch.storeId())) {
            support.crossStore(userId, batch.storeId(), "batch_belongs_to_other_store",
                    "/api/ops/ads/imports/" + batchId);
        }
        return toResponse(batch, true);
    }

    public AdImportBatchResponse applyManual(String userId, String storeId, String batchId,
                                             String idempotencyKey) {
        support.requireWriteRole(userId, storeId);
        OpsSupport.requireUuidPath(batchId, "导入批次不存在");
        String scope = "POST:/api/ops/ads/imports/" + batchId + "/apply:" + userId;
        String hash = JsonCanonicalizer.sha256Hex("{}");
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, hash, "AD_IMPORT_BATCH");
        if (claim.replay()) {
            return parseReplay(claim.responseBodyJson());
        }
        try {
            AdImportBatchResponse response = transactionTemplate.execute(tx -> {
                AdImportBatchRow batch = applyBatchInternal(storeId, batchId, userId,
                        OpsSupport.SOURCE_OPS_API, true, null,
                        LocalDateTime.now(ZoneOffset.UTC));
                AdImportBatchResponse mapped = toResponse(batch, true);
                idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, mapped,
                        "AD_IMPORT_BATCH", batchId);
                return mapped;
            });
            if (response == null) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "导入批次应用失败");
            }
            return response;
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    public AdImportBatchRow applyForAction(String storeId, String batchId, String importMode,
                                           String fileSha256, String approvalId, String actorId,
                                           LocalDateTime now) {
        AdImportBatchRow snapshot = importRepository.findById(batchId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "导入批次不存在"));
        if (!storeId.equals(snapshot.storeId())) {
            support.crossStore(actorId, snapshot.storeId(), "batch_belongs_to_other_store",
                    "/api/ops/actions");
        }
        if (!importMode.equals(snapshot.importMode()) || !fileSha256.equals(snapshot.fileSha256())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "导入批次参数与审批不一致");
        }
        return applyBatchInternal(storeId, batchId, actorId, OpsSupport.SOURCE_APPROVAL_WORKER,
                false, approvalId, now);
    }

    private AdImportBatchRow applyBatchInternal(String storeId, String batchId, String actorId,
                                                String source, boolean manual, String approvalId,
                                                LocalDateTime now) {
        AdImportBatchRow batch = importRepository.findByIdForUpdate(batchId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "导入批次不存在"));
        if (!storeId.equals(batch.storeId())) {
            support.crossStore(actorId, batch.storeId(), "batch_belongs_to_other_store",
                    "/api/ops/ads/imports/" + batchId + "/apply");
        }
        boolean statusAllowed = manual ? "READY".equals(batch.status())
                : ("READY".equals(batch.status()) || "CONFIRM_PENDING".equals(batch.status()));
        if (!statusAllowed) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "当前导入批次状态不可应用",
                    Map.of("status", batch.status()));
        }
        byte[] bytes = readFile(batch.storagePath());
        ParsedCsv parsed;
        try {
            parsed = parseCsv(storeId, bytes, importConfigService.load(storeId).maxRows());
        } catch (ApiException ex) {
            throw ex;
        }
        if (!parsed.errors().isEmpty()) {
            if (manual) {
                return rejectBatchInternal(batch, actorId, source, "FILE_INVALID",
                        parsed.errors(), now);
            }
            throw new ApiException(ErrorCode.FILE_INVALID, "导入文件校验失败");
        }
        List<ParsedRow> rows = new ArrayList<>(parsed.rows());
        rows.sort(Comparator.comparing(ParsedRow::campaignId).thenComparing(ParsedRow::statDate));
        Map<String, AdMetricRow> existing = new LinkedHashMap<>();
        for (ParsedRow row : rows) {
            AdMetricRow metric = metricsRepository
                    .findByCampaignAndDateForUpdate(row.campaignId(), row.statDate()).orElse(null);
            if (metric != null) {
                existing.put(row.campaignId() + "|" + row.statDate(), metric);
            }
        }
        if (MODE_REJECT_DUPLICATE.equals(batch.importMode()) && !existing.isEmpty()) {
            if (manual) {
                List<CsvError> errors = new ArrayList<>();
                for (ParsedRow row : rows) {
                    if (existing.containsKey(row.campaignId() + "|" + row.statDate())) {
                        errors.add(new CsvError(row.rowNo(), "DUPLICATE_ROW",
                                "目标活动与日期已存在指标记录"));
                    }
                }
                return rejectBatchInternal(batch, actorId, source, "DUPLICATE_ROW", errors, now);
            }
            throw new ApiException(ErrorCode.IMPORT_REJECTED, "导入批次存在重复数据",
                    Map.of("batch_id", batchId, "duplicate_rows", existing.size()));
        }
        int applied = 0;
        int skipped = 0;
        for (ParsedRow row : rows) {
            String key = row.campaignId() + "|" + row.statDate();
            AdMetricRow old = existing.get(key);
            if (old != null && MODE_APPEND_NEW_ONLY.equals(batch.importMode())) {
                skipped++;
                continue;
            }
            if (old != null && MODE_OVERWRITE.equals(batch.importMode())) {
                Map<String, Object> before = metricMap(old);
                int updated = metricsRepository.overwrite(old.id(), row.impressions(), row.clicks(),
                        row.spendCents(), row.conversions(), row.revenueCents(), batch.id(), now);
                if (updated != 1) {
                    throw new ApiException(ErrorCode.STATE_CONFLICT, "广告指标并发冲突");
                }
                Map<String, Object> after = new LinkedHashMap<>();
                after.put("id", old.id());
                after.put("campaign_id", row.campaignId());
                after.put("stat_date", row.statDate().toString());
                after.put("impressions", row.impressions());
                after.put("clicks", row.clicks());
                after.put("spend_cents", row.spendCents());
                after.put("conversions", row.conversions());
                after.put("revenue_cents", row.revenueCents());
                after.put("import_batch_id", batch.id());
                securityAuditService.recordStore(storeId, "USER", actorId, source, "AD_METRIC",
                        old.id(), "AD_METRIC_OVERWRITTEN", before, after);
                applied++;
            } else {
                metricsRepository.insert(UuidV7.nextString(), storeId, row.campaignId(),
                        row.statDate(), row.impressions(), row.clicks(), row.spendCents(),
                        row.conversions(), row.revenueCents(), batch.id(), now);
                applied++;
            }
        }
        int updatedBatch = importRepository.updateResult(batch.id(), "APPLIED", applied, skipped,
                0, now, now);
        if (updatedBatch != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "导入批次状态并发冲突");
        }
        Map<String, Object> beforeAudit = new LinkedHashMap<>();
        beforeAudit.put("status", batch.status());
        beforeAudit.put("applied_rows", batch.appliedRows());
        beforeAudit.put("skipped_rows", batch.skippedRows());
        Map<String, Object> afterAudit = new LinkedHashMap<>();
        afterAudit.put("batch_id", batch.id());
        afterAudit.put("status", "APPLIED");
        afterAudit.put("import_mode", batch.importMode());
        afterAudit.put("applied_rows", applied);
        afterAudit.put("skipped_rows", skipped);
        afterAudit.put("approval_id", approvalId);
        securityAuditService.recordStore(storeId, approvalId == null ? "USER" : "USER", actorId,
                source, "AD_IMPORT_BATCH", batch.id(), "AD_IMPORT_APPLIED", beforeAudit, afterAudit);
        emitImportCompleted(storeId, batch.id(), batch.importMode(), "APPLIED", applied, 0);
        deleteFile(batch.storagePath());
        return importRepository.findById(batch.id()).orElse(batch);
    }

    private AdImportBatchRow rejectBatchInternal(AdImportBatchRow batch, String actorId,
                                                 String source, String errorCode,
                                                 List<CsvError> errors, LocalDateTime now) {
        for (CsvError error : errors) {
            importRepository.insertError(UuidV7.nextString(), batch.storeId(), batch.id(),
                    error.rowNo(), error.errorCode(),
                    OpsSupport.truncate(error.message(), 512), null, now);
        }
        importRepository.updateResult(batch.id(), "REJECTED", 0, 0, errors.size(), now, now);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("batch_id", batch.id());
        after.put("status", "REJECTED");
        after.put("import_mode", batch.importMode());
        after.put("error_rows", errors.size());
        after.put("reason", errorCode);
        securityAuditService.recordStore(batch.storeId(), "USER", actorId, source,
                "AD_IMPORT_BATCH", batch.id(), "AD_IMPORT_REJECTED", null, after);
        emitImportCompleted(batch.storeId(), batch.id(), batch.importMode(), "REJECTED", 0,
                errors.size());
        deleteFile(batch.storagePath());
        return importRepository.findById(batch.id()).orElse(batch);
    }

    public AdImportBatchResponse reject(String userId, String storeId, String batchId,
                                        AdImportRejectRequest request) {
        support.requireWriteRole(userId, storeId);
        OpsSupport.requireUuidPath(batchId, "导入批次不存在");
        String reason = request == null || request.reason() == null ? null : request.reason().trim();
        if (reason == null || reason.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 不能为空",
                    Map.of("field", "reason"));
        }
        if (reason.length() > 512) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 长度不能超过 512",
                    Map.of("field", "reason"));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        AdImportBatchResponse response = transactionTemplate.execute(tx -> {
            AdImportBatchRow batch = importRepository.findByIdForUpdate(batchId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "导入批次不存在"));
            if (!storeId.equals(batch.storeId())) {
                support.crossStore(userId, batch.storeId(), "batch_belongs_to_other_store",
                        "/api/ops/ads/imports/" + batchId + "/reject");
            }
            if (!"READY".equals(batch.status()) && !"CONFIRM_PENDING".equals(batch.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "当前导入批次状态不可拒绝",
                        Map.of("status", batch.status()));
            }
            importRepository.updateResult(batch.id(), "REJECTED", 0, 0, 0, now, now);
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", batch.status());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("batch_id", batch.id());
            after.put("status", "REJECTED");
            after.put("reason", reason);
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "AD_IMPORT_BATCH", batch.id(), "AD_IMPORT_REJECTED", before, after);
            emitImportCompleted(storeId, batch.id(), batch.importMode(), "REJECTED", 0, 0);
            deleteFile(batch.storagePath());
            return toResponse(importRepository.findById(batch.id()).orElseThrow(), true);
        });
        if (response == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "导入批次拒绝失败");
        }
        return response;
    }

    public AdImportBatchRow markConfirmPending(String storeId, String actorId, String batchId,
                                               LocalDateTime now) {
        AdImportBatchRow batch = importRepository.findByIdForUpdate(batchId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "导入批次不存在"));
        if (!storeId.equals(batch.storeId())) {
            support.crossStore(actorId, batch.storeId(), "batch_belongs_to_other_store",
                    "/api/ops/actions");
        }
        if (!"READY".equals(batch.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 READY 批次可发起导入确认",
                    Map.of("status", batch.status()));
        }
        importRepository.updateStatus(batch.id(), "CONFIRM_PENDING", now);
        return importRepository.findById(batch.id()).orElse(batch);
    }

    public void restoreReady(String storeId, String batchId, LocalDateTime now) {
        importRepository.findByIdForUpdate(batchId).ifPresent(batch -> {
            if (storeId.equals(batch.storeId()) && "CONFIRM_PENDING".equals(batch.status())) {
                importRepository.updateStatus(batch.id(), "READY", now);
            }
        });
    }

    public void markActionFailureRejected(String storeId, String batchId, String actorId,
                                          String errorType, LocalDateTime now) {
        importRepository.findByIdForUpdate(batchId).ifPresent(batch -> {
            if (!storeId.equals(batch.storeId())) {
                return;
            }
            if ("CONFIRM_PENDING".equals(batch.status()) || "READY".equals(batch.status())
                    || "FAILED".equals(batch.status())) {
                importRepository.updateResult(batch.id(), "REJECTED", 0, 0,
                        Math.max(batch.errorRows(), 1), now, now);
                Map<String, Object> after = new LinkedHashMap<>();
                after.put("batch_id", batch.id());
                after.put("status", "REJECTED");
                after.put("error_type", errorType);
                securityAuditService.recordStore(storeId, "SYSTEM", null,
                        OpsSupport.SOURCE_APPROVAL_WORKER, "AD_IMPORT_BATCH", batch.id(),
                        "AD_IMPORT_REJECTED", null, after);
                emitImportCompleted(storeId, batch.id(), batch.importMode(), "REJECTED", 0,
                        Math.max(batch.errorRows(), 1));
                deleteFile(batch.storagePath());
            }
        });
    }

    private ParsedCsv parseCsv(String storeId, byte[] bytes, int maxRows) {
        if (bytes == null || bytes.length == 0) {
            throw fileInvalid("文件内容不能为空");
        }
        String content;
        try {
            content = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            throw fileInvalid("文件必须为 UTF-8 编码");
        }
        if (content.startsWith("\uFEFF")) {
            content = content.substring(1);
        }
        content = content.replace("\r\n", "\n").replace("\r", "\n");
        String[] rawLines = content.split("\n", -1);
        int lineCount = rawLines.length;
        while (lineCount > 0 && rawLines[lineCount - 1].trim().isEmpty()) {
            lineCount--;
        }
        if (lineCount == 0) {
            throw fileInvalid("文件不能为空");
        }
        List<String> header = parseCsvLine(rawLines[0]);
        for (int i = 0; i < header.size(); i++) {
            header.set(i, header.get(i).trim());
        }
        if (!header.equals(EXPECTED_HEADER)) {
            throw new ApiException(ErrorCode.FILE_INVALID, "CSV 表头不符合约定",
                    Map.of("expected_header", EXPECTED_HEADER));
        }
        Set<String> campaignIds = new HashSet<>();
        for (AdCampaignRow campaign : campaignRepository.listAll(storeId)) {
            campaignIds.add(campaign.id());
        }
        List<ParsedRow> rows = new ArrayList<>();
        List<CsvError> errors = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int dataRows = 0;
        for (int lineIndex = 1; lineIndex < lineCount; lineIndex++) {
            String line = rawLines[lineIndex];
            if (line.trim().isEmpty()) {
                continue;
            }
            dataRows++;
            if (dataRows > maxRows) {
                throw fileInvalid("CSV 行数超过限制 " + maxRows);
            }
            int rowNo = lineIndex + 1;
            List<String> fields = parseCsvLine(line);
            if (fields.size() != EXPECTED_HEADER.size()) {
                errors.add(new CsvError(rowNo, "INVALID_COLUMN_COUNT", "列数必须为 7"));
                continue;
            }
            String campaignId = fields.get(0).trim();
            String statDateRaw = fields.get(1).trim();
            if (!OpsSupport.isUuid(campaignId)) {
                errors.add(new CsvError(rowNo, "INVALID_CAMPAIGN_ID", "campaign_id 必须为 UUID"));
                continue;
            }
            if (!campaignIds.contains(campaignId)) {
                errors.add(new CsvError(rowNo, "CAMPAIGN_NOT_FOUND", "广告活动不存在或不属于当前店铺"));
                continue;
            }
            LocalDate statDate;
            try {
                statDate = LocalDate.parse(statDateRaw);
            } catch (Exception ex) {
                errors.add(new CsvError(rowNo, "INVALID_STAT_DATE", "stat_date 必须为 YYYY-MM-DD"));
                continue;
            }
            Long impressions = parseNonNegative(fields.get(2), rowNo, "impressions", errors);
            if (impressions == null) {
                continue;
            }
            Long clicks = parseNonNegative(fields.get(3), rowNo, "clicks", errors);
            if (clicks == null) {
                continue;
            }
            Long spend = parseNonNegative(fields.get(4), rowNo, "spend_cents", errors);
            if (spend == null) {
                continue;
            }
            Long conversions = parseNonNegative(fields.get(5), rowNo, "conversions", errors);
            if (conversions == null) {
                continue;
            }
            Long revenue = parseNonNegative(fields.get(6), rowNo, "revenue_cents", errors);
            if (revenue == null) {
                continue;
            }
            if (clicks > impressions) {
                errors.add(new CsvError(rowNo, "CLICKS_EXCEED_IMPRESSIONS",
                        "clicks 不能大于 impressions"));
                continue;
            }
            String key = campaignId + "|" + statDate;
            if (!seen.add(key)) {
                errors.add(new CsvError(rowNo, "DUPLICATE_ROW", "文件内 campaign_id+stat_date 重复"));
                continue;
            }
            rows.add(new ParsedRow(rowNo, campaignId, statDate, impressions, clicks, spend,
                    conversions, revenue));
        }
        return new ParsedCsv(rows, errors);
    }

    private Long parseNonNegative(String raw, int rowNo, String field, List<CsvError> errors) {
        String value = raw.trim();
        long parsed;
        try {
            if (!value.matches("-?\\d+")) {
                throw new NumberFormatException();
            }
            parsed = Long.parseLong(value);
        } catch (NumberFormatException ex) {
            errors.add(new CsvError(rowNo, "INVALID_INTEGER", field + " 必须为整数"));
            return null;
        }
        if (parsed < 0) {
            errors.add(new CsvError(rowNo, "NEGATIVE_VALUE", field + " 不能为负数"));
            return null;
        }
        return parsed;
    }

    private static List<String> parseCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    current.append(c);
                }
            } else if (c == '"') {
                inQuotes = true;
            } else if (c == ',') {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        fields.add(current.toString());
        return fields;
    }

    private AdImportBatchResponse toResponse(AdImportBatchRow row, boolean withErrors) {
        List<AdImportErrorResponse> errors = withErrors ? importRepository.listErrors(row.id())
                .stream().map(err -> new AdImportErrorResponse(err.rowNo(), err.errorCode(),
                        err.message())).toList() : List.of();
        return new AdImportBatchResponse(row.id(), row.storeId(), row.fileName(), row.fileSha256(),
                row.importMode(), row.status(), row.totalRows(), row.appliedRows(),
                row.skippedRows(), row.errorRows(), errors, row.createdAt(), row.finishedAt());
    }

    private AdImportBatchResponse parseReplay(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, AdImportBatchResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR,
                    "Failed to read stored ad import response");
        }
    }

    private void emitImportCompleted(String storeId, String batchId, String importMode,
                                     String status, int appliedRows, int errorRows) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("batch_id", batchId);
        payload.put("import_mode", importMode);
        payload.put("status", status);
        payload.put("applied_rows", appliedRows);
        payload.put("error_rows", errorRows);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "ad.import.completed", storeId, "AD_IMPORT_BATCH", batchId, 1L, payload, null));
    }

    private String writeFile(String batchId, byte[] bytes) {
        try {
            Path dir = Paths.get(importDir);
            Files.createDirectories(dir);
            Path target = dir.resolve(batchId + ".csv");
            Files.write(target, bytes);
            return target.toString();
        } catch (IOException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "保存导入文件失败");
        }
    }

    private byte[] readFile(String storagePath) {
        if (storagePath == null || storagePath.isBlank()) {
            throw new ApiException(ErrorCode.FILE_INVALID, "导入文件不存在");
        }
        try {
            return Files.readAllBytes(Paths.get(storagePath));
        } catch (IOException ex) {
            throw new ApiException(ErrorCode.FILE_INVALID, "导入文件不可读");
        }
    }

    private void deleteFile(String storagePath) {
        if (storagePath == null || storagePath.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(Paths.get(storagePath));
        } catch (IOException ignored) {
            // best effort cleanup
        }
    }

    private static Map<String, Object> metricMap(AdMetricRow row) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", row.id());
        map.put("campaign_id", row.campaignId());
        map.put("stat_date", row.statDate().toString());
        map.put("impressions", row.impressions());
        map.put("clicks", row.clicks());
        map.put("spend_cents", row.spendCents());
        map.put("conversions", row.conversions());
        map.put("revenue_cents", row.revenueCents());
        map.put("import_batch_id", row.importBatchId());
        return map;
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static ApiException fileInvalid(String message) {
        return new ApiException(ErrorCode.FILE_INVALID, message);
    }

    private record ParsedCsv(List<ParsedRow> rows, List<CsvError> errors) {
    }

    private record ParsedRow(int rowNo, String campaignId, LocalDate statDate, long impressions,
                             long clicks, long spendCents, long conversions, long revenueCents) {
    }

    private record CsvError(int rowNo, String errorCode, String message) {
    }
}
