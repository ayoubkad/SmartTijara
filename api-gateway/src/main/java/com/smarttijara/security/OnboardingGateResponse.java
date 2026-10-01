package com.smarttijara.security;

/**
 * JSON body returned when an authenticated seller attempts to access
 * protected resources before completing WhatsApp onboarding.
 */
public record OnboardingGateResponse(String error, String redirect) {

    public static final String ERROR_CODE = "ONBOARDING_REQUIRED";
    public static final String DEFAULT_REDIRECT = "/auth/onboarding";

    public static OnboardingGateResponse required() {
        return new OnboardingGateResponse(ERROR_CODE, DEFAULT_REDIRECT);
    }

    public static OnboardingGateResponse phoneRequired() {
        return new OnboardingGateResponse("PHONE_COMPLETION_REQUIRED", "/auth/phone");
    }
}
