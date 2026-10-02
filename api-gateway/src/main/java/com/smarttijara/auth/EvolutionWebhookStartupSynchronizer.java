package com.smarttijara.auth;

import com.smarttijara.auth.AuthDTOs.WhatsAppProvisioningStatus;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * On startup, synchronizes all currently connected (READY) WhatsApp instances in Evolution API
 * to stable webhook events (omitting QRCODE_UPDATED). This permanently stops Evolution API
 * from streaming redundant QR code updates for already-bound instances.
 */
@Slf4j
@Component
public class EvolutionWebhookStartupSynchronizer {

    private static final int BATCH_SIZE = 50;

    private final SellerRepository sellerRepository;
    private final EvolutionInstanceWebhookConfigurer webhookConfigurer;
    private final Executor virtualThreadExecutor;

    @Autowired
    public EvolutionWebhookStartupSynchronizer(
            SellerRepository sellerRepository,
            EvolutionInstanceWebhookConfigurer webhookConfigurer,
            @Qualifier("virtualThreadExecutor") Executor virtualThreadExecutor
    ) {
        this.sellerRepository = sellerRepository;
        this.webhookConfigurer = webhookConfigurer;
        this.virtualThreadExecutor = virtualThreadExecutor;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        CompletableFuture.runAsync(this::synchronizeAllConnectedInstances, virtualThreadExecutor);
    }

    /**
     * Synchronizes webhook event subscriptions for all READY sellers.
     *
     * @return count of instances processed
     */
    public int synchronizeAllConnectedInstances() {
        log.info("Starting background synchronization of WhatsApp webhooks for all active sellers...");
        UUID afterId = null;
        int totalProcessed = 0;

        try {
            while (true) {
                List<WhatsAppConnectionTarget> targets = sellerRepository.findWhatsAppConnectionTargets(
                        WhatsAppProvisioningStatus.READY,
                        afterId,
                        PageRequest.of(0, BATCH_SIZE)
                );

                if (targets == null || targets.isEmpty()) {
                    break;
                }

                for (WhatsAppConnectionTarget target : targets) {
                    if (target != null && StringUtils.hasText(target.instanceName())) {
                        try {
                            webhookConfigurer.configureForStableConnection(target.instanceName(), target.sellerId());
                            totalProcessed++;
                        } catch (Exception ex) {
                            log.warn("Failed to synchronize stable webhook for sellerId={} instance={} errorType={}",
                                    target.sellerId(), target.instanceName(), ex.getClass().getSimpleName());
                        }
                    }
                }

                afterId = targets.get(targets.size() - 1).sellerId();
                if (targets.size() < BATCH_SIZE) {
                    break;
                }
            }

            log.info("Finished WhatsApp webhook synchronization: configured {} active instances for stable connection.",
                    totalProcessed);
        } catch (Exception ex) {
            log.error("Unexpected error during bulk WhatsApp webhook synchronization errorType={}", ex.getClass().getSimpleName());
        }

        return totalProcessed;
    }
}
