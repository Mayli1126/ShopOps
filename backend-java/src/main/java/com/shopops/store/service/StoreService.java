package com.shopops.store.service;

import com.shopops.auth.repository.UserRepository;
import com.shopops.auth.repository.UserRow;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.store.dto.StoreCreateRequest;
import com.shopops.store.dto.StoreResponse;
import com.shopops.store.dto.StoreUpdateRequest;
import com.shopops.store.repository.StoreMemberRepository;
import com.shopops.store.repository.StoreRepository;
import com.shopops.store.repository.StoreRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.DateTimeException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class StoreService {
    private static final String DEFAULT_TIMEZONE = "Asia/Shanghai";

    private final StoreRepository storeRepository;
    private final StoreMemberRepository storeMemberRepository;
    private final UserRepository userRepository;
    private final StoreAccessGuard storeAccessGuard;
    private final SecurityAuditService securityAuditService;

    public StoreService(StoreRepository storeRepository,
                        StoreMemberRepository storeMemberRepository,
                        UserRepository userRepository,
                        StoreAccessGuard storeAccessGuard,
                        SecurityAuditService securityAuditService) {
        this.storeRepository = storeRepository;
        this.storeMemberRepository = storeMemberRepository;
        this.userRepository = userRepository;
        this.storeAccessGuard = storeAccessGuard;
        this.securityAuditService = securityAuditService;
    }

    @Transactional
    public StoreResponse create(String userId, StoreCreateRequest request) {
        UserRow user = userRepository.findById(userId)
                .filter(UserRow::isActive)
                .orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description()));
        if (user.isPlatformAdmin()) {
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("reason", "platform_admin_cannot_create_store");
            securityAuditService.recordGlobalIndependent("STORE_CREATE_DENIED", "USER", userId,
                    "STORE", UuidV7.nextString(), null, after);
            throw new ApiException(ErrorCode.FORBIDDEN, "平台管理员不能创建店铺");
        }
        String name = validateName(request.name());
        String timezone = validateTimezone(request.timezone() == null || request.timezone().isBlank()
                ? DEFAULT_TIMEZONE : request.timezone());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String storeId = UuidV7.nextString();
        storeRepository.insert(storeId, userId, name, timezone, "REAL", now);
        storeMemberRepository.insert(UuidV7.nextString(), storeId, userId, "STORE_ADMIN", "ACTIVE", now);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("store_id", storeId);
        after.put("owner_id", userId);
        after.put("name", name);
        after.put("timezone", timezone);
        after.put("store_type", "REAL");
        securityAuditService.recordStore(storeId, "USER", userId, SecurityAuditService.SOURCE_STORE_API,
                "STORE", storeId, "STORE_CREATED", null, after);
        return toResponse(storeRepository.findById(storeId).orElseThrow());
    }

    public PageResult<StoreResponse> list(String userId, PageQuery query) {
        long total = storeRepository.countActiveStoresForUser(userId);
        List<StoreResponse> items = storeRepository
                .listActiveStoresForUser(userId, query.pageSize(), query.offset()).stream()
                .map(StoreService::toResponse)
                .toList();
        return PageResult.of(items, total, query);
    }

    public StoreResponse get(String userId, String storeId) {
        storeAccessGuard.requireActiveMember(userId, storeId, SecurityAuditService.SOURCE_STORE_API);
        StoreRow store = storeRepository.findById(storeId)
                .orElseThrow(() -> new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                        ErrorCode.CROSS_STORE_ACCESS.description()));
        if (!store.isActive()) {
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        return toResponse(store);
    }

    @Transactional
    public StoreResponse update(String userId, String storeId, StoreUpdateRequest request) {
        storeAccessGuard.requireStoreAdmin(userId, storeId, SecurityAuditService.SOURCE_STORE_API);
        StoreRow store = storeRepository.findById(storeId)
                .filter(StoreRow::isActive)
                .orElseThrow(() -> new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                        ErrorCode.CROSS_STORE_ACCESS.description()));
        String newName = request.name() == null ? store.name() : validateName(request.name());
        String newTimezone = request.timezone() == null
                ? store.timezone() : validateTimezone(request.timezone());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        storeRepository.updateNameTimezone(storeId, newName, newTimezone, now);
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("name", store.name());
        before.put("timezone", store.timezone());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("name", newName);
        after.put("timezone", newTimezone);
        securityAuditService.recordStore(storeId, "USER", userId, SecurityAuditService.SOURCE_STORE_API,
                "STORE", storeId, "STORE_UPDATED", before, after);
        return toResponse(storeRepository.findById(storeId).orElseThrow());
    }

    public static PageQuery validatePageQuery(Integer page, Integer pageSize) {
        PageQuery query = PageQuery.of(page, pageSize);
        if (query.page() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "page 必须大于等于 1",
                    Map.of("field", "page"));
        }
        if (query.pageSize() < 1 || query.pageSize() > PageQuery.MAX_PAGE_SIZE) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "page_size 超出范围",
                    Map.of("field", "page_size"));
        }
        return query;
    }

    private static String validateName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty() || name.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "店铺名称不能为空且不超过 128 个字符",
                    Map.of("field", "name"));
        }
        return name;
    }

    private static String validateTimezone(String raw) {
        String timezone = raw == null ? "" : raw.trim();
        if (timezone.isEmpty() || timezone.length() > 64 || timezone.startsWith("+")
                || timezone.startsWith("-")) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "时区不合法",
                    Map.of("field", "timezone"));
        }
        try {
            ZoneId.of(timezone);
        } catch (DateTimeException ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "时区不合法",
                    Map.of("field", "timezone"));
        }
        return timezone;
    }

    private static StoreResponse toResponse(StoreRow store) {
        return new StoreResponse(
                store.id(), store.ownerId(), store.name(), store.timezone(), store.status(),
                store.storeType(), store.seedVersion(), store.evalRunId(),
                store.createdAt(), store.updatedAt());
    }
}
