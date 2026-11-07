package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

class InstagramUnifiedServiceTest {
    final Instant now=Instant.parse("2026-11-04T12:00:00Z");
    final UUID seller=UUID.randomUUID(),id=UUID.randomUUID();
    final InstagramProperties properties=InstagramSecurityTest.properties();
    final InstagramApiClient api=mock(InstagramApiClient.class);
    final SellerIntegrationStore store=mock(SellerIntegrationStore.class);
    final IntegrationTokenCipher cipher=mock(IntegrationTokenCipher.class);
    final PlatformTransactionManager transactions=mock(PlatformTransactionManager.class);
    final ApplicationEventPublisher events=mock(ApplicationEventPublisher.class);
    final Logger serviceLogger=(Logger)LoggerFactory.getLogger(InstagramIntegrationService.class);
    final ListAppender<ILoggingEvent> activationLogs=new ListAppender<>();
    final SellerIntegrationStore.Integration legacy=new SellerIntegrationStore.Integration(id,seller,"17841401","merchant","BUSINESS",
            "legacy-cipher",now.plusSeconds(86400),InstagramApiClient.SCOPES,"CONNECTED",3,now.minusSeconds(3600),5);
    final InstagramApiClient.Profile profile=new InstagramApiClient.Profile("17841401","merchant","PROFESSIONAL");
    final InstagramApiClient.UnifiedToken token=new InstagramApiClient.UnifiedToken("bisu",now.plusSeconds(3600),false,InstagramApiClient.UNIFIED_SCOPES,"1234");
    SellerIntegrationStore.Migration candidate;
    InstagramIntegrationService service;

    @BeforeEach void setup() {
        activationLogs.start();
        serviceLogger.addAppender(activationLogs);
        properties.setUnifiedEnabled(true);
        properties.setMetaAppSecret("independent-meta-secret");
        properties.setUnifiedSourceRoutingVerified(true);
        service=new InstagramIntegrationService(properties,api,store,cipher,Clock.fixed(now,ZoneOffset.UTC),transactions,events);
        candidate=migration("UNIFIED_VERIFIED",true,now.minusSeconds(1));
        when(store.seller(seller)).thenReturn(Optional.of(legacy));
        when(store.migration(id)).thenAnswer(i->Optional.of(candidate));
        when(store.lockSwitch(seller)).thenReturn(legacy);
        when(store.configurationMatches(eq(id),anyString(),anyString())).thenReturn(true);
        when(store.customerIds(id)).thenReturn(List.of("12345"));
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(cipher.decrypt("bisu-cipher",legacy.encryptionContext()+":UNIFIED_LOGIN")).thenReturn("bisu");
        when(api.unifiedTokenMetadata("bisu")).thenReturn(token);
        when(api.assignedAccounts("bisu")).thenReturn(List.of(profile));
        when(api.unifiedParticipants("17841401","bisu")).thenReturn(Set.of("12345"));
        when(api.legacyParticipants("17841401","legacy-token")).thenReturn(Set.of("12345"));
    }

    @AfterEach void removeActivationLogs() {
        serviceLogger.detachAppender(activationLogs);
        activationLogs.stop();
    }

    @Test void explicitActivationRevalidatesOwnershipIdentityAndDrainedWorkBeforeSwitch() {
        service.activateUnified(seller);
        verify(api).unifiedTokenMetadata("bisu");
        verify(api).assignedAccounts("bisu");
        verify(api).verifyUnifiedCapabilities("17841401","bisu");
        var providerCalls = inOrder(api);
        providerCalls.verify(api).verifyUnifiedCapabilities("17841401","bisu");
        providerCalls.verify(api).subscribeUnified("17841401","bisu");
        providerCalls.verify(api).unifiedParticipants("17841401","bisu");
        verify(store).lockSwitch(seller);
        verify(store).activate(legacy,candidate,now);
        assertThat(activationMessage()).contains("outcome=success reason=activated stage=response_view");
        verifyNoInteractions(events);
    }

    @Test void failedWebhookResubscriptionPreventsCutoverAndMarksMigrationFailed() {
        doThrow(new InstagramApiClient.ConnectionFailure("subscription_failed"))
                .when(api).subscribeUnified("17841401","bisu");

        assertReason(()->service.activateUnified(seller),"INSTAGRAM_MIGRATION_VALIDATION_FAILED");

        verify(store).failMigration(id,"provider_validation_failed");
        verify(store,never()).activate(any(),any(),any());
        verify(store,never()).lockSwitch(any());
    }

    @Test void providerFailureIsLoggedWithItsStageWithoutProviderDiagnostics() {
        when(api.unifiedTokenMetadata("bisu")).thenThrow(new InstagramApiException(190,0,
                InstagramApiException.FailureCategory.PROVIDER_ERROR,400,InstagramApiException.TransportCause.NONE,"private-provider-token"));

        assertReason(()->service.activateUnified(seller),"INSTAGRAM_MIGRATION_VALIDATION_FAILED");

        assertThat(activationMessage()).contains("outcome=failure reason=INSTAGRAM_MIGRATION_VALIDATION_FAILED stage=token_validation")
                .doesNotContain("private-provider-token");
    }

    @Test void activationPersistsFreshProviderExpiryInsteadOfStaleNonExpiringMetadata() {
        candidate=new SellerIntegrationStore.Migration(id,"bisu-cipher",null,true,"1234",InstagramApiClient.UNIFIED_SCOPES,
                "merchant","PROFESSIONAL","UNIFIED_VERIFIED",true,now.minusSeconds(1),null,"legacy-cipher",now.plusSeconds(86400),
                InstagramApiClient.SCOPES,"CONNECTED",now.minusSeconds(100));
        service.activateUnified(seller);
        verify(store).activate(eq(legacy),argThat(saved->!saved.nonExpiring() && token.expiresAt().equals(saved.expiresAt())),eq(now));
    }

    @Test void pendingWebhookCannotBeActivated() {
        candidate=migration("UNIFIED_PENDING",true,null);
        assertReason(()->service.activateUnified(seller),"INSTAGRAM_MIGRATION_NOT_READY");
        verifyNoInteractions(api,cipher);
        verify(store,never()).activate(any(),any(),any());
    }

    @Test void identicalAppSecretsCannotAuthenticateIndependentSources() {
        properties.setMetaAppSecret(properties.getWebhookAppSecret());
        assertReason(()->service.activateUnified(seller),"INSTAGRAM_SOURCE_ROUTING_NOT_VERIFIED");
        assertThat(service.view(seller).migration().canActivate()).isFalse();
        verifyNoInteractions(api,cipher);
    }

    @Test void defaultUnverifiedSourceRoutingBlocksCutoverEvenAfterWebhookProof() {
        properties.setUnifiedSourceRoutingVerified(false);
        assertReason(()->service.activateUnified(seller),"INSTAGRAM_SOURCE_ROUTING_NOT_VERIFIED");
        verifyNoInteractions(api,cipher);
    }

    @Test void queuedOrAmbiguousPendingWorkPreventsGenerationChange() {
        when(store.workPending(id)).thenReturn(true);
        assertReason(()->service.activateUnified(seller),"INSTAGRAM_MIGRATION_WORK_PENDING");
        verify(store,never()).activate(any(),any(),any());
    }

    @Test void missingHistoricalCustomerIdNeverMergesByUsernameOrSwitchesCredentials() {
        when(api.unifiedParticipants("17841401","bisu")).thenReturn(Set.of("99999"));
        assertReason(()->service.activateUnified(seller),"INSTAGRAM_IDENTITY_NOT_VERIFIED");
        verify(store,never()).activate(any(),any(),any());
    }

    @Test void portfolioRemovalFailsMigrationWhilePreservingActiveLegacy() {
        when(api.assignedAccounts("bisu")).thenReturn(List.of());
        assertReason(()->service.activateUnified(seller),"INSTAGRAM_MIGRATION_VALIDATION_FAILED");
        verify(store).failMigration(id,"provider_validation_failed");
        verify(store,never()).invalidate(any(),anyString());
        verify(store,never()).activate(any(),any(),any());
    }

    @Test void noAssignmentsFailBeforeSubscriptionAndPersistence() {
        when(api.exchangeUnifiedCode("code")).thenReturn(token);
        when(api.assignedAccounts("bisu")).thenReturn(List.of());
        assertThatThrownBy(()->service.connect(new InstagramOAuthStateStore.Binding(seller,3,InstagramConnectionMode.UNIFIED_LOGIN),"code"))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class,e->assertThat(e.outcome()).isEqualTo("no_accounts"));
        verify(api,never()).subscribeUnified(anyString(),anyString());
        verify(store,never()).stageUnified(any(),any(),any(),any(),anyBoolean(),any(),anyList(),anyBoolean(),any());
    }

    @Test void staleOAuthRevisionCannotSubscribeOrSaveCandidate() {
        when(api.exchangeUnifiedCode("code")).thenReturn(token);
        assertThatThrownBy(()->service.connect(new InstagramOAuthStateStore.Binding(seller,2,InstagramConnectionMode.UNIFIED_LOGIN),"code"))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class,e->assertThat(e.outcome()).isEqualTo("invalid_state"));
        verify(api,never()).subscribeUnified(anyString(),anyString());
        verifyNoInteractions(cipher);
    }

    @Test void assignedAccountOwnedByAnotherSellerCannotBeSubscribed() {
        when(api.exchangeUnifiedCode("code")).thenReturn(token);
        var foreign=new SellerIntegrationStore.Integration(UUID.randomUUID(),UUID.randomUUID(),"17841401","merchant","BUSINESS",null,null,List.of(),"DISCONNECTED",0,now,0);
        when(store.account("17841401")).thenReturn(Optional.of(foreign));
        assertThatThrownBy(()->service.connect(new InstagramOAuthStateStore.Binding(seller,3,InstagramConnectionMode.UNIFIED_LOGIN),"code"))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class,e->assertThat(e.outcome()).isEqualTo("account_in_use"));
        verify(api,never()).subscribeUnified(anyString(),anyString());
        verifyNoInteractions(cipher);
    }

    @Test void revokedUnifiedHealthReadRequiresReconnectWithoutInstagramRefresh() {
        var unified=new SellerIntegrationStore.Integration(id,seller,"17841401","merchant","PROFESSIONAL","bisu-cipher",null,
                InstagramApiClient.UNIFIED_SCOPES,"CONNECTED",4,now,6,InstagramConnectionMode.UNIFIED_LOGIN,true);
        when(store.connected()).thenReturn(List.of(unified));
        when(api.unifiedTokenMetadata("bisu")).thenThrow(new InstagramApiClient.ConnectionFailure("invalid_token"));
        service.renewTokens();
        verify(store).invalidate(unified,"PERMISSION_REVOKED");
        verify(api,never()).refresh(anyString(),anyList());
    }

    @Test void rollbackRevalidatesRetainedLegacyCredentialAndRequiresDrainedWork() {
        var unified=new SellerIntegrationStore.Integration(id,seller,"17841401","merchant","PROFESSIONAL","bisu-cipher",null,
                InstagramApiClient.UNIFIED_SCOPES,"CONNECTED",4,now,6,InstagramConnectionMode.UNIFIED_LOGIN,true);
        when(store.seller(seller)).thenReturn(Optional.of(unified));
        when(store.lockSwitch(seller)).thenReturn(unified);
        when(cipher.decrypt("legacy-cipher",legacy.encryptionContext())).thenReturn("legacy-token");
        when(api.profile("legacy-token")).thenReturn(new InstagramApiClient.Profile("17841401","merchant","BUSINESS"));
        service.rollbackUnified(seller);
        verify(api).verifyCapabilities("17841401","legacy-token");
        verify(store).rollback(unified,candidate,now);
        verify(api,never()).subscribe(anyString(),anyString());
    }

    @Test void rollbackCannotAddressUnifiedCustomersWhoseLegacyIdentifiersAreUnproved() {
        var unified=new SellerIntegrationStore.Integration(id,seller,"17841401","merchant","PROFESSIONAL","bisu-cipher",null,
                InstagramApiClient.UNIFIED_SCOPES,"CONNECTED",4,now,6,InstagramConnectionMode.UNIFIED_LOGIN,true);
        when(store.seller(seller)).thenReturn(Optional.of(unified));
        when(store.lockSwitch(seller)).thenReturn(unified);
        when(cipher.decrypt("legacy-cipher",legacy.encryptionContext())).thenReturn("legacy-token");
        when(api.profile("legacy-token")).thenReturn(new InstagramApiClient.Profile("17841401","merchant","BUSINESS"));
        when(api.legacyParticipants("17841401","legacy-token")).thenReturn(Set.of());
        assertReason(()->service.rollbackUnified(seller),"INSTAGRAM_IDENTITY_NOT_VERIFIED");
        verify(store,never()).rollback(any(),any(),any());
    }

    @Test void changedMetaConfigurationRequiresNewAuthorizationBeforeActivation() {
        when(store.configurationMatches(eq(id),anyString(),anyString())).thenReturn(false);
        assertReason(()->service.activateUnified(seller),"INSTAGRAM_MIGRATION_CHANGED");
        assertThat(service.view(seller).migration().canActivate()).isFalse();
        verifyNoInteractions(api,cipher);
    }

    @Test void migrationViewAutoHealsIdentityWhenLegacyIsDisconnected() {
        var disconnectedLegacy = new SellerIntegrationStore.Integration(id,seller,"17841401","merchant","BUSINESS",
                "legacy-cipher",now.plusSeconds(86400),InstagramApiClient.SCOPES,"DISCONNECTED",3,now.minusSeconds(3600),5);
        when(store.seller(seller)).thenReturn(Optional.of(disconnectedLegacy));
        var unverifiedCandidate = migration("UNIFIED_PENDING", false, now.minusSeconds(1));
        var verifiedCandidate = migration("UNIFIED_VERIFIED", true, now.minusSeconds(1));
        when(store.migration(id)).thenReturn(Optional.of(unverifiedCandidate)).thenReturn(Optional.of(verifiedCandidate));

        var view = service.view(seller);
        verify(store).verifyMigrationIdentity(id);
        assertThat(view.migration().identityVerified()).isTrue();
        assertThat(view.migration().canActivate()).isTrue();
    }

    @Test void activateUnifiedAutoHealsIdentityWhenLegacyIsDisconnected() {
        var disconnectedLegacy = new SellerIntegrationStore.Integration(id,seller,"17841401","merchant","BUSINESS",
                null,null,InstagramApiClient.SCOPES,"DISCONNECTED",3,now.minusSeconds(3600),5);
        when(store.seller(seller)).thenReturn(Optional.of(disconnectedLegacy));
        when(store.lockSwitch(seller)).thenReturn(disconnectedLegacy);
        var unverifiedCandidate = disconnectedMigration("UNIFIED_PENDING", false);
        var verifiedCandidate = disconnectedMigration("UNIFIED_VERIFIED", true);
        when(store.migration(id)).thenReturn(Optional.of(unverifiedCandidate)).thenReturn(Optional.of(verifiedCandidate));

        service.activateUnified(seller);
        verify(store).verifyMigrationIdentity(id);
        verify(store).activate(eq(disconnectedLegacy), any(), eq(now));
        verify(api).subscribeUnified("17841401","bisu");
    }

    @Test
    void firstTimeSellerUnifiedConnectDirectlyActivatesWithoutWaitingForWebhookOrManualStep() {
        UUID newSeller = UUID.randomUUID();
        when(store.seller(newSeller)).thenReturn(Optional.empty());
        when(api.exchangeUnifiedCode("code")).thenReturn(token);
        when(api.assignedAccounts(token.value())).thenReturn(List.of(profile));
        when(cipher.encrypt(token.value(), newSeller + ":INSTAGRAM:17841401:UNIFIED_LOGIN")).thenReturn("bisu-cipher");
        var activeUnified = new SellerIntegrationStore.Integration(id, newSeller, "17841401", "merchant", "PROFESSIONAL",
                "bisu-cipher", now.plusSeconds(3600), InstagramApiClient.UNIFIED_SCOPES, "CONNECTED", 0, now, 0,
                InstagramConnectionMode.UNIFIED_LOGIN, false);
        when(store.directActivateUnified(any(), eq(profile), eq("bisu-cipher"), eq(token.expiresAt()), eq(false),
                eq("1234"), eq(InstagramApiClient.UNIFIED_SCOPES), eq(now))).thenReturn(activeUnified);

        var result = service.connect(new InstagramOAuthStateStore.Binding(newSeller, -1, InstagramConnectionMode.UNIFIED_LOGIN), "code");

        assertThat(result.status()).isEqualTo("CONNECTED");
        assertThat(result.mode()).isEqualTo(InstagramConnectionMode.UNIFIED_LOGIN);
        assertThat(result.activeEpoch()).isEqualTo(InstagramConnectionMode.UNIFIED_LOGIN);
        verify(api).verifyUnifiedCapabilities("17841401", "bisu");
        verify(api).subscribeUnified("17841401", "bisu");
        verify(store).directActivateUnified(any(), eq(profile), eq("bisu-cipher"), eq(token.expiresAt()), eq(false),
                eq("1234"), eq(InstagramApiClient.UNIFIED_SCOPES), eq(now));
        verify(store, never()).stageUnified(any(), any(), any(), any(), anyBoolean(), any(), anyList(), anyBoolean(), any());
        verify(store).bindUnifiedConfiguration(id, properties.getMetaAppId(), properties.getUnifiedConfigId());
        verify(events).publishEvent(new InstagramIntegrationService.InstagramConnected(newSeller));
    }

    @Test
    void disconnectedSellerUnifiedReconnectDirectlyActivatesWithoutWaitingForWebhook() {
        var disconnected = new SellerIntegrationStore.Integration(id, seller, "17841401", "merchant", "PROFESSIONAL",
                null, null, InstagramApiClient.SCOPES, "DISCONNECTED", 3, now.minusSeconds(3600), 5,
                InstagramConnectionMode.UNIFIED_LOGIN, false);
        when(store.seller(seller)).thenReturn(Optional.of(disconnected));
        when(api.exchangeUnifiedCode("code")).thenReturn(token);
        when(api.assignedAccounts(token.value())).thenReturn(List.of(profile));
        when(cipher.encrypt(token.value(), seller + ":INSTAGRAM:17841401:UNIFIED_LOGIN")).thenReturn("bisu-cipher");
        var reconnectedUnified = new SellerIntegrationStore.Integration(id, seller, "17841401", "merchant", "PROFESSIONAL",
                "bisu-cipher", now.plusSeconds(3600), InstagramApiClient.UNIFIED_SCOPES, "CONNECTED", 4, now, 6,
                InstagramConnectionMode.UNIFIED_LOGIN, false);
        when(store.directActivateUnified(any(), eq(profile), eq("bisu-cipher"), eq(token.expiresAt()), eq(false),
                eq("1234"), eq(InstagramApiClient.UNIFIED_SCOPES), eq(now))).thenReturn(reconnectedUnified);

        var result = service.connect(new InstagramOAuthStateStore.Binding(seller, 3, InstagramConnectionMode.UNIFIED_LOGIN), "code");

        assertThat(result.status()).isEqualTo("CONNECTED");
        assertThat(result.mode()).isEqualTo(InstagramConnectionMode.UNIFIED_LOGIN);
        assertThat(result.activeEpoch()).isEqualTo(InstagramConnectionMode.UNIFIED_LOGIN);
        verify(api).subscribeUnified("17841401", "bisu");
        verify(store).directActivateUnified(any(), eq(profile), eq("bisu-cipher"), eq(token.expiresAt()), eq(false),
                eq("1234"), eq(InstagramApiClient.UNIFIED_SCOPES), eq(now));
        verify(store, never()).stageUnified(any(), any(), any(), any(), anyBoolean(), any(), anyList(), anyBoolean(), any());
        verify(events).publishEvent(new InstagramIntegrationService.InstagramConnected(seller));
    }

    @Test
    void activeLegacySellerCompletingUnifiedOAuthLandsInUnifiedPendingAndRequiresExplicitActivation() {
        when(api.exchangeUnifiedCode("code")).thenReturn(token);
        when(api.assignedAccounts(token.value())).thenReturn(List.of(profile));
        when(cipher.encrypt(token.value(), legacy.encryptionContext() + ":UNIFIED_LOGIN")).thenReturn("bisu-cipher");
        when(store.stageUnified(any(), eq(profile), eq("bisu-cipher"), eq(token.expiresAt()), eq(false),
                eq("1234"), eq(InstagramApiClient.UNIFIED_SCOPES), eq(true), eq(now))).thenReturn(legacy);

        var result = service.connect(new InstagramOAuthStateStore.Binding(seller, 3, InstagramConnectionMode.UNIFIED_LOGIN), "code");

        assertThat(result.status()).isEqualTo("CONNECTED");
        assertThat(result.mode()).isEqualTo(InstagramConnectionMode.INSTAGRAM_LOGIN);
        verify(store).stageUnified(any(), eq(profile), eq("bisu-cipher"), eq(token.expiresAt()), eq(false),
                eq("1234"), eq(InstagramApiClient.UNIFIED_SCOPES), eq(true), eq(now));
        verify(store, never()).directActivateUnified(any(), any(), any(), any(), anyBoolean(), any(), anyList(), any());
        verifyNoInteractions(events);
    }

    SellerIntegrationStore.Migration disconnectedMigration(String status,boolean identity) {
        return new SellerIntegrationStore.Migration(id,"bisu-cipher",now.plusSeconds(3600),false,"1234",InstagramApiClient.UNIFIED_SCOPES,
                "merchant","PROFESSIONAL",status,identity,now.minusSeconds(1),null,null,null,List.of(),"DISCONNECTED",now.minusSeconds(100));
    }

    SellerIntegrationStore.Migration migration(String status,boolean identity,Instant webhook) {
        return new SellerIntegrationStore.Migration(id,"bisu-cipher",now.plusSeconds(3600),false,"1234",InstagramApiClient.UNIFIED_SCOPES,
                "merchant","PROFESSIONAL",status,identity,webhook,null,"legacy-cipher",now.plusSeconds(86400),InstagramApiClient.SCOPES,"CONNECTED",now.minusSeconds(100));
    }
    static void assertReason(Runnable action,String reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getReason()).isEqualTo(reason));
    }
    String activationMessage() {
        return activationLogs.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(message->message.contains("event=instagram_unified_activate"))
                .findFirst().orElseThrow();
    }
}
