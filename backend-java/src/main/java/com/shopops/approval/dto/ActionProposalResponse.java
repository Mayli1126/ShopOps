package com.shopops.approval.dto;

public record ActionProposalResponse(
        String approvalId,
        String status,
        String approvalMode,
        String summary) {
}
