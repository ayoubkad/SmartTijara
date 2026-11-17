package com.smarttijara.conversation;

import com.smarttijara.conversation.InternalConversationController.EscalationMotif;
import com.smarttijara.conversation.InternalConversationController.EscalationRequest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.util.StringUtils;

/** Pure motif classification and WhatsApp alert message formatting for AI escalations. */
final class EscalationAlertFormatter {

    private static final List<String> TAKEOVER_CORR_TOKENS = List.of("TAKEOVER", "HANDOFF", "HUMAN", "MANUAL");
    private static final List<String> TAKEOVER_REASON_KEYWORDS = List.of(
            "takeover", "handoff", "human", "manual", "live agent", "human intervention",
            "تدخل بشري", "تدخل يدوي", "طلب تدخل", "تحدث مع", "نهضر مع", "نهضر", "إدارة", "ادارة",
            "مول المحل", "مول محال", "صاحب المحل", "شكون هنا", "بنادم");
    private static final List<String> COMPLAINT_KEYWORDS = List.of(
            "مشكل", "غلط", "ما خدمتش", "ماخدمتش", "إرجاع", "ارجاع", "شكاية", "شكوى", "خاسر", "ناقص", "تبديل",
            "complaint", "dispute", "problem", "return", "refund", "damaged", "defect",
            "reclamation", "litige", "broken");
    private static final List<String> TECH_CORR_TOKENS = List.of(
            "ERR-", "ERROR", "FAIL", "TIMEOUT", "QUOTA", "500", "503", "CRASH");
    private static final List<String> TECH_REASON_KEYWORDS = List.of(
            "timeout", "quota", "gemini", "error", "exception", "failure", "rate limit", "exhausted",
            "crash", "down", "503", "500", "internal error", "terminal", "ضغط تقني", "عطل", "بان");

    private record AlertTemplate(
            String heading,
            String summaryLine,
            String detailPrefix,
            String referenceLabel,
            String fallbackReason,
            String handoffNote,
            boolean hideSameCorrelationReason) {
    }

    private record SafeFields(String user, String correlationId, String reason) {
    }

    private record MotifProbe(String correlationUpper, String reasonLower) {
        boolean isTakeover() {
            return containsToken(correlationUpper, TAKEOVER_CORR_TOKENS)
                    || containsToken(reasonLower, TAKEOVER_REASON_KEYWORDS);
        }

        boolean isComplaint() {
            return containsToken(reasonLower, COMPLAINT_KEYWORDS);
        }

        boolean isTechnicalError() {
            return containsToken(correlationUpper, TECH_CORR_TOKENS)
                    || containsToken(reasonLower, TECH_REASON_KEYWORDS);
        }

        private static boolean containsToken(String text, List<String> keywords) {
            return StringUtils.hasText(text) && keywords.stream().anyMatch(text::contains);
        }
    }

    private static final Map<EscalationMotif, AlertTemplate> TEMPLATES = Map.of(
            EscalationMotif.TAKEOVER, new AlertTemplate(
                    "👤 *طلب تدخل بشري - SmartTijara*",
                    "الزبون (*%s*) طلب التحدث مع مسؤول أو تم تحويل المحادثة للتدخل البشري.",
                    "📌 *السبب*: ",
                    "رقم المرجع",
                    "طلب التحدث مع الإدارة أو تدخل يدوي",
                    "📥 *المحادثة تحولت الآن إلى الوضع اليدوي.* يرجى الدخول إلى لوحة التحكم فوراً ومتابعة الكلام مع الزبون لخدمته وإتمام الطلب.",
                    false),
            EscalationMotif.COMPLAINT, new AlertTemplate(
                    "🚨 *تنبيه شكاية / مشكل زبون - SmartTijara*",
                    "تم رصد شكاية أو مشكل من الزبون (*%s*) يتطلب تدخلاً سريعاً.",
                    "⚠️ *طبيعة المشكل*: ",
                    "رقم المرجع",
                    "شكاية أو مشكل من طرف الزبون",
                    "📥 *المحادثة تحولت الآن إلى الوضع اليدوي.* يرجى الدخول إلى لوحة التحكم فوراً لمعالجة المشكل وحماية رضى الزبون.",
                    false),
            EscalationMotif.TECHNICAL_ERROR, new AlertTemplate(
                    "⚠️ *تنبيه عاجل من SmartTijara: عطل تقني*",
                    "المساعد الذكي توقف عن الرد التلقائي على الزبون (*%s*) بسبب ضغط أو عطل تقني.",
                    "تفاصيل الخطأ: ",
                    "رقم الخطأ",
                    null,
                    "📥 *المحادثة تحولت الآن إلى الوضع اليدوي.* يرجى الدخول إلى لوحة التحكم فوراً ومتابعة الكلام مع الزبون لحماية البيعة.",
                    true),
            EscalationMotif.GENERAL, new AlertTemplate(
                    "⚠️ *تنبيه عاجل من SmartTijara*",
                    "المساعد الذكي قام بتصعيد المحادثة مع الزبون (*%s*) وتتطلب تدخلاً يدوياً.",
                    "📌 *السبب*: ",
                    "رقم المرجع",
                    "تصعيد تلقائي للمحادثة",
                    "📥 *المحادثة تحولت الآن إلى الوضع اليدوي.* يرجى الدخول إلى لوحة التحكم فوراً ومتابعة الكلام مع الزبون لحماية البيعة.",
                    false)
    );

    private EscalationAlertFormatter() {
    }

    static String sanitizeWhatsAppTemplate(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('*', ' ')
                .replace('_', ' ')
                .replace('~', ' ')
                .replace('`', ' ')
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim();
    }

    static EscalationMotif classifyMotif(String correlationId, String reason) {
        MotifProbe probe = new MotifProbe(
                correlationId != null ? correlationId.trim().toUpperCase(Locale.ROOT) : "",
                reason != null ? reason.trim().toLowerCase(Locale.ROOT) : "");
        if (probe.isTakeover()) {
            return EscalationMotif.TAKEOVER;
        }
        if (probe.isComplaint()) {
            return EscalationMotif.COMPLAINT;
        }
        if (probe.isTechnicalError()) {
            return EscalationMotif.TECHNICAL_ERROR;
        }
        return EscalationMotif.GENERAL;
    }

    static String buildUrgentAlertMessage(EscalationRequest request) {
        SafeFields fields = new SafeFields(
                sanitizeWhatsAppTemplate(request.userId()),
                sanitizeWhatsAppTemplate(request.correlationId()),
                sanitizeWhatsAppTemplate(request.reason()));
        AlertTemplate template = TEMPLATES.get(classifyMotif(request.correlationId(), request.reason()));
        return renderTemplate(template, fields);
    }

    private static String renderTemplate(AlertTemplate template, SafeFields fields) {
        String detailLine = resolveDetailLine(template, fields);
        StringBuilder builder = new StringBuilder();
        builder.append(template.heading()).append("\n\n");
        builder.append(template.summaryLine().formatted(fields.user()));
        if (StringUtils.hasText(detailLine)) {
            builder.append('\n').append(detailLine);
        }
        builder.append('\n').append(template.referenceLabel()).append(": `").append(fields.correlationId()).append("`\n\n");
        builder.append(template.handoffNote()).append('\n');
        builder.append("💡 *ملاحظة*: عند إنهاء الحوار اليدوي، اضغط على 'Release AI' من لوحة التحكم لإعادة تفعيل المجيب الآلي.");
        return builder.toString();
    }

    private static String resolveDetailLine(AlertTemplate template, SafeFields fields) {
        if (template.hideSameCorrelationReason()) {
            boolean distinct = StringUtils.hasText(fields.reason()) && !fields.reason().equalsIgnoreCase(fields.correlationId());
            return distinct ? template.detailPrefix() + fields.reason() : "";
        }
        String text = StringUtils.hasText(fields.reason()) ? fields.reason() : template.fallbackReason();
        return StringUtils.hasText(text) ? template.detailPrefix() + text : "";
    }
}
