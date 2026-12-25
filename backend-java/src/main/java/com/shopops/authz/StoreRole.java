package com.shopops.authz;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;

import java.util.Map;

public enum StoreRole {
    STORE_ADMIN,
    OPS,
    CS,
    APPROVER;

    private static final Map<String, StoreRole> BY_NAME = Map.of(
            "STORE_ADMIN", STORE_ADMIN,
            "OPS", OPS,
            "CS", CS,
            "APPROVER", APPROVER);

    public static StoreRole from(String value) {
        StoreRole role = value == null ? null : BY_NAME.get(value);
        if (role == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Invalid store role",
                    Map.of("field", "role"));
        }
        return role;
    }
}
