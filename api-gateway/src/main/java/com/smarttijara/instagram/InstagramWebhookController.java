package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/integrations/instagram/webhook")
@RequiredArgsConstructor
@Slf4j
public class InstagramWebhookController {
    private final InstagramProperties properties;
    private final InstagramWebhookSignature signature;
    private final InstagramWebhookInbox inbox;
    private final ObjectMapper mapper;
    @GetMapping(produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> verify(@RequestParam(name = "hub.mode", required = false) String mode,
                                         @RequestParam(name = "hub.verify_token", required = false) String token,
                                         @RequestParam(name = "hub.challenge", required = false) String challenge) {
        return verify(mode, token, challenge, InstagramConnectionMode.INSTAGRAM_LOGIN);
    }
    @GetMapping(value = "/unified", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> verifyUnified(@RequestParam(name = "hub.mode", required = false) String mode,
                                                @RequestParam(name = "hub.verify_token", required = false) String token,
                                                @RequestParam(name = "hub.challenge", required = false) String challenge) {
        return verify(mode, token, challenge, InstagramConnectionMode.UNIFIED_LOGIN);
    }
    private ResponseEntity<String> verify(String mode, String token, String challenge, InstagramConnectionMode source) {
        logReceived("GET");
        if (properties.isEnabled() && (source == InstagramConnectionMode.INSTAGRAM_LOGIN || properties.isUnifiedEnabled())
                && "subscribe".equals(mode) && token != null && !properties.getWebhookVerifyToken().isBlank()
                && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), properties.getWebhookVerifyToken().getBytes(StandardCharsets.UTF_8))
                && challenge != null && challenge.matches("[0-9]{1,100}")) return ResponseEntity.ok(challenge);
        return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
    }
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> receive(@RequestBody byte[] body, @RequestHeader(value = "X-Hub-Signature-256", required = false) String header) {
        return receive(body, header, InstagramConnectionMode.INSTAGRAM_LOGIN);
    }
    @PostMapping(value = "/unified", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> receiveUnified(@RequestBody byte[] body,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String header) {
        return receive(body, header, InstagramConnectionMode.UNIFIED_LOGIN);
    }
    private ResponseEntity<Void> receive(byte[] body, String header, InstagramConnectionMode source) {
        UUID requestId = logReceived("POST");
        if (body.length > 1024 * 1024) {
            logSignatureVerdict(requestId, "NOT_CHECKED");
            return completed(requestId, HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE");
        }
        logSignatureDiagnostics(requestId, body, header, source);
        boolean authenticated = source == InstagramConnectionMode.INSTAGRAM_LOGIN
                ? signature.valid(body, header) : signature.valid(body, header, source);
        logSignatureVerdict(requestId, authenticated ? "ACCEPTED" : "REJECTED");
        if (!authenticated) return completed(requestId, HttpStatus.FORBIDDEN, "SIGNATURE_REJECTED");
        boolean jsonParsed = false;
        try (var trace = InstagramWebhookTrace.start(requestId)) {
            InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.WEBHOOK_AUTHENTICATED, InstagramWebhookTrace.Result.ACCEPTED);
            var payload = mapper.readTree(body);
            jsonParsed = true;
            InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.WEBHOOK_PAYLOAD_PARSED, InstagramWebhookTrace.Result.PARSED);
            if (source == InstagramConnectionMode.INSTAGRAM_LOGIN) inbox.accept(payload);
            else inbox.accept(payload, source);
        } catch (java.io.IOException | IllegalArgumentException e) {
            return completed(requestId, HttpStatus.BAD_REQUEST, jsonParsed ? "INBOX_REJECTED" : "INVALID_JSON");
        } catch (RuntimeException e) {
            return completed(requestId, HttpStatus.SERVICE_UNAVAILABLE, jsonParsed ? "INBOX_ERROR" : "JSON_PROCESSING_ERROR");
        }
        return completed(requestId, HttpStatus.OK, "ACKNOWLEDGED");
    }
    // Temporary ingress diagnostic: all values are generated here, never taken from request data.
    private static UUID logReceived(String method) {
        UUID requestId = UUID.randomUUID();
        log.info("INSTAGRAM_WEBHOOK_REQUEST_RECEIVED method={} timestamp={} request_id={}", method, Instant.now(), requestId);
        return requestId;
    }
    private static void logSignatureVerdict(UUID requestId, String verdict) {
        log.info("INSTAGRAM_WEBHOOK_SIGNATURE_VERDICT method=POST request_id={} verdict={}", requestId, verdict);
    }
    // Candidate comparison is diagnostic only; configured verifier remains the sole acceptance decision.
    private void logSignatureDiagnostics(UUID requestId, byte[] exactBody, String header, InstagramConnectionMode source) {
        log.info("INSTAGRAM_WEBHOOK_SIGNATURE_DIAGNOSTICS method=POST request_id={} signature_header_present={} signature_scheme={} signature_length={} configured_secret_hmac_matches={} oauth_product_secret_hmac_matches={}",
                requestId, header != null, header != null && header.startsWith("sha256=") ? "sha256" : "UNRECOGNIZED",
                header == null ? 0 : header.length(), candidateHmacMatches(exactBody, header,
                        source == InstagramConnectionMode.UNIFIED_LOGIN ? properties.getMetaAppSecret() : properties.getWebhookAppSecret()),
                source == InstagramConnectionMode.INSTAGRAM_LOGIN && candidateHmacMatches(exactBody, header, properties.getClientSecret()));
    }
    private static boolean candidateHmacMatches(byte[] exactBody, String header, String candidateSecret) {
        if (candidateSecret == null || candidateSecret.isBlank() || header == null || !header.matches("sha256=[0-9a-fA-F]{64}")) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(candidateSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return MessageDigest.isEqual(mac.doFinal(exactBody), HexFormat.of().parseHex(header.substring(7)));
        } catch (Exception ignored) { return false; }
    }
    private static ResponseEntity<Void> completed(UUID requestId, HttpStatus status, String outcome) {
        log.info("INSTAGRAM_WEBHOOK_REQUEST_COMPLETED method=POST request_id={} status={} outcome={}", requestId, status.value(), outcome);
        return ResponseEntity.status(status).build();
    }
}
