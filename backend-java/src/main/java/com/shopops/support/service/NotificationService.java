package com.shopops.support.service;

import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.support.dto.NotificationResponse;
import com.shopops.support.repository.NotificationRepository;
import com.shopops.support.repository.SupportRows.NotificationRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** D26 user/store notifications list and idempotent read marking. */
@Service
public class NotificationService {
    private final NotificationRepository notificationRepository;
    private final SupportViewMapper viewMapper;
    private final OpsSupport support;
    private final SecurityAuditService securityAuditService;
    private final TransactionTemplate transactionTemplate;

    public NotificationService(NotificationRepository notificationRepository,
                               SupportViewMapper viewMapper,
                               OpsSupport support,
                               SecurityAuditService securityAuditService,
                               PlatformTransactionManager transactionManager) {
        this.notificationRepository = notificationRepository;
        this.viewMapper = viewMapper;
        this.support = support;
        this.securityAuditService = securityAuditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PageResult<NotificationResponse> listMine(String userId, String statusRaw, Integer page,
                                                     Integer pageSize, String sort) {
        SupportTicketService.requireUser(userId);
        String status = OpsSupport.validateEnum(statusRaw, "status",
                SupportConstants.NOTIFICATION_STATUSES, true);
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sortValue = OpsSupport.validateSort(sort);
        long total = notificationRepository.count(null, userId, "USER", status);
        List<NotificationResponse> items = notificationRepository
                .list(null, userId, "USER", status, sortValue, query.pageSize(), query.offset())
                .stream().map(viewMapper::toNotification).toList();
        return PageResult.of(items, total, query);
    }

    public NotificationResponse readMine(String userId, String notificationId) {
        SupportTicketService.requireUser(userId);
        OpsSupport.requireUuidPath(notificationId, "通知不存在");
        NotificationRow snapshot = notificationRepository.findById(notificationId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "通知不存在"));
        if (!"USER".equals(snapshot.audience()) || !userId.equals(snapshot.userId())) {
            securityAuditService.recordAccessDenied(snapshot.storeId(), userId,
                    OpsSupport.SOURCE_MALL_API, "CROSS_STORE_ACCESS_DENIED",
                    "notification_belongs_to_other_user", "/api/mall/notifications/" + notificationId);
            throw new ApiException(ErrorCode.NOT_FOUND, "通知不存在");
        }
        if ("READ".equals(snapshot.status()) || snapshot.readAt() != null) {
            return viewMapper.toNotification(snapshot);
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        NotificationResponse response = transactionTemplate.execute(tx -> {
            NotificationRow locked = notificationRepository.findByIdForUpdate(notificationId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "通知不存在"));
            if (!"READ".equals(locked.status()) && locked.readAt() == null) {
                int updated = notificationRepository.markRead(locked.id(), now);
                if (updated != 1) {
                    throw new ApiException(ErrorCode.STATE_CONFLICT, "通知状态并发冲突");
                }
                Map<String, Object> after = new LinkedHashMap<>();
                after.put("notification_id", locked.id());
                after.put("status", "READ");
                after.put("read_at", OpsSupport.instant(now));
                securityAuditService.recordStore(locked.storeId(), "USER", userId,
                        OpsSupport.SOURCE_MALL_API, "NOTIFICATION", locked.id(),
                        "NOTIFICATION_READ", null, after);
            }
            return viewMapper.toNotification(notificationRepository.findById(locked.id())
                    .orElse(locked));
        });
        if (response == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "通知标记已读失败");
        }
        return response;
    }

    public PageResult<NotificationResponse> listOps(String userId, String storeId,
                                                    String statusRaw, Integer page,
                                                    Integer pageSize, String sort) {
        support.requireRead(userId, storeId);
        String status = OpsSupport.validateEnum(statusRaw, "status",
                SupportConstants.NOTIFICATION_STATUSES, true);
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sortValue = OpsSupport.validateSort(sort);
        long total = notificationRepository.count(storeId, null, "STORE_OPS", status);
        List<NotificationResponse> items = notificationRepository
                .list(storeId, null, "STORE_OPS", status, sortValue, query.pageSize(),
                        query.offset()).stream()
                .map(viewMapper::toNotification).toList();
        return PageResult.of(items, total, query);
    }

    public NotificationResponse readOps(String userId, String storeId, String notificationId) {
        support.requireRead(userId, storeId);
        OpsSupport.requireUuidPath(notificationId, "通知不存在");
        NotificationRow snapshot = notificationRepository.findById(notificationId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "通知不存在"));
        if (!storeId.equals(snapshot.storeId())) {
            support.crossStore(userId, snapshot.storeId(), "notification_belongs_to_other_store",
                    "/api/ops/notifications/" + notificationId + "/read");
        }
        if (!"STORE_OPS".equals(snapshot.audience())) {
            throw new ApiException(ErrorCode.NOT_FOUND, "通知不存在");
        }
        if ("READ".equals(snapshot.status()) || snapshot.readAt() != null) {
            return viewMapper.toNotification(snapshot);
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        NotificationResponse response = transactionTemplate.execute(tx -> {
            NotificationRow locked = notificationRepository.findByIdForUpdate(notificationId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "通知不存在"));
            if (!"READ".equals(locked.status()) && locked.readAt() == null) {
                int updated = notificationRepository.markRead(locked.id(), now);
                if (updated != 1) {
                    throw new ApiException(ErrorCode.STATE_CONFLICT, "通知状态并发冲突");
                }
                Map<String, Object> after = new LinkedHashMap<>();
                after.put("notification_id", locked.id());
                after.put("status", "READ");
                after.put("read_at", OpsSupport.instant(now));
                securityAuditService.recordStore(storeId, "USER", userId,
                        OpsSupport.SOURCE_OPS_API, "NOTIFICATION", locked.id(),
                        "NOTIFICATION_READ", null, after);
            }
            return viewMapper.toNotification(notificationRepository.findById(locked.id())
                    .orElse(locked));
        });
        if (response == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "通知标记已读失败");
        }
        return response;
    }
}
