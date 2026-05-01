package com.smarttijara.auth;

public class UnknownLoginAccountException extends RuntimeException {

    public UnknownLoginAccountException() {
        super("Ce compte n'existe pas.");
    }
}
