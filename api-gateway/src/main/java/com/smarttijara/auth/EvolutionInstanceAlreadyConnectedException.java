package com.smarttijara.auth;

import com.smarttijara.exception.EvolutionApiException;
import org.springframework.http.HttpStatus;

public class EvolutionInstanceAlreadyConnectedException extends EvolutionApiException {

    public EvolutionInstanceAlreadyConnectedException(String instanceName) {
        super(HttpStatus.CONFLICT, "WhatsApp instance is already connected: " + instanceName);
    }
}
