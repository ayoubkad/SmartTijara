package com.smarttijara.auth;

import com.smarttijara.exception.EvolutionApiException;
import org.springframework.http.HttpStatusCode;

/** Marks transient upstream HTTP failures as safe to retry. */
final class RetryableEvolutionApiException extends EvolutionApiException {

    RetryableEvolutionApiException(HttpStatusCode status, String detail) {
        super(status, detail);
    }
}
