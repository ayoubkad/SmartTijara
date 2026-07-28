package com.smarttijara.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.security.RequestLoggingFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class GlobalExceptionHandlerEmailConflictTest {

    @Mock
    private ApiProblemFactory apiProblemFactory;

    @Mock
    private HttpServletRequest request;

    @Test
    @DisplayName("DataIntegrityViolationException on uk_sellers_email maps to 409 EMAIL_ALREADY_EXISTS")
    void mapsDuplicateEmailConstraintTo409Payload() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler(apiProblemFactory);
        DataIntegrityViolationException exception = new DataIntegrityViolationException(
                "duplicate key",
                new RuntimeException("duplicate key value violates unique constraint \"uk_sellers_email\"")
        );
        when(request.getAttribute(RequestLoggingFilter.REQUEST_ID_ATTRIBUTE)).thenReturn("req-1");

        ResponseEntity<?> response = handler.handleDataIntegrityViolation(exception, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isInstanceOf(EmailAlreadyExistsResponse.class);
        EmailAlreadyExistsResponse body = (EmailAlreadyExistsResponse) response.getBody();
        assertThat(body.error()).isEqualTo(EmailAlreadyExistsResponse.ERROR_CODE);
        assertThat(body.redirect()).isEqualTo(EmailAlreadyExistsResponse.LOGIN_REDIRECT);
    }

    @Test
    @DisplayName("DataIntegrityViolationException without email signature returns 500")
    void leavesUnrelatedIntegrityViolationsAsInternalError() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler(apiProblemFactory);
        DataIntegrityViolationException exception = new DataIntegrityViolationException(
                "foreign key",
                new RuntimeException("violates foreign key constraint \"fk_products_seller\"")
        );
        when(apiProblemFactory.create(
                org.mockito.ArgumentMatchers.eq(HttpStatus.INTERNAL_SERVER_ERROR),
                org.mockito.ArgumentMatchers.eq(ApiErrorCode.INTERNAL_ERROR),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(request)
        )).thenReturn(org.springframework.http.ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        ResponseEntity<?> response = handler.handleDataIntegrityViolation(exception, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    @Test
    @DisplayName("ResponseStatusException EMAIL_ALREADY_EXISTS maps to canonical 409 payload")
    void mapsResponseStatusEmailConflictTo409Payload() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler(apiProblemFactory);

        ResponseEntity<?> response = handler.handleResponseStatusException(
                new ResponseStatusException(HttpStatus.CONFLICT, EmailAlreadyExistsResponse.ERROR_CODE));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        EmailAlreadyExistsResponse body = (EmailAlreadyExistsResponse) response.getBody();
        assertThat(body.error()).isEqualTo(EmailAlreadyExistsResponse.ERROR_CODE);
        assertThat(body.redirect()).isEqualTo(EmailAlreadyExistsResponse.LOGIN_REDIRECT);
    }

    @Test
    @DisplayName("Evolution error detail is never exposed in REST problem payloads")
    void replacesDownstreamEvolutionDetailWithStablePublicMessage() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler(apiProblemFactory);
        EvolutionApiException exception = new EvolutionApiException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "upstream response contains apikey=do-not-disclose"
        );
        when(request.getRequestURI()).thenReturn("/api/webhook/notify-seller");
        when(apiProblemFactory.create(
                eq(HttpStatus.INTERNAL_SERVER_ERROR),
                eq(ApiErrorCode.INTERNAL_ERROR),
                anyString(),
                eq(request)
        )).thenReturn(org.springframework.http.ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        ResponseEntity<?> response = handler.handleException(exception, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        verify(apiProblemFactory).create(
                eq(HttpStatus.INTERNAL_SERVER_ERROR),
                eq(ApiErrorCode.INTERNAL_ERROR),
                eq("The WhatsApp service is temporarily unavailable."),
                eq(request)
        );
    }
}
