package com.smarttijara.order;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
public class DiscountNotAllowedException extends RuntimeException {
    public DiscountNotAllowedException(String message) {
        super(message);
    }
}
