package com.smarttijara.ai;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.springframework.retry.ExhaustedRetryException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

/** Diagnostics contain only types/statuses: never exception messages or upstream bodies. */
public final class AiFailureDiagnostics {
    private AiFailureDiagnostics() { }

    public record Failure(String kind, int httpStatus, String errorType, String rootErrorType,
                          boolean retryExhausted) {
        public String safeSummary() {
            return "failure_kind=" + kind + " http_status=" + httpStatus + " error_type=" + errorType
                    + " root_error_type=" + rootErrorType + " retry_exhausted=" + retryExhausted;
        }
    }

    public static Failure describe(Throwable failure) {
        int status = 0;
        boolean exhausted = false;
        boolean transport = false;
        boolean timeout = false;
        boolean connection = false;
        boolean circuitOpen = false;
        String rootType = "None";
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = failure; current != null && visited.size() < 20 && visited.add(current);
             current = current.getCause()) {
            rootType = current.getClass().getSimpleName();
            exhausted |= current instanceof ExhaustedRetryException;
            circuitOpen |= current instanceof CallNotPermittedException;
            transport |= current instanceof ResourceAccessException;
            timeout |= current instanceof HttpTimeoutException || current instanceof SocketTimeoutException;
            connection |= current instanceof ConnectException || current instanceof UnknownHostException;
            if (current instanceof RestClientResponseException response) status = response.getStatusCode().value();
            if (current instanceof AiServiceException service && service.status() != null) status = service.status().value();
        }
        String kind = circuitOpen ? "circuit_open" : timeout ? "timeout" : connection ? "connection"
                : status >= 500 ? "http_5xx" : status >= 400 ? "http_4xx" : transport ? "transport"
                : exhausted ? "retry_exhausted" : "unexpected";
        return new Failure(kind, status, failure == null ? "None" : failure.getClass().getSimpleName(), rootType, exhausted);
    }
}
