package com.smarttijara.common;

import java.util.regex.Pattern;

/** Removes operational order references only from text that is about to reach a customer. */
public final class CustomerMessageSanitizer {

    private static final String BIDI = "[\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]*";
    private static final String ORDER_REFERENCE = BIDI
            + "(?:[#№][ \\t]*|n[°º][ \\t]*)?CMD-(?:[0-9]+|PENDING)"
            + BIDI;
    private static final Pattern TECHNICAL_ORDER_REFERENCE = Pattern.compile(
            "(?<![\\p{L}\\p{N}_-])" + BIDI + "(?:\\([ \\t]*" + ORDER_REFERENCE + "[ \\t]*\\)"
                    + "|\\[[ \\t]*" + ORDER_REFERENCE + "[ \\t]*\\]"
                    + "|\\{[ \\t]*" + ORDER_REFERENCE + "[ \\t]*\\}"
                    + "|([*_`~]{1,2})" + ORDER_REFERENCE + "\\1"
                    + "|" + ORDER_REFERENCE + ")" + BIDI + "(?![\\p{L}\\p{N}_-])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern HORIZONTAL_SPACES = Pattern.compile("[ \\t]{2,}");
    private static final Pattern SPACE_BEFORE_PUNCTUATION = Pattern.compile("[ \\t]+([,.،؛؟])");

    private CustomerMessageSanitizer() {
    }

    public static String forCustomer(String text) {
        if (text == null || !TECHNICAL_ORDER_REFERENCE.matcher(text).find()) {
            return text;
        }
        String clean = TECHNICAL_ORDER_REFERENCE.matcher(text).replaceAll("");
        clean = HORIZONTAL_SPACES.matcher(clean).replaceAll(" ");
        clean = SPACE_BEFORE_PUNCTUATION.matcher(clean).replaceAll("$1");
        clean = clean.replaceAll("(?m)^[ \\t]+|[ \\t]+$", "").strip();
        if (clean.isEmpty() || clean.matches("[\\p{P}\\p{Z}\\s]*")) {
            // A reference alone says nothing about whether an order action succeeded.
            return "واش نقدر نعاونك بشي تفاصيل على الطلبية ديالك؟";
        }
        return clean;
    }
}
