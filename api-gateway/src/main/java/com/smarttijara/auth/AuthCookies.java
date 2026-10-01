package com.smarttijara.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseCookie;

/** Shared SmartTijara cookie contract for password and external identity authentication. */
public final class AuthCookies {
    public static final String JWT_COOKIE = "jwt";

    private AuthCookies() { }

    public static ResponseCookie issue(String token, HttpServletRequest request) {
        return cookie(token, request).maxAge(12 * 60 * 60).build();
    }

    public static ResponseCookie clear(HttpServletRequest request) {
        return cookie("", request).maxAge(0).build();
    }

    private static ResponseCookie.ResponseCookieBuilder cookie(String value, HttpServletRequest request) {
        return ResponseCookie.from(JWT_COOKIE, value).httpOnly(true).secure(request.isSecure())
                .path("/").sameSite("Lax");
    }
}
