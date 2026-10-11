package com.smarttijara.instagram;

/** Bounded normalized facts; no media URL, private provider payload or inferred phone number. */
public record InstagramSourceMetadata(Kind kind, Subtype subtype, Integer attachmentCount) {
    public static final String LEGACY_ATTACHMENT_PLACEHOLDER = "[Pièce jointe Instagram — consultez Instagram pour la lire]";

    public enum Kind {
        SUPPORTED_TEXT, SUPPORTED_MEDIA, AUXILIARY_EVENT, UNSUPPORTED_MEDIA, IGNORED_EVENT, UNKNOWN_EVENT
    }

    public enum Subtype {
        TEXT, QUICK_REPLY, IMAGE, AUDIO, VIDEO, FILE, MEDIA, SHARE, IG_POST, STORY_MENTION,
        IG_REEL, REEL, STORY, IG_STORY, MIXED, UNKNOWN, LEGACY_UNKNOWN, META_UNSUPPORTED,
        STORY_REPLY, REFERRAL, REACTION, READ, POSTBACK, MESSAGE_EDIT, ECHO, DELETED, SELF, EMPTY
    }

    public InstagramSourceMetadata {
        if (kind == null || subtype == null || (attachmentCount != null && attachmentCount < 0))
            throw new IllegalArgumentException("Invalid Instagram source metadata.");
    }

    /** Historical placeholders lost their provider shape. Do not backfill a media type from their text. */
    public static InstagramSourceMetadata fromStored(String kind, String subtype, Integer count, String content) {
        if (kind == null && subtype == null && count == null)
            return LEGACY_ATTACHMENT_PLACEHOLDER.equals(content)
                    ? new InstagramSourceMetadata(Kind.UNKNOWN_EVENT, Subtype.LEGACY_UNKNOWN, null)
                    : new InstagramSourceMetadata(Kind.SUPPORTED_TEXT, Subtype.TEXT, null);
        return new InstagramSourceMetadata(Kind.valueOf(kind), Subtype.valueOf(subtype), count);
    }

    public boolean aiSource() {
        return kind == Kind.SUPPORTED_TEXT || kind == Kind.SUPPORTED_MEDIA
                || kind == Kind.UNSUPPORTED_MEDIA || kind == Kind.UNKNOWN_EVENT;
    }

    public boolean semanticText() { return kind == Kind.SUPPORTED_TEXT; }

    public String displayLabel() {
        if (kind == Kind.UNKNOWN_EVENT) return "[Contenu Instagram non identifié — décrivez votre demande par écrit]";
        if (kind == Kind.AUXILIARY_EVENT || kind == Kind.IGNORED_EVENT) return "[Événement Instagram]";
        return switch (subtype) {
            case IMAGE -> "[Image Instagram — contenu non analysé]";
            case AUDIO -> "[Audio Instagram — contenu non analysé]";
            case VIDEO -> "[Vidéo Instagram — contenu non analysé]";
            case FILE -> "[Fichier Instagram — contenu non analysé]";
            case IG_POST, SHARE -> "[Publication Instagram partagée — contenu non analysé]";
            case IG_REEL, REEL -> "[Reel Instagram partagé — contenu non analysé]";
            case STORY, IG_STORY, STORY_MENTION -> "[Story Instagram — contenu non analysé]";
            default -> "[Média Instagram — contenu non analysé]";
        };
    }
}
