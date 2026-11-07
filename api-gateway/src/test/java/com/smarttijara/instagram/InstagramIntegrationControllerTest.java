package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smarttijara.security.AuthenticatedSeller;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class InstagramIntegrationControllerTest {
    private final UUID sellerId=UUID.randomUUID();
    private final InstagramIntegrationService service=mock(InstagramIntegrationService.class);
    private final Logger controllerLogger=(Logger)LoggerFactory.getLogger(InstagramIntegrationController.class);
    private final ListAppender<ILoggingEvent> activationLogs=new ListAppender<>();
    private InstagramIntegrationController controller;

    @BeforeEach void setup() {
        activationLogs.start();
        controllerLogger.addAppender(activationLogs);
        controller=new InstagramIntegrationController(service,mock(InstagramOAuthStateStore.class),mock(SellerIntegrationStore.class),
                mock(InstagramApiClient.class),mock(InstagramProperties.class));
    }

    @AfterEach void removeActivationLogs() {
        controllerLogger.detachAppender(activationLogs);
        activationLogs.stop();
    }

    @Test void successfulActivationLogsSellerAndOutcome() {
        var view=new InstagramIntegrationService.View(true,"CONNECTED",UUID.randomUUID(),"17841401","merchant","PROFESSIONAL",
                null,List.of(),"v26.0",false,InstagramConnectionMode.UNIFIED_LOGIN,true,null);
        when(service.activateUnified(sellerId)).thenReturn(view);

        assertThat(controller.activate(principal())).isSameAs(view);

        verify(service).activateUnified(sellerId);
        assertThat(activationMessage()).contains("seller_id="+sellerId,"outcome=success reason=activated layer=controller status=200");
    }

    @Test void failedActivationLogsSafeReasonAndRethrowsTheOriginalFailure() {
        var failure=new InstagramApiException(190,0,InstagramApiException.FailureCategory.PROVIDER_ERROR,400,
                InstagramApiException.TransportCause.NONE,"private-provider-token");
        when(service.activateUnified(sellerId)).thenThrow(failure);

        assertThatThrownBy(()->controller.activate(principal())).isSameAs(failure);

        assertThat(activationMessage()).contains("seller_id="+sellerId,"outcome=failure reason=provider_error layer=controller status=500")
                .doesNotContain("private-provider-token");
    }

    @Test void callbackWithDirectlyActivatedUnifiedRedirectsWithConnectedOutcome() {
        var binding = new InstagramOAuthStateStore.Binding(sellerId, 3, InstagramConnectionMode.UNIFIED_LOGIN);
        var states = mock(InstagramOAuthStateStore.class);
        when(states.consume("state-123", "cookie-123")).thenReturn(binding);
        var props = mock(InstagramProperties.class);
        when(props.getSettingsUri()).thenReturn("http://localhost:3000/dashboard/settings");
        when(props.getRedirectUri()).thenReturn("http://localhost:8080/api/integrations/instagram/callback");
        var activeUnified = new SellerIntegrationStore.Integration(UUID.randomUUID(), sellerId, "17841401", "merchant", "PROFESSIONAL",
                "bisu-cipher", null, List.of(), "CONNECTED", 4, null, 1, InstagramConnectionMode.UNIFIED_LOGIN, true);
        when(service.connect(binding, "valid-code")).thenReturn(activeUnified);
        var ctrl = new InstagramIntegrationController(service, states, mock(SellerIntegrationStore.class), mock(InstagramApiClient.class), props);

        var response = ctrl.callback("state-123", "valid-code", null, "cookie-123");
        assertThat(response.getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.SEE_OTHER);
        assertThat(response.getHeaders().getLocation()).isEqualTo(java.net.URI.create("http://localhost:3000/dashboard/settings?instagram=connected"));
    }

    private AuthenticatedSeller principal() {
        return new AuthenticatedSeller(sellerId,"synthetic-owner",Set.of("SELLER"));
    }

    private String activationMessage() {
        return activationLogs.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(message->message.contains("event=instagram_unified_activate"))
                .findFirst().orElseThrow();
    }
}