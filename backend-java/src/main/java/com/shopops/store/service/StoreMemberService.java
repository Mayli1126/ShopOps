package com.shopops.store.service;

import com.shopops.auth.repository.UserRepository;
import com.shopops.auth.repository.UserRow;
import com.shopops.authz.StoreRole;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.store.dto.MemberCreateRequest;
import com.shopops.store.dto.MemberUpdateRequest;
import com.shopops.store.dto.OperationAcceptedResponse;
import com.shopops.store.dto.StoreMemberResponse;
import com.shopops.store.repository.StoreMemberRepository;
import com.shopops.store.repository.StoreMemberRow;
import com.shopops.store.repository.StoreRepository;
import com.shopops.store.repository.StoreRow;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class StoreMemberService {
    private static final String ACTIVE = "ACTIVE";
    private static final String DISABLED = "DISABLED";

    private final StoreMemberRepository storeMemberRepository;
    private final StoreRepository storeRepository;
    private final UserRepository userRepository;
    private final StoreAccessGuard storeAccessGuard;
    private final SecurityAuditService securityAuditService;
    private final List<MemberRemovalGuard> removalGuards;

    public StoreMemberService(StoreMemberRepository storeMemberRepository,
                              StoreRepository storeRepository,
                              UserRepository userRepository,
                              StoreAccessGuard storeAccessGuard,
                              SecurityAuditService securityAuditService,
                              List<MemberRemovalGuard> removalGuards) {
        this.storeMemberRepository = storeMemberRepository;
        this.storeRepository = storeRepository;
        this.userRepository = userRepository;
        this.storeAccessGuard = storeAccessGuard;
        this.securityAuditService = securityAuditService;
        this.removalGuards = removalGuards == null ? List.of() : removalGuards;
    }

    public PageResult<StoreMemberResponse> list(String userId, String storeId, PageQuery query) {
        storeAccessGuard.requireActiveMember(userId, storeId, SecurityAuditService.SOURCE_STORE_API);
        long total = storeMemberRepository.countByStore(storeId);
        List<StoreMemberResponse> items = storeMemberRepository
                .listByStore(storeId, query.pageSize(), query.offset()).stream()
                .map(StoreMemberService::toResponse)
                .toList();
        return PageResult.of(items, total, query);
    }

    @Transactional
    public StoreMemberResponse add(String actorUserId, String storeId, MemberCreateRequest request) {
        storeAccessGuard.requireStoreAdmin(actorUserId, storeId, SecurityAuditService.SOURCE_STORE_API);
        StoreAccessGuard.requireUuid(request.userId(), "user_id");
        StoreRole role = StoreRole.from(request.role());
        String targetUserId = request.userId();
        if (actorUserId.equals(targetUserId)) {
            deny(storeId, actorUserId, "self_member_add");
            throw new ApiException(ErrorCode.FORBIDDEN, "不能给自己添加成员角色",
                    Map.of("reason", "self_member_add"));
        }
        UserRow target = userRepository.findById(targetUserId)
                .filter(UserRow::isActive)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "目标用户不存在",
                        Map.of("field", "user_id")));
        if (target.isPlatformAdmin()) {
            deny(storeId, actorUserId, "platform_admin_member_forbidden");
            throw new ApiException(ErrorCode.FORBIDDEN, "平台管理员不能加入店铺成员",
                    Map.of("reason", "platform_admin_member_forbidden"));
        }
        if (storeMemberRepository.findByStoreAndUser(storeId, targetUserId).isPresent()) {
            throw duplicateMember(storeId, targetUserId);
        }
        if (!storeRepository.lockByIdForUpdate(storeId)) {
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String memberId = UuidV7.nextString();
        try {
            storeMemberRepository.insert(memberId, storeId, targetUserId, role.name(), ACTIVE, now);
        } catch (DuplicateKeyException ex) {
            throw duplicateMember(storeId, targetUserId);
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("member_id", memberId);
        after.put("user_id", targetUserId);
        after.put("role", role.name());
        after.put("status", ACTIVE);
        securityAuditService.recordStore(storeId, "USER", actorUserId,
                SecurityAuditService.SOURCE_STORE_API, "STORE_MEMBER", memberId,
                "STORE_MEMBER_ADDED", null, after);
        return toResponse(storeMemberRepository.findByStoreAndUser(storeId, targetUserId).orElseThrow());
    }

    @Transactional
    public StoreMemberResponse update(String actorUserId, String storeId, String targetUserId,
                                      MemberUpdateRequest request) {
        storeAccessGuard.requireStoreAdmin(actorUserId, storeId, SecurityAuditService.SOURCE_STORE_API);
        StoreAccessGuard.requireUuid(targetUserId, "userId");
        StoreRole requestedRole = request.role() == null ? null : StoreRole.from(request.role());
        String requestedStatus = request.status() == null ? null : validateStatus(request.status());
        if (!storeRepository.lockByIdForUpdate(storeId)) {
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        StoreMemberRow member = storeMemberRepository.findByStoreAndUser(storeId, targetUserId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "成员不存在",
                        Map.of("field", "userId")));
        StoreRow store = storeRepository.findById(storeId)
                .orElseThrow(() -> new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                        ErrorCode.CROSS_STORE_ACCESS.description()));
        String newRole = requestedRole == null ? member.role() : requestedRole.name();
        String newStatus = requestedStatus == null ? member.status() : requestedStatus;
        boolean changes = !newRole.equals(member.role()) || !newStatus.equals(member.status());
        if (!changes) {
            return toResponse(member);
        }
        if (store.ownerId().equals(targetUserId)) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "店铺所有者不可被禁用或改角色",
                    Map.of("reason", "owner_protected", "store_id", storeId, "user_id", targetUserId));
        }
        boolean wasActiveAdmin = "STORE_ADMIN".equals(member.role()) && ACTIVE.equals(member.status());
        boolean remainsActiveAdmin = "STORE_ADMIN".equals(newRole) && ACTIVE.equals(newStatus);
        if (wasActiveAdmin && !remainsActiveAdmin
                && storeMemberRepository.countOtherActiveAdmins(storeId, targetUserId) == 0) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "至少保留一个有效 STORE_ADMIN",
                    Map.of("reason", "last_store_admin", "store_id", storeId, "user_id", targetUserId));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        storeMemberRepository.updateRoleStatus(member.id(), newRole, newStatus, now);
        Map<String, Object> before = roleStatus(member.role(), member.status());
        Map<String, Object> after = roleStatus(newRole, newStatus);
        securityAuditService.recordStore(storeId, "USER", actorUserId,
                SecurityAuditService.SOURCE_STORE_API, "STORE_MEMBER", member.id(),
                "STORE_MEMBER_UPDATED", before, after);
        return toResponse(storeMemberRepository.findByStoreAndUser(storeId, targetUserId).orElseThrow());
    }

    @Transactional
    public OperationAcceptedResponse remove(String actorUserId, String storeId, String targetUserId) {
        storeAccessGuard.requireStoreAdmin(actorUserId, storeId, SecurityAuditService.SOURCE_STORE_API);
        StoreAccessGuard.requireUuid(targetUserId, "userId");
        if (!storeRepository.lockByIdForUpdate(storeId)) {
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        StoreMemberRow member = storeMemberRepository.findByStoreAndUser(storeId, targetUserId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "成员不存在",
                        Map.of("field", "userId")));
        StoreRow store = storeRepository.findById(storeId)
                .orElseThrow(() -> new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                        ErrorCode.CROSS_STORE_ACCESS.description()));
        if (store.ownerId().equals(targetUserId)) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "店铺所有者不可被移除",
                    Map.of("reason", "owner_protected", "store_id", storeId, "user_id", targetUserId));
        }
        if ("STORE_ADMIN".equals(member.role()) && ACTIVE.equals(member.status())
                && storeMemberRepository.countOtherActiveAdmins(storeId, targetUserId) == 0) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "至少保留一个有效 STORE_ADMIN",
                    Map.of("reason", "last_store_admin", "store_id", storeId, "user_id", targetUserId));
        }
        if (DISABLED.equals(member.status())) {
            return new OperationAcceptedResponse(member.id(), DISABLED);
        }
        for (MemberRemovalGuard guard : removalGuards) {
            guard.beforeRemove(storeId, member);
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        storeMemberRepository.updateRoleStatus(member.id(), member.role(), DISABLED, now);
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("role", member.role());
        before.put("status", member.status());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("role", member.role());
        after.put("status", DISABLED);
        securityAuditService.recordStore(storeId, "USER", actorUserId,
                SecurityAuditService.SOURCE_STORE_API, "STORE_MEMBER", member.id(),
                "STORE_MEMBER_REMOVED", before, after);
        return new OperationAcceptedResponse(member.id(), DISABLED);
    }

    private void deny(String storeId, String actorUserId, String reason) {
        securityAuditService.recordAccessDenied(storeId, actorUserId,
                SecurityAuditService.SOURCE_STORE_API, "ACCESS_DENIED", reason, null);
    }

    private static ApiException duplicateMember(String storeId, String userId) {
        return new ApiException(ErrorCode.STATE_CONFLICT, "成员已存在",
                Map.of("reason", "duplicate_member", "store_id", storeId, "user_id", userId));
    }

    private static String validateStatus(String raw) {
        String status = raw == null ? "" : raw.trim();
        if (!ACTIVE.equals(status) && !DISABLED.equals(status)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "成员状态不合法",
                    Map.of("field", "status"));
        }
        return status;
    }

    private static Map<String, Object> roleStatus(String role, String status) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("role", role);
        map.put("status", status);
        return map;
    }

    private static StoreMemberResponse toResponse(StoreMemberRow row) {
        return new StoreMemberResponse(row.id(), row.storeId(), row.userId(), row.role(), row.status());
    }
}
