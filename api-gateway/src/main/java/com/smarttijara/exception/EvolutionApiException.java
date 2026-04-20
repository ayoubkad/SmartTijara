package com.smarttijara.exception;

import org.springframework.http.HttpStatusCode;

public class EvolutionApiException extends RuntimeException {

    private final HttpStatusCode status;
    private final String detail;

    public EvolutionApiException(HttpStatusCode status, String detail) {
        super(detail);
        this.status = status;
        this.detail = detail;
    }

    public HttpStatusCode status() {
        return status;
    }

    public String detail() {
        return detail;
    }
}
