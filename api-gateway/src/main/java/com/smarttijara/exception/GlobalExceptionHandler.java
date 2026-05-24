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
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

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

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleException(Exception exception, HttpServletRequest request) {
        ErrorMapping mapping = mapException(exception);

        if (mapping.logLevel() == LogLevel.ERROR) {
            log.error("Unhandled gateway error requestId={}", RequestLoggingFilter.getRequestId(request), exception);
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
        } else if (exception instanceof SellerAlreadyExistsException existsException) {
            return new ErrorMapping(
                    HttpStatus.CONFLICT,
                    ApiErrorCode.AUTH_SELLER_EXISTS,
                    existsException.getMessage(),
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
                    evolutionException.getMessage(),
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

    private record ErrorMapping(HttpStatus status, ApiErrorCode code, String detail, LogLevel logLevel) {
    }

    private enum LogLevel {
        WARN, ERROR
    }
}
