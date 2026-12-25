package com.shopops.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank(message = "用户名不能为空")
        @Size(min = 3, max = 64, message = "用户名长度须为 3-64 个字符")
        @Pattern(regexp = "^[A-Za-z0-9_.-]+$", message = "用户名只能包含字母、数字、下划线、点和短横线")
        String username,
        @NotBlank(message = "密码不能为空")
        @Size(max = 72, message = "密码不能超过 72 个字节")
        String password,
        @Size(max = 128, message = "昵称不能超过 128 个字符")
        String nickname) {
}
