package com.smarttijara.conversation;

import java.util.List;
import java.util.Set;
import org.springframework.util.StringUtils;

public final class MessageClassifier {

    public static final String REQUIRES_ATTENTION = "REQUIRES_ATTENTION";
    public static final String HOT_LEAD = "HOT_LEAD";
    public static final String AI_HANDLING = "AI_HANDLING";
    public static final String ORDER_CONFIRMED = "ORDER_CONFIRMED";
    public static final String HUMAN_TAKEN = "HUMAN_TAKEN";
    public static final String RESOLVED = "RESOLVED";
    public static final String ALL = "ALL";

    private static final List<String> ESCALATION_KEYWORDS = List.of(
            "بغيت نهضر", "عيطو ليا", "مشكل", "غلط", "ما خدمتش", "إرجاع", "ادارة",
            "مول محال", "مول المحل", "بغيت نهضر مع شي حد", "عطني الإدارة", "صاحب المحل",
            "محل", "مو محل", "مول محال", "شكون هنا", "بنادم", "ادارة",
            "nhdr", "nhder", "3yt", "aiit", "mo m7al", "mol mhal", "mo mhal",
            "problem", "idara", "chi7d", "chi 7d", "takeover", "human"
    );

    private static final List<String> HOT_LEAD_KEYWORDS = List.of(
            // استفسار عام وثمن
            "شحال", "الثمن", "التوصيل", "كيفاش ندفع", "واش كاين", "بغيت نشري",
            "شنو", "عندكم", "وريني", "نشوف", "نقلب", "خاصني", "بغيت", "برودوي", "موديل", "تصاور",
            // Franco-Arabe & English equivalents (Pre-lowercased)
            "chno", "andkom", "3andkom", "werini", "nchouf", "nchof", "knqlb", "bghit",
            "bchhal", "chhal", "taman", "themen", "prix", "prx", "bch7al", "ch7al",
            "kayn", "wash", "wach", "dispo", "available", "kaynin", "delivery", "livraison",
            "produit", "article", "model", "tsawer", "photo", "size", "taille"
    );

    private static final Set<String> STATUSES = Set.of(
            REQUIRES_ATTENTION,
            HOT_LEAD,
            AI_HANDLING,
            ORDER_CONFIRMED,
            HUMAN_TAKEN,
            RESOLVED
    );

    private MessageClassifier() {
    }

    public static String classify(String message) {
        if (!StringUtils.hasText(message)) {
            return AI_HANDLING;
        }

        String normalized = message.trim().toLowerCase();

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

    public static boolean isAiManagedStatus(String status) {
        return AI_HANDLING.equals(status)
                || HOT_LEAD.equals(status)
                || ORDER_CONFIRMED.equals(status);
    }

    public static String restoreInstagramAiStatus(String previousStatus) {
        if (HOT_LEAD.equals(previousStatus) || ORDER_CONFIRMED.equals(previousStatus)) {
            return previousStatus;
        }
        return AI_HANDLING;
    }

    public static boolean canTransitionToOrderConfirmed(String status) {
        return HOT_LEAD.equals(status)
                || AI_HANDLING.equals(status)
                || "NEW".equalsIgnoreCase(status)
                || "IN_PROGRESS".equalsIgnoreCase(status);
    }
}