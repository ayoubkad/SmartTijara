package com.smarttijara.exception;

import com.smarttijara.security.RequestLoggingFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;

@Component
public class ApiProblemFactory {

    private final Clock clock;

    public ApiProblemFactory(Clock clock) {
        this.clock = clock;
    }

    public ProblemDetail create(HttpStatus status,
                                ApiErrorCode code,
                                String detail,
                                HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("code", code.name());
        problem.setProperty("timestamp", Instant.now(clock));
        problem.setProperty("path", request.getRequestURI());
        problem.setProperty("requestId", RequestLoggingFilter.getRequestId(request));
        return problem;
    }

    public ProblemDetail validation(MethodArgumentNotValidException exception, HttpServletRequest request) {
        ProblemDetail problem = create(
                HttpStatus.BAD_REQUEST,
                ApiErrorCode.VALIDATION_ERROR,
                "Validation failed.",
                request
        );
        problem.setProperty("violations", fieldErrors(exception));
        return problem;
    }

    private List<Map<String, String>> fieldErrors(MethodArgumentNotValidException exception) {
        return exception.getBindingResult().getFieldErrors().stream()
                .map(this::toViolation)
                .toList();
    }

    private Map<String, String> toViolation(FieldError error) {
        return Map.of(
                "field", error.getField(),
                "message", error.getDefaultMessage() == null ? "Invalid value." : error.getDefaultMessage()
        );
    }
}
