package com.smarttijara.exception;

import com.smarttijara.security.RequestLoggingFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

/** Preserve the public status/code contract ahead of Boot's order-zero Problem Details advice. */
@RestControllerAdvice
@Order(-1)
@RequiredArgsConstructor
@Slf4j
public class ResponseStatusExceptionAdvice {
    private final GlobalExceptionHandler globalExceptionHandler;

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<?> handleResponseStatusException(ResponseStatusException exception, HttpServletRequest request) {
        ResponseEntity<?> response = globalExceptionHandler.handleResponseStatusException(exception);
        // Only the delegate's allowlisted code is observable; arbitrary reasons and request fields stay private.
        if (response.getStatusCode().isError() && response.getBody() instanceof Map<?, ?> body
                && body.get("code") instanceof String code) {
            log.info("event=GATEWAY_BUSINESS_REJECTION request_id={} status={} reason={}",
                    RequestLoggingFilter.getRequestId(request), response.getStatusCode().value(), code);
        }
        return response;
    }
}
