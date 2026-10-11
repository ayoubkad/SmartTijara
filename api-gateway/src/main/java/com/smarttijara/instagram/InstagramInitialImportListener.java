package com.smarttijara.instagram;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class InstagramInitialImportListener {
    private final InstagramMediaService media;
    @Async("webhookExecutor")
    @EventListener
    public void connected(InstagramIntegrationService.InstagramConnected event) {
        try { media.importMedia(event.sellerId(), false, null); }
        catch (RuntimeException e) { log.warn("event=instagram_initial_import_failed provider=INSTAGRAM seller_id={}", event.sellerId()); }
    }
}
