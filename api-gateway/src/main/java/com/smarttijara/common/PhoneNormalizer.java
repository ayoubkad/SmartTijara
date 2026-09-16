package com.smarttijara.common;

import org.springframework.util.StringUtils;

public final class PhoneNormalizer {

    public static final String LTR_MARK = "\u200E";

    private PhoneNormalizer() {
    }

    /**
     * Canonical normalization for database storage and lookups.
     * Guaranteed to output pure digits without spaces, hyphens, or invisible characters.
     * Moroccan numbers are normalized to E.164 without plus: "212XXXXXXXXX" (12 digits).
     */
    public static String normalizeMoroccan(String phone) {
        if (!StringUtils.hasText(phone)) {
            return phone;
        }

        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.startsWith("00212")) {
            digits = "212" + digits.substring(5).replaceFirst("^0+", "");
        } else if (digits.startsWith("2120") && digits.length() == 13) {
            digits = "212" + digits.substring(4);
        } else if (digits.startsWith("212") && digits.length() == 12) {
            return digits;
        }

        if (digits.startsWith("0") && digits.length() == 10) {
            digits = "212" + digits.substring(1);
        } else if (digits.length() == 9 && (digits.startsWith("5") || digits.startsWith("6") || digits.startsWith("7"))) {
            digits = "212" + digits;
        }

        return digits;
    }

    /**
     * Formats a phone number for display/WhatsApp in Moroccan local format (e.g. 0678901234)
     * wrapped in Unicode Left-to-Right Marks (\u200E) to prevent RTL/BiDi reversal in Arabic context.
     */
    public static String toLocalMoroccanDisplay(String phone) {
        if (!StringUtils.hasText(phone)) {
            return "غير محدد";
        }

        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.startsWith("00212")) {
            digits = digits.substring(5);
        } else if (digits.startsWith("212") && digits.length() >= 11) {
            digits = digits.substring(3);
        } else if (digits.startsWith("0") && digits.length() >= 9) {
            digits = digits.substring(1);
        }

        String local = digits.isEmpty() ? phone.trim() : "0" + digits;
        return LTR_MARK + local + LTR_MARK;
    }

    /**
     * Formats an order number (#CMD-XXXXXX) wrapped in Unicode LTR marks
     * so that '#' and parentheses do not flip in RTL/BiDi Arabic WhatsApp rendering.
     */
    public static String formatOrderNumberDisplay(String orderNumber) {
        if (!StringUtils.hasText(orderNumber)) {
            return LTR_MARK + "#CMD-PENDING" + LTR_MARK;
        }
        String clean = orderNumber.trim();
        if (clean.startsWith("#")) {
            return LTR_MARK + clean + LTR_MARK;
        }
        return LTR_MARK + "#" + clean + LTR_MARK;
    }
}

