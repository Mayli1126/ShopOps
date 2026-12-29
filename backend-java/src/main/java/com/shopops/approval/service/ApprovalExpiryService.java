package com.shopops.approval.service;

import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.common.trace.TraceContextScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Expiry scanner for PENDING and APPROVED approvals. Each candidate is transitioned to EXPIRED in
 * its own REQUIRES_NEW transaction with approval_events, audit, approval.expired Outbox and pending
 * object writeback (D21 Q5/Q6). Executable approvals are checked for expiry before execution.
 */
@Service
public class ApprovalExpiryService {
    private static final Logger log = LoggerFactory.getLogger(ApprovalExpiryService.class);

    private final ApprovalRepository approvalRepository;
    private final ApprovalLifecycleService lifecycleService;
    private final TransactionTemplate independentTx;
    private final int batchSize;

    public ApprovalExpiryService(ApprovalRepository approvalRepository,
                                 ApprovalLifecycleService lifecycleService,
                                 PlatformTransactionManager transactionManager,
                                 @Value("${shopops.approval.expiry-scan-batch-size:100}") int batchSize) {
        this.approvalRepository = approvalRepository;
        this.lifecycleService = lifecycleService;
        this.independentTx = new TransactionTemplate(transactionManager);
        this.independentTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.batchSize = Math.max(1, batchSize);
    }

    public int scanExpiredApprovals(LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-approval-expiry")) {
            int expired = 0;
            for (int guard = 0; guard < 100; guard++) {
                List<String> ids = approvalRepository.findExpiredCandidateIds(now, batchSize);
                if (ids.isEmpty()) {
                    break;
                }
                int batchExpired = 0;
                for (String id : ids) {
                    if (expireOne(id, now)) {
                        batchExpired++;
                    }
                }
                expired += batchExpired;
                if (batchExpired == 0 || ids.size() < batchSize) {
                    break;
                }
            }
            return expired;
        }
    }

    public boolean expireOne(String approvalId, LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("approval-expiry")) {
            try {
                Boolean result = independentTx.execute(tx -> {
                    ApprovalRow row = approvalRepository.findByIdForUpdate(approvalId).orElse(null);
                    if (row == null) {
                        return false;
                    }
                    if (!"PENDING".equals(row.status()) && !"APPROVED".equals(row.status())) {
                        return false;
                    }
                    if (row.expiresAt().isAfter(now)) {
                        return false;
                    }
                    lifecycleService.expireLocked(row, now, ApprovalEventService.SOURCE_WORKER);
                    return true;
                });
                return Boolean.TRUE.equals(result);
            } catch (RuntimeException ex) {
                log.warn("Expiry transition failed for approval {}: {}", approvalId,
                        ex.getClass().getSimpleName());
                return false;
            }
        }
    }
}
