package com.smarttijara.instagram;

import com.smarttijara.security.AuthenticatedSeller;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@RestController
@RequestMapping("/api/integrations/instagram")
@RequiredArgsConstructor
public class InstagramIntegrationController {
    static final String STATE_COOKIE = "smarttijara_ig_state";
    private final InstagramIntegrationService service;
    private final InstagramOAuthStateStore states;
    private final SellerIntegrationStore store;
    private final InstagramApiClient api;
    private final InstagramProperties properties;

    @GetMapping
    public InstagramIntegrationService.View view(@AuthenticationPrincipal AuthenticatedSeller seller) { return service.view(sellerId(seller)); }
    @PostMapping("/connect")
    public Map<String, String> connect(@AuthenticationPrincipal AuthenticatedSeller seller, HttpServletResponse response) {
        service.requireEnabled();
        UUID id = sellerId(seller);
        long revision = store.seller(id).map(SellerIntegrationStore.Integration::revision).orElse(-1L);
        String state = states.issue(id, revision);
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(state, 600).toString());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        log.info("event=oauth_start provider=INSTAGRAM seller_id={}", id);
        return Map.of("authorizationUrl", api.authorizationUrl(state));
    }
    @GetMapping("/callback")
    public ResponseEntity<Void> callback(@RequestParam(required = false) String state, @RequestParam(required = false) String code,
                                        @RequestParam(required = false) String error,
                                        @CookieValue(value = STATE_COOKIE, required = false) String browserCookie) {
        String outcome = "provider_error";
        UUID sellerId = null;
        try {
            service.requireEnabled();
            var binding = InstagramApiClient.oauthStage("state_validation", () -> states.consume(state, browserCookie));
            sellerId = binding.sellerId();
            if (error != null) outcome = "access_denied".equals(error) ? "denied" : "provider_error";
            else if (code != null && !code.isBlank() && code.length() < 4096) {
                var saved = service.connect(binding, code);
                if (saved != null && saved.mode() == InstagramConnectionMode.UNIFIED_LOGIN && "CONNECTED".equals(saved.status())) {
                    outcome = "connected";
                } else {
                    outcome = binding.mode() == InstagramConnectionMode.UNIFIED_LOGIN ? "unified_pending" : "connected";
                }
            }
        } catch (InstagramApiClient.ConnectionFailure e) { outcome = e.outcome(); }
        catch (InstagramApiException e) {
            log.warn("event=oauth_callback_failed provider=INSTAGRAM meta_error_code={} meta_error_subcode={}", e.code(), e.subcode());
        } catch (RuntimeException e) { log.warn("event=oauth_callback_failed provider=INSTAGRAM"); }
        log.info("event=oauth_callback provider=INSTAGRAM seller_id={} outcome={}", sellerId, outcome);
        // Provider error descriptions, authorization codes and tokens never reach the frontend redirect.
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create(properties.getSettingsUri() + "?instagram=" + outcome))
                .header(HttpHeaders.SET_COOKIE, cookie("", 0).toString()).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Referrer-Policy", "no-referrer").build();
    }
    @PostMapping("/disconnect")
    public InstagramIntegrationService.View disconnect(@AuthenticationPrincipal AuthenticatedSeller seller) { return service.disconnect(sellerId(seller)); }
    @PostMapping("/connect/unified")
    public Map<String,String> connectUnified(@AuthenticationPrincipal AuthenticatedSeller seller,HttpServletResponse response) {
        service.requireUnifiedEnabled();
        UUID id=sellerId(seller);
        long revision=store.seller(id).map(SellerIntegrationStore.Integration::revision).orElse(-1L);
        String state=states.issue(id,revision,InstagramConnectionMode.UNIFIED_LOGIN);
        response.addHeader(HttpHeaders.SET_COOKIE,cookie(state,600).toString());
        response.setHeader(HttpHeaders.CACHE_CONTROL,"no-store");
        return Map.of("authorizationUrl",api.unifiedAuthorizationUrl(state));
    }
    @PostMapping("/migration/activate")
    public InstagramIntegrationService.View activate(@AuthenticationPrincipal AuthenticatedSeller seller) {
        long started=System.nanoTime();
        UUID id=seller==null ? null : seller.sellerId();
        try {
            id=sellerId(seller);
            var result=service.activateUnified(id);
            log.info("event=instagram_unified_activate seller_id={} outcome=success reason=activated layer=controller status=200 duration_ms={}",
                    id,(System.nanoTime()-started)/1_000_000);
            return result;
        } catch (RuntimeException e) {
            int status=e instanceof ResponseStatusException response ? response.getStatusCode().value() : HttpStatus.INTERNAL_SERVER_ERROR.value();
            log.warn("event=instagram_unified_activate seller_id={} outcome=failure reason={} layer=controller status={} duration_ms={}",
                    id,InstagramIntegrationService.activationFailureReason(e),status,(System.nanoTime()-started)/1_000_000);
            throw e;
        }
    }
    @PostMapping("/migration/rollback")
    public InstagramIntegrationService.View rollback(@AuthenticationPrincipal AuthenticatedSeller seller) {return service.rollbackUnified(sellerId(seller));}
    private ResponseCookie cookie(String value, long age) {
        return ResponseCookie.from(STATE_COOKIE, value).httpOnly(true).secure(properties.getRedirectUri().startsWith("https://"))
                .sameSite("Lax").path("/api/integrations/instagram/callback").maxAge(age).build();
    }
    static UUID sellerId(AuthenticatedSeller seller) {
        if (seller == null || seller.sellerId() == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required.");
        return seller.sellerId();
    }
}
