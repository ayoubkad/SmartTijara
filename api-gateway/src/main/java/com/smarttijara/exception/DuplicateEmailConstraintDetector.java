package com.smarttijara.exception;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.util.StringUtils;

final class DuplicateEmailConstraintDetector {

    private static final String[] EMAIL_UNIQUE_SIGNATURES = {
            "uk_sellers_email",
            "sellers_email_key"
    };

    private DuplicateEmailConstraintDetector() {
    }

    static boolean isDuplicateEmailViolation(DataIntegrityViolationException exception) {
        String message = rootCauseMessage(exception);
        if (!StringUtils.hasText(message)) {
            return false;
        }
        String lower = message.toLowerCase();
        for (String signature : EMAIL_UNIQUE_SIGNATURES) {
            if (lower.contains(signature)) {
                return true;
            }
        }
        return false;
    }

    private static String rootCauseMessage(DataIntegrityViolationException exception) {
        Throwable root = exception.getRootCause();
        return root != null ? root.getMessage() : exception.getMessage();
    }
}
