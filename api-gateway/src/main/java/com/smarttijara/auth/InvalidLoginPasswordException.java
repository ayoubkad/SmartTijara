package com.smarttijara.auth;

public class InvalidLoginPasswordException extends RuntimeException {

    public InvalidLoginPasswordException() {
        super("Le mot de passe que vous avez entré est incorrect.");
    }
}
