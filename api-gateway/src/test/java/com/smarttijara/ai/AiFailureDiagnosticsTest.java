package com.smarttijara.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.retry.ExhaustedRetryException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

class AiFailureDiagnosticsTest {
    @Test
    void retryWrapperStillExposesConnectionCauseWithoutItsMessage() {
        var cause = new ExhaustedRetryException("private synthetic wrapper message",
                new ResourceAccessException("private synthetic URL", new ConnectException("private endpoint")));
        var result = AiFailureDiagnostics.describe(cause);
        assertThat(result.kind()).isEqualTo("connection");
        assertThat(result.retryExhausted()).isTrue();
        assertThat(result.rootErrorType()).isEqualTo("ConnectException");
        assertThat(result.safeSummary()).doesNotContain("private", "URL", "endpoint");
    }

    @Test
    void timeoutAndHttpFailureHaveDifferentSafeDiagnostics() {
        assertThat(AiFailureDiagnostics.describe(new ResourceAccessException("private timeout",
                new HttpTimeoutException("private request"))).kind()).isEqualTo("timeout");
        var result = AiFailureDiagnostics.describe(new ExhaustedRetryException("private retry",
                new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE, "private body")));
        assertThat(result.kind()).isEqualTo("http_5xx");
        assertThat(result.httpStatus()).isEqualTo(503);
        assertThat(result.safeSummary()).doesNotContain("private", "body");
    }

    @Test
    void validationFailureIsExplicitlyDistinctFromTransportFailure() {
        var result = AiFailureDiagnostics.describe(new AiServiceException(HttpStatus.UNPROCESSABLE_ENTITY,
                "private synthetic validation body"));
        assertThat(result.kind()).isEqualTo("http_4xx");
        assertThat(result.httpStatus()).isEqualTo(422);
        assertThat(result.retryExhausted()).isFalse();
        assertThat(result.safeSummary()).doesNotContain("private", "validation body");
    }
}
