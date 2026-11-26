package com.smarttijara.product;

import org.springframework.http.HttpStatus;

/** Expected import failures carry safe, merchant-readable details without CSV content. */
public class ProductCsvImportException extends RuntimeException {

    private final HttpStatus status;
    private final ProductCsvImportDTOs.ImportResponse response;

    public ProductCsvImportException(HttpStatus status, ProductCsvImportDTOs.ImportResponse response) {
        super(response.code());
        this.status = status;
        this.response = response;
    }

    public HttpStatus status() {
        return status;
    }

    public ProductCsvImportDTOs.ImportResponse response() {
        return response;
    }
}
