package com.smarttijara.ai;

import org.springframework.http.HttpStatusCode;

public class AiServiceException extends RuntimeException {

    private final HttpStatusCode status;

    public AiServiceException(HttpStatusCode status, String detailMessage) {
        super(detailMessage);
        this.status = status;
    }

    public HttpStatusCode status() {
        return status;
    }
}
