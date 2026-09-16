package com.smarttijara.order;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.CONFLICT)
public class InsufficientStockException extends OrderServiceException {

    public InsufficientStockException(String message) {
        super(OrderDTOs.OrderErrorCode.INSUFFICIENT_STOCK, message);
    }

    public InsufficientStockException(String message, String failedProductName, Integer availableStock) {
        super(OrderDTOs.OrderErrorCode.INSUFFICIENT_STOCK, message, failedProductName, availableStock);
    }
}
