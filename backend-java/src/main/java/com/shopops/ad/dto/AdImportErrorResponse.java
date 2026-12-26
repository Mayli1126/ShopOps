package com.shopops.ad.dto;

public record AdImportErrorResponse(int rowNo, String errorCode, String message) {
}
