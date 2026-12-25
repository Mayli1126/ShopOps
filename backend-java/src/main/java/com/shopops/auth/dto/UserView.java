package com.shopops.auth.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UserView(String id, String username, String nickname, String platformRole) {
}
