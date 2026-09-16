package com.smarttijara.order;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.CONFLICT)
public class OrderServiceException extends RuntimeException {

    private final OrderDTOs.OrderErrorCode errorCode;
    private final String failedProductName;
    private final Integer availableStock;

    public OrderServiceException(OrderDTOs.OrderErrorCode errorCode, String message) {
        this(errorCode, message, null, null);
    }

    public OrderServiceException(OrderDTOs.OrderErrorCode errorCode, String message, String failedProductName, Integer availableStock) {
        super(message);
        this.errorCode = errorCode;
        this.failedProductName = failedProductName;
        this.availableStock = availableStock;
    }

    public OrderDTOs.OrderErrorCode getErrorCode() {
        return errorCode;
    }

    public String getFailedProductName() {
        return failedProductName;
    }

    public Integer getAvailableStock() {
        return availableStock;
    }
}
