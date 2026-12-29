package com.shopops.common.error;

import com.shopops.common.logging.LogSanitizer;
import com.shopops.common.web.ErrorResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Maps exceptions to the stable ShopOps error envelope without leaking stack traces.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<ErrorResponse> handleRateLimitExceeded(RateLimitExceededException ex) {
        return ResponseEntity.status(ErrorCode.RATE_LIMITED.httpStatus())
                .header("Retry-After", String.valueOf(ex.getRetryAfterSeconds()))
                .body(ErrorResponse.of(ErrorCode.RATE_LIMITED, ex.getMessage(), ex.getDetails()));
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> handleApiException(ApiException ex) {
        if (ex.getDetails().get("retry_after_seconds") instanceof Number retryAfter) {
            return ResponseEntity.status(ex.getErrorCode().httpStatus())
                    .header("Retry-After", String.valueOf(Math.max(1L, retryAfter.longValue())))
                    .body(ErrorResponse.of(ex.getErrorCode(), ex.getMessage(), ex.getDetails()));
        }
        return build(ex.getErrorCode(), ex.getMessage(), ex.getDetails());
    }

    @ExceptionHandler(UnprocessableValidationException.class)
    public ResponseEntity<ErrorResponse> handleUnprocessableValidation(
            UnprocessableValidationException ex) {
        return ResponseEntity.status(422).body(ErrorResponse.of(
                ErrorCode.VALIDATION_ERROR, ex.getMessage(), ex.getDetails()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
        return validationError(ex.getBindingResult().getAllErrors());
    }

    @ExceptionHandler(BindException.class)
    public ResponseEntity<ErrorResponse> handleBindException(BindException ex) {
        return validationError(ex.getBindingResult().getAllErrors());
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponse> handleConstraintViolation(ConstraintViolationException ex) {
        List<Map<String, Object>> errors = new ArrayList<>();
        for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("field", String.valueOf(violation.getPropertyPath()));
            item.put("message", violation.getMessage());
            errors.add(item);
        }
        return build(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.description(), Map.of("errors", errors));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingServletRequestParameterException.class,
            MissingRequestHeaderException.class, MethodArgumentTypeMismatchException.class,
            IllegalArgumentException.class})
    public ResponseEntity<ErrorResponse> handleBadRequest(Exception ex) {
        return build(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.description(), Map.of());
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ErrorResponse> handleNotFound(Exception ex) {
        return build(ErrorCode.NOT_FOUND, ErrorCode.NOT_FOUND.description(), Map.of());
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException ex) {
        return build(ErrorCode.FORBIDDEN, ErrorCode.FORBIDDEN.description(), Map.of());
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ErrorResponse> handleAuthentication(AuthenticationException ex) {
        return build(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description(), Map.of());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) {
        log.error("Unhandled exception: {}", sanitizedStackTrace(ex));
        return build(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.description(), Map.of());
    }

    private ResponseEntity<ErrorResponse> validationError(List<ObjectError> inputErrors) {
        List<Map<String, Object>> errors = new ArrayList<>();
        for (ObjectError error : inputErrors) {
            Map<String, Object> item = new LinkedHashMap<>();
            if (error instanceof FieldError fieldError) {
                item.put("field", fieldError.getField());
            } else {
                item.put("field", error.getObjectName());
            }
            item.put("message", error.getDefaultMessage());
            errors.add(item);
        }
        return build(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.description(),
                Map.of("errors", errors));
    }

    private ResponseEntity<ErrorResponse> build(ErrorCode code, String message, Map<String, Object> details) {
        String safeLogMessage = LogSanitizer.sanitizeMessage(message);
        if (code.httpStatus() >= 500) {
            log.error("Request failed with {} ({})", code.code(), safeLogMessage);
        } else {
            log.debug("Request rejected with {} ({})", code.code(), safeLogMessage);
        }
        return ResponseEntity.status(code.httpStatus()).body(ErrorResponse.of(code, message, details));
    }

    private static String sanitizedStackTrace(Throwable ex) {
        StringWriter writer = new StringWriter();
        ex.printStackTrace(new PrintWriter(writer));
        String sanitized = LogSanitizer.sanitizeMessage(writer.toString());
        return sanitized.length() > 8192 ? sanitized.substring(0, 8192) + "..." : sanitized;
    }
}
