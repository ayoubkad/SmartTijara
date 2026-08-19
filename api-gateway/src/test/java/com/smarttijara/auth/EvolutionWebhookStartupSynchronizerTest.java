package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.smarttijara.auth.AuthDTOs.WhatsAppProvisioningStatus;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class EvolutionWebhookStartupSynchronizerTest {

    @Mock
    private SellerRepository sellerRepository;

    @Mock
    private EvolutionInstanceWebhookConfigurer webhookConfigurer;

    private final Executor directExecutor = Runnable::run;

    private EvolutionWebhookStartupSynchronizer synchronizer;

    @BeforeEach
    void setUp() {
        synchronizer = new EvolutionWebhookStartupSynchronizer(
                sellerRepository,
                webhookConfigurer,
                directExecutor
        );
    }

    @Test
    void synchronizeAllConnectedInstancesConfiguresAllReadySellers() {
        UUID seller1 = UUID.randomUUID();
        UUID seller2 = UUID.randomUUID();

        List<WhatsAppConnectionTarget> batch1 = List.of(
                new WhatsAppConnectionTarget(seller1, "instance-1"),
                new WhatsAppConnectionTarget(seller2, "instance-2")
        );

        when(sellerRepository.findWhatsAppConnectionTargets(eq(WhatsAppProvisioningStatus.READY), isNull(), any()))
                .thenReturn(batch1);

        int count = synchronizer.synchronizeAllConnectedInstances();

        assertThat(count).isEqualTo(2);
        verify(webhookConfigurer).configureForStableConnection("instance-1", seller1);
        verify(webhookConfigurer).configureForStableConnection("instance-2", seller2);
    }

    @Test
    void synchronizeAllConnectedInstancesHandlesEmptyList() {
        when(sellerRepository.findWhatsAppConnectionTargets(eq(WhatsAppProvisioningStatus.READY), isNull(), any()))
                .thenReturn(List.of());

        int count = synchronizer.synchronizeAllConnectedInstances();

        assertThat(count).isEqualTo(0);
        verifyNoInteractions(webhookConfigurer);
    }

    @Test
    void synchronizeAllConnectedInstancesContinuesOnSingleFailure() {
        UUID seller1 = UUID.randomUUID();
        UUID seller2 = UUID.randomUUID();

        List<WhatsAppConnectionTarget> batch1 = List.of(
                new WhatsAppConnectionTarget(seller1, "instance-1"),
                new WhatsAppConnectionTarget(seller2, "instance-2")
        );

        when(sellerRepository.findWhatsAppConnectionTargets(eq(WhatsAppProvisioningStatus.READY), isNull(), any()))
                .thenReturn(batch1);

        doThrow(new RuntimeException("Connection error"))
                .when(webhookConfigurer).configureForStableConnection("instance-1", seller1);

        int count = synchronizer.synchronizeAllConnectedInstances();

        // 1 succeeded despite the other failing
        assertThat(count).isEqualTo(1);
        verify(webhookConfigurer).configureForStableConnection("instance-1", seller1);
        verify(webhookConfigurer).configureForStableConnection("instance-2", seller2);
    }

    @Test
    void onApplicationReadyTriggersAsyncSynchronization() {
        UUID seller1 = UUID.randomUUID();
        List<WhatsAppConnectionTarget> batch1 = List.of(
                new WhatsAppConnectionTarget(seller1, "instance-1")
        );

        when(sellerRepository.findWhatsAppConnectionTargets(eq(WhatsAppProvisioningStatus.READY), isNull(), any()))
                .thenReturn(batch1);

        synchronizer.onApplicationReady();

        verify(webhookConfigurer).configureForStableConnection("instance-1", seller1);
    }
}
