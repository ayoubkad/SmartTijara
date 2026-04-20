package com.smarttijara.security;

import java.util.Set;
import java.util.UUID;

public record AuthenticatedSeller(UUID sellerId, String subject, Set<String> roles) {
}
