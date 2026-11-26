package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

class InstagramIntegrationServiceTest {
    private final Instant now = Instant.parse("2026-10-03T10:00:00Z");
    private final UUID seller = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final InstagramApiClient api = mock(InstagramApiClient.class);
    private final SellerIntegrationStore store = mock(SellerIntegrationStore.class);
    private final IntegrationTokenCipher cipher = mock(IntegrationTokenCipher.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final InstagramProperties properties = InstagramSecurityTest.properties();
    private InstagramIntegrationService service;
    private SellerIntegrationStore.Integration connected;

    @BeforeEach
    void setup() {
        service = new InstagramIntegrationService(properties, api, store, cipher,
                Clock.fixed(now, ZoneOffset.UTC), transactions, events);
        connected = integration(seller, now.plus(Duration.ofDays(30)), now.minus(Duration.ofDays(30)));
        when(store.seller(seller)).thenReturn(Optional.of(connected));
        when(cipher.decrypt(connected.ciphertext(), connected.encryptionContext())).thenReturn("test-token");
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(store.invalidate(any(), anyString())).thenReturn(true);
    }

    @Test
    void sendUsesTenantIntegrationAndAllowsExactly1000Utf8Bytes() {
        String text = "é".repeat(500);
        when(api.sendText("17841401", "12345", text, "test-token")).thenReturn("mid.sent");
        assertThat(service.sendText(seller, id, "12345", text, now.minusSeconds(1))).isEqualTo("mid.sent");
        verify(api, times(1)).sendText("17841401", "12345", text, "test-token");
    }

    @Test
    void multibyteTextAboveLimitNeverReachesProvider() {
        assertStatus(() -> service.sendText(seller, id, "12345", "é".repeat(501), now), HttpStatus.BAD_REQUEST, "INSTAGRAM_MESSAGE_TOO_LONG");
        verifyNoInteractions(api);
    }

    @Test
    void replyWindowClosesExactly24HoursAfterCustomerMessage() {
        assertStatus(() -> service.sendText(seller, id, "12345", "Reply", now.minus(Duration.ofHours(24))),
                HttpStatus.CONFLICT, "INSTAGRAM_REPLY_WINDOW_CLOSED");
        assertStatus(() -> service.sendText(seller, id, "12345", "Reply", now.plusSeconds(61)),
                HttpStatus.CONFLICT, "INSTAGRAM_REPLY_WINDOW_CLOSED");
        assertStatus(() -> service.sendText(seller, id, "12345", "Reply", null),
                HttpStatus.CONFLICT, "INSTAGRAM_REPLY_WINDOW_CLOSED");
        verifyNoInteractions(api);
    }

    @Test
    void foreignIntegrationAndInvalidRecipientAreRejectedBeforeTokenUse() {
        assertStatus(() -> service.sendText(seller, UUID.randomUUID(), "12345", "Reply", now), HttpStatus.NOT_FOUND, "Instagram conversation is unavailable.");
        assertStatus(() -> service.sendText(seller, id, "../other-account", "Reply", now), HttpStatus.NOT_FOUND, "Instagram conversation is unavailable.");
        verifyNoInteractions(api, cipher);
    }

    @Test
    void unreadableCredentialRequiresReconnectWithoutCallingProvider() {
        when(cipher.decrypt(connected.ciphertext(), connected.encryptionContext())).thenThrow(new IllegalStateException("unavailable"));
        assertStatus(() -> service.sendText(seller, id, "12345", "Reply", now), HttpStatus.CONFLICT, "INSTAGRAM_RECONNECT_REQUIRED");
        verify(store).invalidate(connected, "REAUTH_REQUIRED");
        verifyNoInteractions(api);
    }

    @Test
    void invalidProviderTokenErasesCredentialAndReturnsReconnectWithoutRawError() {
        assertStatus(() -> service.call(connected, token -> { throw new InstagramApiException(190, 463); }),
                HttpStatus.CONFLICT, "INSTAGRAM_RECONNECT_REQUIRED");
        verify(store).invalidate(connected, "TOKEN_EXPIRED");
        verify(transactions).commit(any());
    }

    @Test
    void transientProviderFailureAndRateLimitKeepConnectionAndNeverRetrySend() {
        when(api.sendText(anyString(), anyString(), anyString(), anyString())).thenThrow(new InstagramApiException(2, 0));
        assertStatus(() -> service.sendText(seller, id, "12345", "Reply", now), HttpStatus.BAD_GATEWAY, "INSTAGRAM_TEMPORARILY_UNAVAILABLE");
        verify(api, times(1)).sendText(anyString(), anyString(), anyString(), anyString());
        assertStatus(() -> service.call(connected, token -> { throw new InstagramApiClient.RateLimited(); }),
                HttpStatus.TOO_MANY_REQUESTS, "INSTAGRAM_RATE_LIMITED");
        verify(store, never()).invalidate(any(), anyString());
    }

    @Test
    void expiredConnectionCannotSendAndIsMarkedExpired() {
        connected = integration(seller, now, now.minus(Duration.ofDays(60)));
        when(store.seller(seller)).thenReturn(Optional.of(connected));
        assertStatus(() -> service.sendText(seller, id, "12345", "Reply", now), HttpStatus.CONFLICT, "INSTAGRAM_RECONNECT_REQUIRED");
        verify(store).invalidate(connected, "TOKEN_EXPIRED");
        verifyNoInteractions(api);
    }

    @Test
    void imageSendUsesTheOwnedIntegrationAndReturnsItsProviderIdWithoutSendingText() {
        String image = "https://res.cloudinary.com/synthetic/image/upload/catalog.png";
        when(api.sendImage("17841401", "12345", image, "test-token")).thenReturn("mid.image.sent");
        assertThat(service.sendImage(seller, id, "12345", image, now.minus(Duration.ofHours(24)).plusSeconds(1)))
                .isEqualTo("mid.image.sent");
        verify(store).seller(seller);
        verify(cipher).decrypt(connected.ciphertext(), connected.encryptionContext());
        verify(api, times(1)).sendImage("17841401", "12345", image, "test-token");
        verify(api, never()).sendText(anyString(), anyString(), anyString(), anyString());
        verifyNoMoreInteractions(api);
    }

    @Test
    void imageSendRejectsAnotherTenantIntegrationAndInvalidRecipientsBeforeTokenUse() {
        String image = "https://res.cloudinary.com/synthetic/image/upload/catalog.png";
        UUID otherSeller = UUID.randomUUID();
        when(store.seller(otherSeller)).thenReturn(Optional.empty());
        assertStatus(() -> service.sendImage(otherSeller, id, "12345", image, now),
                HttpStatus.CONFLICT, "INSTAGRAM_UNAVAILABLE");
        assertStatus(() -> service.sendImage(seller, UUID.randomUUID(), "12345", image, now),
                HttpStatus.NOT_FOUND, "Instagram conversation is unavailable.");
        for (String recipient : new String[]{null, "", "../other-account", "+212600000000", "1".repeat(81)}) {
            assertStatus(() -> service.sendImage(seller, id, recipient, image, now),
                    HttpStatus.NOT_FOUND, "Instagram conversation is unavailable.");
        }
        verifyNoInteractions(api, cipher);
    }

    @Test
    void imageReplyWindowClosesAt24HoursAndRejectsMissingOrFutureCustomerTimes() {
        String image = "https://res.cloudinary.com/synthetic/image/upload/catalog.png";
        assertStatus(() -> service.sendImage(seller, id, "12345", image, now.minus(Duration.ofHours(24))),
                HttpStatus.CONFLICT, "INSTAGRAM_REPLY_WINDOW_CLOSED");
        assertStatus(() -> service.sendImage(seller, id, "12345", image, now.plusSeconds(61)),
                HttpStatus.CONFLICT, "INSTAGRAM_REPLY_WINDOW_CLOSED");
        assertStatus(() -> service.sendImage(seller, id, "12345", image, null),
                HttpStatus.CONFLICT, "INSTAGRAM_REPLY_WINDOW_CLOSED");
        verifyNoInteractions(api, cipher);
    }

    @Test
    void imageSendRejectsAnExpiredConnectionBeforeDecryptingItsCredential() {
        connected = integration(seller, now, now.minus(Duration.ofDays(60)));
        when(store.seller(seller)).thenReturn(Optional.of(connected));
        assertStatus(() -> service.sendImage(seller, id, "12345", "https://res.cloudinary.com/synthetic/catalog.png", now),
                HttpStatus.CONFLICT, "INSTAGRAM_RECONNECT_REQUIRED");
        verify(store).invalidate(connected, "TOKEN_EXPIRED");
        verifyNoInteractions(api, cipher);
    }

    @Test
    void imageSendRequiresReconnectWhenTheStoredCredentialCannotBeRead() {
        when(cipher.decrypt(connected.ciphertext(), connected.encryptionContext())).thenThrow(new IllegalStateException("synthetic unavailable"));
        assertStatus(() -> service.sendImage(seller, id, "12345", "https://res.cloudinary.com/synthetic/catalog.png", now),
                HttpStatus.CONFLICT, "INSTAGRAM_RECONNECT_REQUIRED");
        verify(store).invalidate(connected, "REAUTH_REQUIRED");
        verifyNoInteractions(api);
    }

    @Test
    void imageProviderAuthorizationFailureInvalidatesTheCredentialWithoutRetrying() {
        when(api.sendImage(anyString(), anyString(), anyString(), anyString())).thenThrow(new InstagramApiException(190, 463));
        assertStatus(() -> service.sendImage(seller, id, "12345", "https://res.cloudinary.com/synthetic/catalog.png", now),
                HttpStatus.CONFLICT, "INSTAGRAM_RECONNECT_REQUIRED");
        verify(store).invalidate(connected, "TOKEN_EXPIRED");
        verify(api, times(1)).sendImage(anyString(), anyString(), anyString(), anyString());
        verify(api, never()).sendText(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void ambiguousImageTransportFailureNeverRetriesOrFallsBackToText() {
        when(api.sendImage(anyString(), anyString(), anyString(), anyString())).thenThrow(new InstagramApiException(0, 0,
                InstagramApiException.FailureCategory.TRANSPORT_ERROR, 0, InstagramApiException.TransportCause.REQUEST_TIMEOUT));
        assertStatus(() -> service.sendImage(seller, id, "12345", "https://res.cloudinary.com/synthetic/catalog.png", now),
                HttpStatus.BAD_GATEWAY, "INSTAGRAM_TEMPORARILY_UNAVAILABLE");
        verify(api, times(1)).sendImage(anyString(), anyString(), anyString(), anyString());
        verify(api, never()).sendText(anyString(), anyString(), anyString(), anyString());
        verify(store, never()).invalidate(any(), anyString());
    }

    @Test
    void invalidImageRequestsNeverDecryptCredentialsOrReachTheProvider() {
        for (String image : new String[]{null, "", "http://res.cloudinary.com/synthetic/catalog.png", "https://" + "x".repeat(8193)}) {
            assertStatus(() -> service.sendImage(seller, id, "12345", image, now),
                    HttpStatus.BAD_REQUEST, "INSTAGRAM_IMAGE_UNAVAILABLE");
        }
        verifyNoInteractions(api, cipher);
    }

    @Test
    void accountAlreadyOwnedByAnotherTenantCannotSubscribeOrSave() {
        when(api.exchangeCode("test-code")).thenReturn(new InstagramApiClient.Token("test-token", 5180000, InstagramApiClient.SCOPES));
        when(api.profile("test-token")).thenReturn(new InstagramApiClient.Profile("17841401", "merchant", "BUSINESS"));
        when(store.account("17841401")).thenReturn(Optional.of(integration(UUID.randomUUID(), now.plusSeconds(5000), now)));
        assertThatThrownBy(() -> service.connect(new InstagramOAuthStateStore.Binding(seller, 0), "test-code"))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class, e -> assertThat(e.outcome()).isEqualTo("account_in_use"));
        verify(api, never()).subscribe(anyString(), anyString());
        verify(store, never()).save(any(), anyLong(), any(), anyString(), any(), anyList());
        verifyNoInteractions(events);
    }

    @Test
    void subscriptionFailureNeverPersistsPartialCredential() {
        when(api.exchangeCode("test-code")).thenReturn(new InstagramApiClient.Token("test-token", 5180000, InstagramApiClient.SCOPES));
        when(api.profile("test-token")).thenReturn(new InstagramApiClient.Profile("17841401", "merchant", "BUSINESS"));
        when(store.account("17841401")).thenReturn(Optional.empty());
        doThrow(new InstagramApiException(200, 0)).when(api).subscribe("17841401", "test-token");
        assertThatThrownBy(() -> service.connect(new InstagramOAuthStateStore.Binding(seller, 0), "test-code"))
                .isInstanceOf(InstagramApiException.class);
        verify(api).verifyCapabilities("17841401", "test-token");
        verify(store, never()).save(any(), anyLong(), any(), anyString(), any(), anyList());
        verifyNoInteractions(events);
    }

    @Test
    void freshCapabilityDenialNeverSubscribesEncryptsOrPersistsEvenWhenScopesWereAdvertised() {
        when(api.exchangeCode("fresh-code")).thenReturn(new InstagramApiClient.Token("fresh-token", 5180000, InstagramApiClient.SCOPES));
        when(api.profile("fresh-token")).thenReturn(new InstagramApiClient.Profile("17841401", "merchant", "BUSINESS"));
        when(store.account("17841401")).thenReturn(Optional.empty());
        doThrow(new InstagramApiException(200, 0)).when(api).verifyCapabilities("17841401", "fresh-token");
        assertThatThrownBy(() -> service.connect(new InstagramOAuthStateStore.Binding(seller, 3), "fresh-code"))
                .isInstanceOf(InstagramApiException.class);
        verify(api, never()).subscribe(anyString(), anyString());
        verify(store, never()).save(any(), anyLong(), any(), anyString(), any(), anyList());
        verifyNoInteractions(cipher, events);
    }

    @Test
    void unknownPermissionMetadataConnectsOnlyAfterFreshProbesAndSubscriptionThenEncryptedCommit() {
        var profile = new InstagramApiClient.Profile("17841401", "merchant", "BUSINESS");
        when(api.exchangeCode("fresh-code")).thenReturn(new InstagramApiClient.Token("fresh-token", 5180000, List.of()));
        when(api.profile("fresh-token")).thenReturn(profile);
        when(store.account("17841401")).thenReturn(Optional.empty());
        when(cipher.encrypt("fresh-token", connected.encryptionContext())).thenReturn("fresh-encrypted-token");
        when(store.save(seller, 3, profile, "fresh-encrypted-token", now.plusSeconds(5180000), InstagramApiClient.SCOPES)).thenReturn(connected);
        assertThat(service.connect(new InstagramOAuthStateStore.Binding(seller, 3), "fresh-code")).isEqualTo(connected);
        var sequence = inOrder(api, cipher, store, transactions, events);
        sequence.verify(api).exchangeCode("fresh-code");
        sequence.verify(api).profile("fresh-token");
        sequence.verify(store).account("17841401");
        sequence.verify(store).seller(seller);
        sequence.verify(api).verifyCapabilities("17841401", "fresh-token");
        sequence.verify(api).subscribe("17841401", "fresh-token");
        sequence.verify(transactions).getTransaction(any());
        sequence.verify(cipher).encrypt("fresh-token", connected.encryptionContext());
        sequence.verify(store).save(seller, 3, profile, "fresh-encrypted-token", now.plusSeconds(5180000), InstagramApiClient.SCOPES);
        sequence.verify(transactions).commit(any());
        sequence.verify(events).publishEvent(new InstagramIntegrationService.InstagramConnected(seller));
    }

    @Test
    void healthChecksDetectRevocationButOnlyRenewOldTokensNearExpiry() {
        when(store.connected()).thenReturn(List.of(connected));
        service.renewTokens();
        verify(api).profile("test-token");
        verify(api, never()).refresh(anyString(), anyList());
        var nearExpiry = integration(seller, now.plus(Duration.ofDays(3)), now.minus(Duration.ofHours(25)));
        when(store.connected()).thenReturn(List.of(nearExpiry));
        when(cipher.decrypt(nearExpiry.ciphertext(), nearExpiry.encryptionContext())).thenReturn("test-token");
        when(api.refresh("test-token", InstagramApiClient.SCOPES)).thenReturn(new InstagramApiClient.Token("renewed-token", 5180000, InstagramApiClient.SCOPES));
        when(cipher.encrypt("renewed-token", nearExpiry.encryptionContext())).thenReturn("renewed-ciphertext");
        service.renewTokens();
        verify(store).renew(nearExpiry, "renewed-ciphertext", now.plusSeconds(5180000));
        assertThat(nearExpiry.generation()).isEqualTo(5L);
    }

    @Test
    void unifiedAuthorizationStagesSeparateCredentialWithoutReplacingLegacyOrDispatchingImport() {
        properties.setUnifiedEnabled(true);
        var profile = new InstagramApiClient.Profile("17841401", "merchant", "PROFESSIONAL");
        var token = new InstagramApiClient.UnifiedToken("bis-user-token",now.plusSeconds(3600),false,
                List.of("instagram_basic","instagram_manage_messages"),"1234");
        when(api.exchangeUnifiedCode("unified-code")).thenReturn(token);
        when(api.assignedAccounts(token.value())).thenReturn(List.of(profile));
        when(store.customerIds(id)).thenReturn(List.of("12345"));
        when(api.unifiedParticipants(profile.accountId(),token.value())).thenReturn(java.util.Set.of("12345"));
        when(cipher.encrypt(token.value(),connected.encryptionContext()+":UNIFIED_LOGIN")).thenReturn("encrypted-bisu");
        when(store.stageUnified(any(),eq(profile),eq("encrypted-bisu"),eq(token.expiresAt()),eq(false),eq("1234"),anyList(),eq(true),eq(now))).thenReturn(connected);
        assertThat(service.connect(new InstagramOAuthStateStore.Binding(seller,3,InstagramConnectionMode.UNIFIED_LOGIN),"unified-code")).isEqualTo(connected);
        verify(api).subscribeUnified(profile.accountId(),token.value());
        verify(store,never()).save(any(),anyLong(),any(),anyString(),any(),anyList());
        verifyNoInteractions(events);
    }

    @Test
    void unifiedAuthorizationWithDisconnectedLegacyMarksIdentityVerifiedEvenIfParticipantsFails() {
        properties.setUnifiedEnabled(true);
        var disconnectedLegacy = new SellerIntegrationStore.Integration(id, seller, "17841401", "merchant", "BUSINESS",
                "encrypted-test-token", now.plusSeconds(3600), InstagramApiClient.SCOPES, "DISCONNECTED", 3, now, 5);
        when(store.seller(seller)).thenReturn(Optional.of(disconnectedLegacy));
        when(store.customerIds(id)).thenReturn(List.of("12345"));
        var profile = new InstagramApiClient.Profile("17841401", "merchant", "PROFESSIONAL");
        var token = new InstagramApiClient.UnifiedToken("bis-user-token", now.plusSeconds(3600), false,
                List.of("instagram_basic", "instagram_manage_messages"), "1234");
        when(api.exchangeUnifiedCode("unified-code")).thenReturn(token);
        when(api.assignedAccounts(token.value())).thenReturn(List.of(profile));
        when(api.unifiedParticipants(profile.accountId(), token.value())).thenThrow(new RuntimeException("API error"));
        when(cipher.encrypt(token.value(), disconnectedLegacy.encryptionContext() + ":UNIFIED_LOGIN")).thenReturn("encrypted-bisu");
        when(store.stageUnified(any(), eq(profile), eq("encrypted-bisu"), eq(token.expiresAt()), eq(false), eq("1234"), anyList(), eq(true), eq(now)))
                .thenReturn(disconnectedLegacy);

        assertThat(service.connect(new InstagramOAuthStateStore.Binding(seller, 3, InstagramConnectionMode.UNIFIED_LOGIN), "unified-code"))
                .isEqualTo(disconnectedLegacy);
        verify(api).subscribeUnified(profile.accountId(), token.value());
    }

    @Test
    void unifiedAuthorizationWithEmptyCustomerHistoryMarksIdentityVerified() {
        properties.setUnifiedEnabled(true);
        var profile = new InstagramApiClient.Profile("17841401", "merchant", "PROFESSIONAL");
        var token = new InstagramApiClient.UnifiedToken("bis-user-token", now.plusSeconds(3600), false,
                List.of("instagram_basic", "instagram_manage_messages"), "1234");
        when(api.exchangeUnifiedCode("unified-code")).thenReturn(token);
        when(api.assignedAccounts(token.value())).thenReturn(List.of(profile));
        when(store.customerIds(id)).thenReturn(List.of());
        when(cipher.encrypt(token.value(), connected.encryptionContext() + ":UNIFIED_LOGIN")).thenReturn("encrypted-bisu");
        when(store.stageUnified(any(), eq(profile), eq("encrypted-bisu"), eq(token.expiresAt()), eq(false), eq("1234"), anyList(), eq(true), eq(now)))
                .thenReturn(connected);

        assertThat(service.connect(new InstagramOAuthStateStore.Binding(seller, 3, InstagramConnectionMode.UNIFIED_LOGIN), "unified-code"))
                .isEqualTo(connected);
    }

    @Test
    void multipleNewAssignmentsAreRejectedAndNeverSubscribed() {
        properties.setUnifiedEnabled(true);
        when(store.seller(seller)).thenReturn(Optional.empty());
        var token = new InstagramApiClient.UnifiedToken("bis-user-token",now.plusSeconds(3600),false,List.of(),"1234");
        when(api.exchangeUnifiedCode("code")).thenReturn(token);
        when(api.assignedAccounts(token.value())).thenReturn(List.of(new InstagramApiClient.Profile("1","a","PROFESSIONAL"),new InstagramApiClient.Profile("2","b","PROFESSIONAL")));
        assertThatThrownBy(()->service.connect(new InstagramOAuthStateStore.Binding(seller,-1,InstagramConnectionMode.UNIFIED_LOGIN),"code"))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class,e->assertThat(e.outcome()).isEqualTo("ambiguous_accounts"));
        verify(api,never()).subscribeUnified(anyString(),anyString());
        verifyNoInteractions(cipher,events);
    }

    @Test
    void explicitlyNonExpiringUnifiedCredentialUsesFacebookTransportAndIsNeverInstagramRefreshed() {
        properties.setUnifiedEnabled(true);
        connected = new SellerIntegrationStore.Integration(id,seller,"17841401","merchant","PROFESSIONAL","encrypted-test-token",null,
                List.of("instagram_basic","instagram_manage_messages"),"CONNECTED",3,now,5,InstagramConnectionMode.UNIFIED_LOGIN,true);
        when(store.seller(seller)).thenReturn(Optional.of(connected));
        when(store.connected()).thenReturn(List.of(connected));
        when(cipher.decrypt(connected.ciphertext(),connected.encryptionContext())).thenReturn("bisu");
        when(api.sendText(InstagramConnectionMode.UNIFIED_LOGIN,"17841401","12345","Reply","bisu")).thenReturn("unified.mid");
        assertThat(service.sendText(seller,id,"12345","Reply",now)).isEqualTo("unified.mid");
        service.renewTokens();
        verify(api).unifiedTokenMetadata("bisu");
        verify(api,never()).refresh(anyString(),anyList());
        verify(api,never()).profile(anyString());
        verify(store,never()).invalidate(any(),anyString());
    }

    @Test
    void disconnectTriggersStoreDisconnectAndAvatarCleanup() {
        InstagramCustomerProfileService avatarService = mock(InstagramCustomerProfileService.class);
        service.setAvatarService(avatarService);

        var view = service.disconnect(seller);

        verify(store).disconnect(seller);
        verify(avatarService).cleanupAvatarsOnDisconnect(seller);
    }

    private SellerIntegrationStore.Integration integration(UUID owner, Instant expires, Instant updated) {
        return new SellerIntegrationStore.Integration(id, owner, "17841401", "merchant", "BUSINESS", "encrypted-test-token",
                expires, InstagramApiClient.SCOPES, "CONNECTED", 3, updated, 5);
    }

    private static void assertStatus(Runnable operation, HttpStatus status, String reason) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ResponseStatusException.class, error -> {
            assertThat(error.getStatusCode()).isEqualTo(status);
            assertThat(error.getReason()).isEqualTo(reason);
        });
    }
}
