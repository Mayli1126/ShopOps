package com.shopops.order.service;

import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.order.dto.AddressRequest;
import com.shopops.order.dto.AddressResponse;
import com.shopops.order.dto.AddressUpdateRequest;
import com.shopops.order.repository.AddressRepository;
import com.shopops.order.repository.OrderRows.AddressRow;
import com.shopops.order.repository.UserLockRepository;
import com.shopops.store.dto.OperationAcceptedResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class AddressService {
    private static final Pattern PHONE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");

    private final AddressRepository addressRepository;
    private final UserLockRepository userLockRepository;
    private final SecurityAuditService securityAuditService;
    private final TransactionTemplate transactionTemplate;

    public AddressService(AddressRepository addressRepository,
                          UserLockRepository userLockRepository,
                          SecurityAuditService securityAuditService,
                          PlatformTransactionManager transactionManager) {
        this.addressRepository = addressRepository;
        this.userLockRepository = userLockRepository;
        this.securityAuditService = securityAuditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public PageResult<AddressResponse> list(String userId, Integer page, Integer pageSize) {
        PageQuery query = OrderValidation.validatePage(page, pageSize);
        long total = addressRepository.countActiveByUser(userId);
        List<AddressResponse> items = addressRepository
                .listActiveByUser(userId, query.pageSize(), query.offset()).stream()
                .map(AddressService::toResponse)
                .toList();
        return PageResult.of(items, total, query);
    }

    public AddressResponse create(String userId, AddressRequest request) {
        String recipient = requireText(request.recipient(), 128, "recipient");
        String phone = validPhone(request.phone());
        String province = requireText(request.province(), 64, "province");
        String city = requireText(request.city(), 64, "city");
        String district = optionalText(request.district(), 64, "district");
        String detail = requireText(request.detail(), 512, "detail");
        return transactionTemplate.execute(status -> {
            userLockRepository.lockUser(userId);
            boolean makeDefault = addressRepository.countActiveByUser(userId) == 0
                    || Boolean.TRUE.equals(request.isDefault());
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            if (makeDefault) {
                addressRepository.clearDefaults(userId, now);
            }
            String id = UuidV7.nextString();
            addressRepository.insert(id, userId, recipient, phone, province, city, district, detail,
                    makeDefault, now);
            audit("ADDRESS_CREATED", userId, id, null, auditFields(recipient, phone, city, district,
                    detail, makeDefault));
            AddressRow row = addressRepository.findActiveByIdAndUser(id, userId).orElseThrow();
            return toResponse(row);
        });
    }

    public AddressResponse update(String userId, String id, AddressUpdateRequest request) {
        if (!OrderValidation.isUuid(id)) {
            throw notFound();
        }
        return transactionTemplate.execute(status -> {
            userLockRepository.lockUser(userId);
            AddressRow current = addressRepository.findActiveByIdAndUser(id, userId)
                    .orElseThrow(AddressService::notFound);
            String recipient = request.recipient() == null
                    ? current.recipient() : requireText(request.recipient(), 128, "recipient");
            String phone = request.phone() == null ? current.phone() : validPhone(request.phone());
            String province = request.province() == null
                    ? current.province() : requireText(request.province(), 64, "province");
            String city = request.city() == null
                    ? current.city() : requireText(request.city(), 64, "city");
            String district = request.district() == null
                    ? current.district() : optionalText(request.district(), 64, "district");
            String detail = request.detail() == null
                    ? current.detail() : requireText(request.detail(), 512, "detail");
            boolean newDefault = request.isDefault() == null ? current.isDefault() : request.isDefault();
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            if (newDefault) {
                addressRepository.clearDefaults(userId, now);
            }
            addressRepository.update(id, userId, recipient, phone, province, city, district, detail,
                    newDefault, now);
            audit("ADDRESS_UPDATED", userId, id,
                    auditFields(current.recipient(), current.phone(), current.city(), current.district(),
                            current.detail(), current.isDefault()),
                    auditFields(recipient, phone, city, district, detail, newDefault));
            return toResponse(addressRepository.findActiveByIdAndUser(id, userId).orElseThrow());
        });
    }

    public OperationAcceptedResponse delete(String userId, String id) {
        if (!OrderValidation.isUuid(id)) {
            throw notFound();
        }
        return transactionTemplate.execute(status -> {
            userLockRepository.lockUser(userId);
            AddressRow current = addressRepository.findActiveByIdAndUser(id, userId)
                    .orElseThrow(AddressService::notFound);
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            addressRepository.softDelete(id, userId, now);
            audit("ADDRESS_DELETED", userId, id,
                    auditFields(current.recipient(), current.phone(), current.city(), current.district(),
                            current.detail(), current.isDefault()), null);
            return new OperationAcceptedResponse(id, "DELETED");
        });
    }

    public AddressResponse setDefault(String userId, String id) {
        if (!OrderValidation.isUuid(id)) {
            throw notFound();
        }
        return transactionTemplate.execute(status -> {
            userLockRepository.lockUser(userId);
            AddressRow current = addressRepository.findActiveByIdAndUser(id, userId)
                    .orElseThrow(AddressService::notFound);
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            addressRepository.clearDefaults(userId, now);
            addressRepository.setDefault(id, userId, now);
            audit("ADDRESS_SET_DEFAULT", userId, id,
                    auditFields(current.recipient(), current.phone(), current.city(), current.district(),
                            current.detail(), current.isDefault()),
                    auditFields(current.recipient(), current.phone(), current.city(), current.district(),
                            current.detail(), true));
            return toResponse(addressRepository.findActiveByIdAndUser(id, userId).orElseThrow());
        });
    }

    private void audit(String action, String userId, String addressId, Map<String, Object> before,
                       Map<String, Object> after) {
        securityAuditService.recordGlobal(action, "USER", userId, "USER_ADDRESS", addressId,
                before, after);
    }

    private static Map<String, Object> auditFields(String recipient, String phone, String city,
                                                   String district, String detail, boolean isDefault) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("recipient_masked", OrderValidation.maskUsernameOrName(recipient));
        map.put("phone_masked", OrderValidation.maskPhone(phone));
        map.put("city", city);
        if (district != null) {
            map.put("district", district);
        }
        map.put("detail_length", detail == null ? 0 : detail.length());
        map.put("is_default", isDefault);
        return map;
    }

    private static String requireText(String value, int max, String field) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty() || text.length() > max) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "字段不能为空且长度需符合要求",
                    Map.of("field", field));
        }
        return text;
    }

    private static String optionalText(String value, int max, String field) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() > max) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "字段长度超出限制",
                    Map.of("field", field));
        }
        return text;
    }

    private static String validPhone(String value) {
        String phone = value == null ? "" : value.trim();
        if (!PHONE_PATTERN.matcher(phone).matches() || phone.length() > 32) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "手机号格式不合法",
                    Map.of("field", "phone"));
        }
        return phone;
    }

    private static AddressResponse toResponse(AddressRow row) {
        return new AddressResponse(
                row.id(), row.userId(), row.recipient(), row.phone(), row.province(), row.city(),
                row.district(), row.detail(), row.isDefault(), row.createdAt());
    }

    private static ApiException notFound() {
        return new ApiException(ErrorCode.NOT_FOUND, "地址不存在");
    }
}
