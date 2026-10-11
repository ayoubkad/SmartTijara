package com.smarttijara.exception;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class GlobalExceptionHandlerInstagramTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(null);

    @Test void safeReplyErrorsProvideOnlyThePublicCode() {
        var window = handler.handleResponseStatusException(new ResponseStatusException(HttpStatus.CONFLICT, "INSTAGRAM_REPLY_WINDOW_CLOSED"));
        assertThat(window.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(window.getBody()).isEqualTo(Map.of("code", "INSTAGRAM_REPLY_WINDOW_CLOSED"));
        var length = handler.handleResponseStatusException(new ResponseStatusException(HttpStatus.BAD_REQUEST, "INSTAGRAM_MESSAGE_TOO_LONG"));
        assertThat(length.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(length.getBody()).isEqualTo(Map.of("code", "INSTAGRAM_MESSAGE_TOO_LONG"));
    }

    @Test void arbitraryProviderReasonsRemainPrivate() {
        var response = handler.handleResponseStatusException(new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "INSTAGRAM_UNTRUSTED access_token=synthetic-secret"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody()).isNull();
    }

    @Test void checkoutRejectionsExposeOnlyTheirFixedBusinessCode() {
        var unsupported = handler.handleResponseStatusException(new ResponseStatusException(
                HttpStatus.CONFLICT, "INSTAGRAM_AI_ORDER_UNSUPPORTED"));
        assertThat(unsupported.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(unsupported.getBody()).isEqualTo(Map.of("code", "INSTAGRAM_AI_ORDER_UNSUPPORTED"));
        var phone = handler.handleResponseStatusException(new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "INSTAGRAM_CHECKOUT_PHONE_REQUIRED"));
        assertThat(phone.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(phone.getBody()).isEqualTo(Map.of("code", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED"));
    }
}
