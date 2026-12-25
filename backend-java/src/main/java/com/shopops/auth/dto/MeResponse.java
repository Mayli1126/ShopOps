package com.shopops.auth.dto;

import java.util.List;

public record MeResponse(UserView user, List<StoreMembershipView> stores) {
}
