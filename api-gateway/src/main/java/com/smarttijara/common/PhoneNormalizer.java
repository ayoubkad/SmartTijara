package com.smarttijara.common;

import org.springframework.util.StringUtils;

public final class PhoneNormalizer {

    private PhoneNormalizer() {
    }

    public static String normalizeMoroccan(String phone) {
        if (!StringUtils.hasText(phone)) {
            return phone;
        }

        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.startsWith("0") && digits.length() >= 9) {
            digits = "212" + digits.substring(1);
        } else if (digits.length() == 9 && (digits.startsWith("6") || digits.startsWith("7"))) {
            digits = "212" + digits;
        }

        return digits;
    }
}
