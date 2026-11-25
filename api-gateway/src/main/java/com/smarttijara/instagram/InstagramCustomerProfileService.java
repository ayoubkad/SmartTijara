package com.smarttijara.instagram;

import com.cloudinary.Cloudinary;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.security.UrlSecurityValidator;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

@Slf4j
@Service
public class InstagramCustomerProfileService {

    private final InstagramApiClient api;
    private final SellerIntegrationStore store;
    private final InstagramIntegrationService integrationService;
    private final Cloudinary cloudinary;
    private final ConversationRepository conversationRepository;
    private final TransactionTemplate transactionTemplate;
    private final ExecutorService executor;

    @Lazy
    @Autowired
    private ConversationService conversationService;

    public InstagramCustomerProfileService(
            InstagramApiClient api,
            SellerIntegrationStore store,
            @Lazy InstagramIntegrationService integrationService,
            Cloudinary cloudinary,
            ConversationRepository conversationRepository,
            PlatformTransactionManager transactionManager,
            @Qualifier("virtualThreadExecutor") ExecutorService executor
    ) {
        this.api = api;
        this.store = store;
        this.integrationService = integrationService;
        this.cloudinary = cloudinary;
        this.conversationRepository = conversationRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.executor = executor;
    }

    public void setConversationService(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    public void enrichCustomerProfileAsync(UUID sellerId, UUID conversationId, String igsid) {
        if (sellerId == null || conversationId == null || !StringUtils.hasText(igsid)) {
            return;
        }

        executor.execute(() -> {
            try {
                var integration = store.seller(sellerId).orElse(null);
                if (integration == null || !"CONNECTED".equals(integration.status())) {
                    return;
                }

                CustomerProfile profile;
                try {
                    profile = integrationService.call(integration,
                            token -> api.fetchCustomerProfile(integration.mode(), igsid, token));
                } catch (Exception e) {
                    log.debug("event=instagram_customer_profile_enrichment_call_failed seller_id={} igsid={} error={}",
                            sellerId, igsid, e.getMessage());
                    return;
                }

                if (profile == null || profile.isEmpty()) {
                    transactionTemplate.executeWithoutResult(status -> {
                        conversationRepository.lockBySellerIdAndId(sellerId, conversationId).ifPresent(c -> {
                            c.setProfileUpdatedAt(Instant.now());
                            conversationRepository.save(c);
                        });
                    });
                    return;
                }

                String avatarUrl = null;
                String avatarPublicId = null;

                if (StringUtils.hasText(profile.profilePicUrl())
                        && UrlSecurityValidator.isSafePublicHttpsUrl(profile.profilePicUrl())) {
                    try {
                        String targetPublicId = "smarttijara/avatars/" + sellerId + "/ig_" + igsid;
                        Map<?, ?> uploadResult = cloudinary.uploader().upload(profile.profilePicUrl(), Map.of(
                                "public_id", targetPublicId,
                                "overwrite", true,
                                "resource_type", "image"
                        ));
                        if (uploadResult != null) {
                            avatarUrl = (String) uploadResult.get("secure_url");
                            avatarPublicId = (String) uploadResult.get("public_id");
                        }
                    } catch (Exception e) {
                        log.warn("event=instagram_avatar_upload_failed seller_id={} igsid={} error={}",
                                sellerId, igsid, e.getMessage());
                    }
                }

                final String finalAvatarUrl = avatarUrl;
                final String finalAvatarPublicId = avatarPublicId;

                transactionTemplate.executeWithoutResult(status -> {
                    conversationRepository.lockBySellerIdAndId(sellerId, conversationId).ifPresent(c -> {
                        boolean changed = false;
                        if (StringUtils.hasText(profile.name()) && !Objects.equals(c.getCustomerName(), profile.name())) {
                            c.setCustomerName(profile.name());
                            changed = true;
                        }
                        if (StringUtils.hasText(profile.username()) && !Objects.equals(c.getInstagramUsername(), profile.username())) {
                            c.setInstagramUsername(profile.username());
                            changed = true;
                        }
                        if (StringUtils.hasText(finalAvatarUrl) && !Objects.equals(c.getCustomerAvatarUrl(), finalAvatarUrl)) {
                            c.setCustomerAvatarUrl(finalAvatarUrl);
                            c.setCustomerAvatarPublicId(finalAvatarPublicId);
                            changed = true;
                        }
                        c.setProfileUpdatedAt(Instant.now());
                        Conversation saved = conversationRepository.save(c);

                        if (changed) {
                            log.info("event=instagram_customer_profile_enriched seller_id={} conversation_id={} username={} has_avatar={}",
                                    sellerId, conversationId, profile.username(), finalAvatarUrl != null);
                            if (conversationService != null) {
                                conversationService.publishProviderConversationUpdate(saved);
                            }
                        }
                    });
                });
            } catch (Exception e) {
                log.warn("event=instagram_customer_profile_enrichment_unhandled seller_id={} conversation_id={} error={}",
                        sellerId, conversationId, e.getMessage());
            }
        });
    }

    public void deleteAvatarAsync(String publicId) {
        if (!StringUtils.hasText(publicId)) {
            return;
        }
        executor.execute(() -> {
            try {
                cloudinary.uploader().destroy(publicId, Map.of("resource_type", "image", "invalidate", true));
                log.info("event=instagram_avatar_destroyed public_id={}", publicId);
            } catch (Exception e) {
                log.warn("event=instagram_avatar_destroy_failed public_id={} error={}", publicId, e.getMessage());
            }
        });
    }

    @Transactional
    public void cleanupAvatarsOnDisconnect(UUID sellerId) {
        if (sellerId == null) {
            return;
        }
        List<String> avatarPublicIds = conversationRepository.findInstagramAvatarPublicIdsBySellerId(sellerId);
        conversationRepository.clearInstagramAvatarsBySellerId(sellerId);

        if (avatarPublicIds != null && !avatarPublicIds.isEmpty()) {
            executor.execute(() -> {
                for (String publicId : avatarPublicIds) {
                    try {
                        cloudinary.uploader().destroy(publicId, Map.of("resource_type", "image", "invalidate", true));
                        log.info("event=instagram_avatar_destroyed_on_disconnect seller_id={} public_id={}", sellerId, publicId);
                    } catch (Exception e) {
                        log.warn("event=instagram_avatar_destroy_failed_on_disconnect seller_id={} public_id={} error={}",
                                sellerId, publicId, e.getMessage());
                    }
                }
            });
        }
    }
}
