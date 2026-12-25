package com.shopops.store.dto;

import jakarta.validation.constraints.NotBlank;

public record MemberCreateRequest(
        @NotBlank(message = "user_id 不能为空") String userId,
        @NotBlank(message = "role 不能为空") String role) {
}
