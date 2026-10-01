package com.smarttijara.auth;

import com.smarttijara.common.PhoneNormalizer;
import org.springframework.util.StringUtils;

/**
 * Utility for normalizing and validating Moroccan and international phone numbers.
 * Ensures consistent format for WhatsApp API and internal notifications.
 */
public final class PhoneNumberUtils {

    private PhoneNumberUtils() {}

    /**
     * Normalizes a phone number to international format without the '+' sign.
     * Example: '0658957078' -> '212658957078'
     * Example: '+212 6 58 95 70 78' -> '212658957078'
     */
    public static String normalize(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }

        return PhoneNormalizer.normalizeMoroccan(raw);
    }

    public static boolean isValid(String normalized) {
        if (normalized == null) return false;
        // Simple heuristic: length between 10 and 15 digits
        return normalized.length() >= 10 && normalized.length() <= 15
                && normalized.chars().allMatch(character -> character >= '0' && character <= '9');
    }
}
