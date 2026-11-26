package com.smarttijara.exception;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class GlobalExceptionHandlerMediaTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(null);

    @Test
    void productMediaRejectionIncludesMessageAndDetail() {
        var response = handler.handleResponseStatusException(
                new ResponseStatusException(HttpStatus.BAD_REQUEST, "MEDIA_DURATION_INVALID"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isEqualTo(Map.of(
                "message", "Video duration must be greater than 0 and at most 25 seconds.",
                "detail", "Video duration must be greater than 0 and at most 25 seconds.",
                "code", "MEDIA_DURATION_INVALID"));
    }
}
