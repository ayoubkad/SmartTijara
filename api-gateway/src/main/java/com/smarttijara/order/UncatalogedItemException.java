package com.smarttijara.order;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
public class UncatalogedItemException extends OrderServiceException {

    public UncatalogedItemException(String message) {
        super(OrderDTOs.OrderErrorCode.UNCATALOGED_ITEM, message);
    }

    public UncatalogedItemException(String message, String failedProductName) {
        super(OrderDTOs.OrderErrorCode.UNCATALOGED_ITEM, message, failedProductName, null);
    }
}
