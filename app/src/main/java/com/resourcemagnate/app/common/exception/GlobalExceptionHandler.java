package com.resourcemagnate.app.common.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log =
            LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex) {

        String message = ex.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(error -> error.getField() + ": "
                        + error.getDefaultMessage())
                .distinct()
                .collect(Collectors.joining("; "));

        if (message.isBlank()) {
            message = "Ошибка валидации входных данных";
        }

        return ResponseEntity
                .badRequest()
                .body(ApiError.of("VALIDATION_ERROR", message));
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiError> handleBusiness(
            BusinessException ex,
            HttpServletRequest request) {

        log.warn("Business error at {}: {}",
                request.getRequestURI(), ex.getMessage());

        HttpStatus status = switch (ex.getErrorCode()) {
            case "UNAUTHORIZED", "INVALID_CREDENTIALS", "INVALID_REFRESH_TOKEN", "REFRESH_TOKEN_EXPIRED",
                    "REFRESH_TOKEN_REUSED" ->
                    HttpStatus.UNAUTHORIZED;
            case "FORBIDDEN" ->
                    HttpStatus.FORBIDDEN;
            case "USER_NOT_FOUND", "PROGRESS_NOT_FOUND", "PRODUCT_NOT_FOUND",
                    "MACHINE_NOT_OWNED", "TOOL_NOT_OWNED", "CHALLENGE_NOT_FOUND",
                    "INVITATION_NOT_FOUND", "CITY_BUILDING_NOT_FOUND" ->
                    HttpStatus.NOT_FOUND;
            case "RATE_LIMIT_EXCEEDED" ->
                    HttpStatus.TOO_MANY_REQUESTS;
            case "INVALID_BATCH_SIZE" ->
                    HttpStatus.BAD_REQUEST;
            case "INSUFFICIENT_FUNDS", "PRODUCT_ALREADY_OWNED",
                    "IDEMPOTENCY_KEY_REUSED", "DUPLICATE_PURCHASE",
                    "MACHINE_ALREADY_INSTALLED", "MACHINE_NOT_INSTALLED",
                    "CHALLENGE_ALREADY_CLAIMED", "CHALLENGE_NOT_AVAILABLE",
                    "CHALLENGE_NOT_COMPLETED", "PURCHASE_IN_PROGRESS",
                    "DAILY_REWARD_ALREADY_CLAIMED", "INVITATION_ALREADY_SENT",
                    "INVITATION_ALREADY_RECEIVED", "ALREADY_FRIENDS", "FRIEND_BLOCKED",
                    "CONCURRENT_MODIFICATION", "CITY_BUILDING_LOCKED",
                    "CITY_BUILDING_ALREADY_BUILT", "CITY_BUILD_IN_PROGRESS" ->
                    HttpStatus.CONFLICT;
            default -> HttpStatus.BAD_REQUEST;
        };

        return ResponseEntity
                .status(status)
                .body(ApiError.of(ex.getErrorCode(), ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return ResponseEntity.badRequest().body(ApiError.of(
                "VALIDATION_ERROR", "Invalid value for " + ex.getName()));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ApiError> handleOptimisticLock(
            OptimisticLockingFailureException ex,
            HttpServletRequest request) {
        log.warn("Concurrent modification at {}", request.getRequestURI());
        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(ApiError.of(
                        "CONCURRENT_MODIFICATION",
                        "Player balance was changed concurrently; retry the request"
                ));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(
            Exception ex,
            HttpServletRequest request) {

        log.error("Unexpected error at {}", request.getRequestURI(), ex);

        return ResponseEntity
                .status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiError.of(
                        "INTERNAL_SERVER_ERROR",
                        "Внутренняя ошибка сервера"
                ));
    }
}
