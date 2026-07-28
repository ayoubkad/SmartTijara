package com.smarttijara.common;

public final class LogSanitizer {

    private LogSanitizer() {
        // Private constructor to prevent instantiation of utility class
    }

    /**
     * Sanitizes a string input by replacing carriage return (\r) and line feed (\n)
     * characters with a space, preventing log injection vulnerabilities.
     *
     * @param input the input string to sanitize
     * @return the sanitized string, or null if the input is null
     */
    public static String sanitize(String input) {
        if (input == null) {
            return null;
        }
        return input.replace('\r', ' ').replace('\n', ' ');
    }

    /**
     * Preserves only the final four characters of a phone-like identifier for
     * operational correlation. Do not log customer or seller phone numbers in
     * full: application logs routinely outlive the transactional data store.
     */
    public static String maskPhone(String phone) {
        if (phone == null) {
            return null;
        }
        String normalized = sanitize(phone);
        int visibleStart = Math.max(0, normalized.length() - 4);
        return "****" + normalized.substring(visibleStart);
    }
}
