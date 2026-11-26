package com.smarttijara.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseCookie;

/** Shared SmartTijara cookie contract for password and external identity authentication. */
public final class AuthCookies {
    public static final String JWT_COOKIE = "jwt";

    private AuthCookies() { }

    public static ResponseCookie issue(String token, HttpServletRequest request) {
        return issue(token, request, true);
    }

    public static ResponseCookie issue(String token, HttpServletRequest request, boolean secureCookies) {
        return cookie(token, request, secureCookies).maxAge(12 * 60 * 60).build();
    }

    public static ResponseCookie clear(HttpServletRequest request) {
        return clear(request, true);
    }

    public static ResponseCookie clear(HttpServletRequest request, boolean secureCookies) {
        return cookie("", request, secureCookies).maxAge(0).build();
    }

    private static ResponseCookie.ResponseCookieBuilder cookie(String value, HttpServletRequest request,
            boolean secureCookies) {
        // Default to Secure even when TLS terminates at the trusted reverse proxy.
        // Plain HTTP local development must explicitly opt out.
        return ResponseCookie.from(JWT_COOKIE, value).httpOnly(true).secure(secureCookies || request.isSecure())
                .path("/").sameSite("Lax");
    }
}
