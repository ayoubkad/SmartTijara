package com.smarttijara.exception;

import com.smarttijara.auth.InvalidLoginPasswordException;
import com.smarttijara.auth.RegistrationFailedException;
import com.smarttijara.auth.SellerAlreadyExistsException;
import com.smarttijara.auth.UnknownLoginAccountException;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.security.RequestLoggingFilter;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ApiProblemFactory apiProblemFactory;

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidationException(MethodArgumentNotValidException exception,
                                                                   HttpServletRequest request) {
        return ResponseEntity.badRequest().body(apiProblemFactory.validation(exception, request));
    }

    @ExceptionHandler({BadCredentialsException.class, UsernameNotFoundException.class})
    public ResponseEntity<Map<String, Object>> handleAuthenticationException(Exception ex) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "status", 401,
                "error", "UNAUTHORIZED",
                "message", "Invalid email or password."
        ));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<?> handleDataIntegrityViolation(DataIntegrityViolationException exception,
                                                          HttpServletRequest request) {
        if (DuplicateEmailConstraintDetector.isDuplicateEmailViolation(exception)) {
            log.warn(
                    "Database unique constraint triggered for existing email during concurrent registration race condition requestId={}",
                    RequestLoggingFilter.getRequestId(request));
            return ResponseEntity.status(HttpStatus.CONFLICT).body(EmailAlreadyExistsResponse.duplicateEmail());
        }
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(apiProblemFactory.create(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        ApiErrorCode.INTERNAL_ERROR,
                        "Internal server error.",
                        request));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<?> handleResponseStatusException(ResponseStatusException exception) {
        if (HttpStatus.CONFLICT.equals(exception.getStatusCode())
                && EmailAlreadyExistsResponse.ERROR_CODE.equals(exception.getReason())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(EmailAlreadyExistsResponse.duplicateEmail());
        }
        return ResponseEntity.status(exception.getStatusCode()).build();
    }

    @ExceptionHandler(SellerAlreadyExistsException.class)
    public ResponseEntity<EmailAlreadyExistsResponse> handleSellerAlreadyExists() {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(EmailAlreadyExistsResponse.duplicateEmail());
    }

    @ExceptionHandler(com.smarttijara.order.OrderServiceException.class)
    public ResponseEntity<com.smarttijara.order.OrderDTOs.OrderErrorResponse> handleOrderServiceException(com.smarttijara.order.OrderServiceException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new com.smarttijara.order.OrderDTOs.OrderErrorResponse(
                exception.getErrorCode(),
                exception.getMessage(),
                exception.getFailedProductName(),
                exception.getAvailableStock()
        ));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> handleException(Exception exception, HttpServletRequest request) {
        String uri = request.getRequestURI();
        String acceptHeader = request.getHeader("Accept");
        if ((uri != null && uri.contains("/actuator/prometheus"))
                || (acceptHeader != null && (acceptHeader.contains("openmetrics-text") || acceptHeader.contains("text/plain")))) {
            log.error("Unhandled gateway error for text/prometheus endpoint requestId={} errorType={}",
                    RequestLoggingFilter.getRequestId(request), exception.getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .contentType(org.springframework.http.MediaType.TEXT_PLAIN)
                    .body("Internal server error.");
        }

        ErrorMapping mapping = mapException(exception);

        if (mapping.logLevel() == LogLevel.ERROR) {
            if (exception instanceof EvolutionApiException evolutionException) {
                log.error("Evolution downstream request failed requestId={} status={} errorType={}",
                        RequestLoggingFilter.getRequestId(request),
                        evolutionException.status(),
                        exception.getClass().getSimpleName());
            } else {
                log.error("Unhandled gateway error requestId={} errorType={}",
                        RequestLoggingFilter.getRequestId(request), exception.getClass().getSimpleName());
            }
        } else if (mapping.logLevel() == LogLevel.WARN) {
            log.warn("Client error requestId={}: {}", RequestLoggingFilter.getRequestId(request), LogSanitizer.sanitize(mapping.detail()));
        }

        return ResponseEntity.status(mapping.status())
                .body(apiProblemFactory.create(mapping.status(), mapping.code(), mapping.detail(), request));
    }

    private static ErrorMapping mapException(Exception exception) {
        if (exception instanceof AccessDeniedException) {
            return new ErrorMapping(
                    HttpStatus.FORBIDDEN,
                    ApiErrorCode.ACCESS_DENIED,
                    "You are not allowed to access this resource.",
                    LogLevel.WARN
            );
        } else if (exception instanceof UnknownLoginAccountException unknownAccount) {
            return new ErrorMapping(
                    HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_ACCOUNT_NOT_FOUND,
                    unknownAccount.getMessage(),
                    LogLevel.WARN
            );
        } else if (exception instanceof InvalidLoginPasswordException wrongPassword) {
            return new ErrorMapping(
                    HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_WRONG_PASSWORD,
                    wrongPassword.getMessage(),
                    LogLevel.WARN
            );
        } else if (exception instanceof BadCredentialsException) {
            return new ErrorMapping(
                    HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_BAD_CREDENTIALS,
                    "Invalid email or password.",
                    LogLevel.WARN
            );
        } else if (exception instanceof RegistrationFailedException registrationFailedException) {
            return new ErrorMapping(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    ApiErrorCode.AUTH_REGISTRATION_FAILED,
                    registrationFailedException.getMessage(),
                    LogLevel.ERROR
            );
        } else if (exception instanceof IllegalArgumentException iae) {
            if (iae.getMessage() != null && !iae.getMessage().isBlank()) {
                return new ErrorMapping(
                        HttpStatus.BAD_REQUEST,
                        ApiErrorCode.VALIDATION_ERROR,
                        iae.getMessage(),
                        LogLevel.WARN
                );
            }
            return new ErrorMapping(
                    HttpStatus.BAD_REQUEST,
                    ApiErrorCode.VALIDATION_ERROR,
                    "Invalid request.",
                    LogLevel.WARN
            );
        } else if (exception instanceof EvolutionApiException evolutionException) {
            HttpStatus status = HttpStatus.resolve(evolutionException.status().value());
            if (status == null) {
                status = HttpStatus.INTERNAL_SERVER_ERROR;
            }
            return new ErrorMapping(
                    status,
                    ApiErrorCode.INTERNAL_ERROR,
                    safeEvolutionDetail(status),
                    LogLevel.ERROR
            );
        } else {
            return new ErrorMapping(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    ApiErrorCode.INTERNAL_ERROR,
                    "Internal server error.",
                    LogLevel.ERROR
            );
        }
    }

    private static String safeEvolutionDetail(HttpStatus status) {
        return switch (status) {
            case BAD_REQUEST -> "The WhatsApp request could not be completed.";
            case NOT_FOUND -> "The WhatsApp session is not available.";
            case TOO_MANY_REQUESTS -> "The WhatsApp service is busy. Please retry shortly.";
            default -> "The WhatsApp service is temporarily unavailable.";
        };
    }

    private record ErrorMapping(HttpStatus status, ApiErrorCode code, String detail, LogLevel logLevel) {
    }

    private enum LogLevel {
        WARN, ERROR
    }
}
