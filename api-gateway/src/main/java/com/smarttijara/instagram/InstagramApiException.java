package com.smarttijara.instagram;

/** Provider bodies and request URLs must never escape into logs or HTTP errors. */
public class InstagramApiException extends RuntimeException {
    private final int code;
    private final int subcode;
    private final FailureCategory category;
    private final int httpStatus;
    private final TransportCause transportCause;
    private final String reason;

    public InstagramApiException(int code, int subcode) {
        this(code, subcode, FailureCategory.CLIENT_ERROR, 0);
    }

    public InstagramApiException(int code, int subcode, FailureCategory category, int httpStatus) {
        this(code, subcode, category, httpStatus, TransportCause.NONE);
    }

    public InstagramApiException(int code, int subcode, FailureCategory category, int httpStatus, TransportCause transportCause) {
        this(code, subcode, category, httpStatus, transportCause, null);
    }

    public InstagramApiException(int code, int subcode, FailureCategory category, int httpStatus, TransportCause transportCause, String reason) {
        super("Instagram request failed.");
        this.code = code;
        this.subcode = subcode;
        this.category = category == null ? FailureCategory.CLIENT_ERROR : category;
        this.httpStatus = httpStatus >= 0 && httpStatus <= 599 ? httpStatus : 0;
        this.transportCause = transportCause == null ? TransportCause.NONE : transportCause;
        this.reason = reason;
    }
    public int code() { return code; }
    public int subcode() { return subcode; }
    public FailureCategory category() { return category; }
    public int httpStatus() { return httpStatus; }
    public TransportCause transportCause() { return transportCause; }
    public String reason() {
        if (reason != null && !reason.isBlank()) return reason;
        return code != 0 ? "api_error" : category.name().toLowerCase();
    }
    public boolean authorizationFailure() { return code == 190 || code == 102 || code == 10 || code == 200; }
    public String connectionStatus() { return code == 190 && subcode == 463 ? "TOKEN_EXPIRED" : "PERMISSION_REVOKED"; }

    public enum FailureCategory {
        PROVIDER_ERROR, EMPTY_RESPONSE, MISSING_MESSAGE_ID, TRANSPORT_ERROR, CLIENT_ERROR
    }

    public enum TransportCause {
        NONE, CONNECT_TIMEOUT, REQUEST_TIMEOUT, SOCKET_TIMEOUT, CONNECTION, DNS, TLS, INTERRUPTED, IO, OTHER
    }
}
