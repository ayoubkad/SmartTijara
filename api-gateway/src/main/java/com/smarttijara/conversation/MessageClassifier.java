package com.smarttijara.conversation;

import java.util.List;
import java.util.Set;
import org.springframework.util.StringUtils;

public final class MessageClassifier {

    public static final String REQUIRES_ATTENTION = "REQUIRES_ATTENTION";
    public static final String HOT_LEAD = "HOT_LEAD";
    public static final String AI_HANDLING = "AI_HANDLING";
    public static final String HUMAN_TAKEN = "HUMAN_TAKEN";
    public static final String RESOLVED = "RESOLVED";
    public static final String ALL = "ALL";

    private static final List<String> ESCALATION_KEYWORDS = List.of(
            "بغيت نهضر", "عيطو ليا", "مشكل", "غلط", "ما خدمتش", "إرجاع",
            "مول محال", "مول المحل", "بغيت نهضر مع شي حد", "عطني الإدارة"
    );

    private static final List<String> HOT_LEAD_KEYWORDS = List.of(
            "شحال", "الثمن", "التوصيل", "كيفاش ندفع", "واش كاين", "بغيت نشري"
    );

    private static final Set<String> STATUSES = Set.of(
            REQUIRES_ATTENTION,
            HOT_LEAD,
            AI_HANDLING,
            HUMAN_TAKEN,
            RESOLVED
    );

    private MessageClassifier() {
    }

    public static String classify(String message) {
        if (!StringUtils.hasText(message)) {
            return AI_HANDLING;
        }

        String normalized = message.trim();
        if (ESCALATION_KEYWORDS.stream().anyMatch(normalized::contains)) {
            return REQUIRES_ATTENTION;
        }
        if (HOT_LEAD_KEYWORDS.stream().anyMatch(normalized::contains)) {
            return HOT_LEAD;
        }
        return AI_HANDLING;
    }

    public static int priorityDelta(String status) {
        return switch (normalizeStatus(status)) {
            case REQUIRES_ATTENTION -> 50;
            case HOT_LEAD -> 20;
            default -> 0;
        };
    }

    public static String normalizeStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return AI_HANDLING;
        }

        String normalized = status.trim().toUpperCase();
        if (!STATUSES.contains(normalized)) {
            throw new IllegalArgumentException("Unknown conversation status: " + status);
        }
        return normalized;
    }

    public static boolean isKnownStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return false;
        }
        return STATUSES.contains(status.trim().toUpperCase());
    }
}
