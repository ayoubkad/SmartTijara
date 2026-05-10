package com.smarttijara.common;

import org.springframework.util.StringUtils;

public final class PhoneNormalizer {

    private PhoneNormalizer() {
    }

    public static String normalizeMoroccan(String phone) {
        if (!StringUtils.hasText(phone)) {
            return phone;
        }

        String normalized = phone.strip();

        if (normalized.startsWith("+")) {
            normalized = normalized.substring(1);
        }

        if (normalized.startsWith("0")) {
            normalized = "212" + normalized.substring(1);
        }

        return normalized;
    }
}
