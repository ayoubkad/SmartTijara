package com.smarttijara.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.auth.EvolutionOnboardingClient.InstanceConnectionState;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

@ExtendWith(MockitoExtension.class)
class WhatsAppHealthCheckJobTest {

    @Mock private SellerRepository sellerRepository;
    @Mock private EvolutionOnboardingClient evolutionOnboardingClient;
    @Mock private SellerPersistenceService sellerPersistenceService;
    @Mock private WhatsAppHealthCheckRunLock runLock;

    private MeterRegistry meterRegistry;
    private WhatsAppHealthCheckJob job;
    private WhatsAppHealthCheckProperties properties;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        properties = new WhatsAppHealthCheckProperties(100, 1_000, 32, Duration.ZERO, Duration.ofMinutes(10));
        when(runLock.tryAcquire(properties.lockAtMostFor())).thenReturn(Optional.of("test-lease"));
        job = new WhatsAppHealthCheckJob(
                sellerRepository,
                evolutionOnboardingClient,
                sellerPersistenceService,
                runLock,
                properties,
                Runnable::run,
                meterRegistry
        );
    }

    @Test
    void runHealthCheckMarksSellerDisconnectedWhenEvolutionReturnsFalse() {
        UUID sellerId = UUID.randomUUID();
        WhatsAppConnectionTarget target = new WhatsAppConnectionTarget(sellerId, "instance-" + sellerId);

        when(sellerRepository.findWhatsAppConnectionTargets(
                any(), isNull(), any(Pageable.class))).thenReturn(List.of(target));
        when(evolutionOnboardingClient.getInstanceConnectionState("instance-" + sellerId))
                .thenReturn(InstanceConnectionState.DISCONNECTED);

        job.runHealthCheckSafetyNet();

        verify(sellerPersistenceService).markSellerDisconnected(sellerId);
        verify(runLock).release("test-lease");
    }

    @Test
    void runHealthCheckDoesNotMarkDisconnectedWhenEvolutionReturnsTrue() {
        UUID sellerId = UUID.randomUUID();
        WhatsAppConnectionTarget target = new WhatsAppConnectionTarget(sellerId, "instance-" + sellerId);

        when(sellerRepository.findWhatsAppConnectionTargets(
                any(), isNull(), any(Pageable.class))).thenReturn(List.of(target));
        when(evolutionOnboardingClient.getInstanceConnectionState("instance-" + sellerId))
                .thenReturn(InstanceConnectionState.CONNECTED);

        job.runHealthCheckSafetyNet();

        verify(sellerPersistenceService, never()).markSellerDisconnected(sellerId);
    }

    @Test
    void runHealthCheckDoesNotDisconnectWhenEvolutionStateIsUnknown() {
        UUID sellerId = UUID.randomUUID();
        WhatsAppConnectionTarget target = new WhatsAppConnectionTarget(sellerId, "instance-" + sellerId);

        when(sellerRepository.findWhatsAppConnectionTargets(
                any(), isNull(), any(Pageable.class))).thenReturn(List.of(target));
        when(evolutionOnboardingClient.getInstanceConnectionState("instance-" + sellerId))
                .thenReturn(InstanceConnectionState.UNKNOWN);

        job.runHealthCheckSafetyNet();

        verify(sellerPersistenceService, never()).markSellerDisconnected(sellerId);
    }

    @Test
    void runHealthCheckSkipsWorkWhenAnotherReplicaOwnsTheLease() {
        when(runLock.tryAcquire(properties.lockAtMostFor())).thenReturn(Optional.empty());

        job.runHealthCheckSafetyNet();

        verify(sellerRepository, never()).findWhatsAppConnectionTargets(any(), any(), any(Pageable.class));
    }
}
