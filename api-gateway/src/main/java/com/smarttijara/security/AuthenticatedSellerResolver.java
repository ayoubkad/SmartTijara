package com.smarttijara.security;

import java.util.Optional;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Utility to extract the {@link AuthenticatedSeller} from the current security context.
 */
public final class AuthenticatedSellerResolver {

    private AuthenticatedSellerResolver() {
    }

    public static Optional<AuthenticatedSeller> currentSeller() {
        return from(SecurityContextHolder.getContext().getAuthentication());
    }

    public static Optional<AuthenticatedSeller> from(Authentication authentication) {
        if (authentication != null
                && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof AuthenticatedSeller seller) {
            return Optional.of(seller);
        }
        return Optional.empty();
    }
}
