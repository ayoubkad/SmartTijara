package com.smarttijara.auth;

public class SellerAlreadyExistsException extends RuntimeException {

    public SellerAlreadyExistsException(String email) {
        super("Seller with email '%s' already exists.".formatted(email));
    }
}
