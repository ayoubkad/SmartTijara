package com.smarttijara.config;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** Refuse a production process that would issue authentication cookies without Secure. */
@Component
public final class AuthCookieSecurityValidator {
    public AuthCookieSecurityValidator(Environment environment) {
        if (environment.acceptsProfiles(Profiles.of("prod", "production"))
                && !environment.getProperty("smarttijara.security.auth-cookie-secure", Boolean.class, true)) {
            throw new IllegalStateException("Secure authentication cookies are required in production.");
        }
    }
}
