package com.shopops.approval.spi;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;

/**
 * Failure raised inside a handler phase-1 transaction. The transaction rolls back and the core
 * records retry/terminal state in an independent phase-2 transaction.
 */
public class ActionExecutionException extends RuntimeException {
    private final String errorType;
    private final boolean retryable;

    public ActionExecutionException(String errorType, boolean retryable, String safeMessage) {
        super(safeMessage == null || safeMessage.isBlank() ? errorType : safeMessage);
        this.errorType = errorType == null || errorType.isBlank() ? "EXECUTION_FAILED" : errorType;
        this.retryable = retryable;
    }

    public static ActionExecutionException fromApi(ApiException ex) {
        boolean retryable = ex.getErrorCode() == ErrorCode.INTERNAL_ERROR
                || ex.getErrorCode() == ErrorCode.TOOL_TIMEOUT;
        return new ActionExecutionException(ex.getErrorCode().code(), retryable, ex.getMessage());
    }

    public String getErrorType() {
        return errorType;
    }

    public boolean isRetryable() {
        return retryable;
    }

    public String safeMessage() {
        return getMessage();
    }
}
