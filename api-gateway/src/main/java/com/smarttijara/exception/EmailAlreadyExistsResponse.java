package com.smarttijara.exception;

/**
 * Canonical 409 payload when registration targets an email that is already registered.
 */
public record EmailAlreadyExistsResponse(String error, String redirect) {

    public static final String ERROR_CODE = "EMAIL_ALREADY_EXISTS";
    public static final String LOGIN_REDIRECT = "/auth/login";

    public static EmailAlreadyExistsResponse duplicateEmail() {
        return new EmailAlreadyExistsResponse(ERROR_CODE, LOGIN_REDIRECT);
    }
}
