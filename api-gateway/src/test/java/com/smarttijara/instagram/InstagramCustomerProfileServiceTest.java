package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.conversation.ConversationService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class InstagramCustomerProfileServiceTest {

    private InstagramApiClient api;
    private SellerIntegrationStore store;
    private InstagramIntegrationService integrationService;
    private Cloudinary cloudinary;
    private Uploader uploader;
    private ConversationRepository conversationRepository;
    private ConversationService conversationService;
    private PlatformTransactionManager transactionManager;
    private ExecutorService directExecutor;
    private InstagramCustomerProfileService service;

    private final UUID sellerId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final String igsid = "1234567890";

    @BeforeEach
    void setup() throws Exception {
        api = mock(InstagramApiClient.class);
        store = mock(SellerIntegrationStore.class);
        integrationService = mock(InstagramIntegrationService.class);
        cloudinary = mock(Cloudinary.class);
        uploader = mock(Uploader.class);
        when(cloudinary.uploader()).thenReturn(uploader);
        conversationRepository = mock(ConversationRepository.class);
        conversationService = mock(ConversationService.class);
        transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());

        // Use direct caller-runs executor for deterministic tests
        directExecutor = new java.util.concurrent.AbstractExecutorService() {
            private boolean shutdown;
            @Override public void shutdown() { shutdown = true; }
            @Override public List<Runnable> shutdownNow() { shutdown = true; return List.of(); }
            @Override public boolean isShutdown() { return shutdown; }
            @Override public boolean isTerminated() { return shutdown; }
            @Override public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit) { return true; }
            @Override public void execute(Runnable command) { command.run(); }
        };

        service = new InstagramCustomerProfileService(
                api, store, integrationService, cloudinary, conversationRepository,
                transactionManager, directExecutor
        );
        service.setConversationService(conversationService);
    }

    @Test
    void enrichCustomerProfileAsyncSuccess() throws Exception {
        var integration = new SellerIntegrationStore.Integration(
                UUID.randomUUID(), sellerId, "account-1", "my_store", "PROFESSIONAL",
                "ciphertext", Instant.now().plusSeconds(3600), List.of("instagram_basic"),
                "CONNECTED", 1L, Instant.now(), 1L, InstagramConnectionMode.UNIFIED_LOGIN, false
        );
        when(store.seller(sellerId)).thenReturn(Optional.of(integration));
        when(integrationService.call(eq(integration), any())).thenReturn(
                new CustomerProfile("Kenza Lahlou", "kenza_l", "https://lookaside.fbsbx.com/avatar.jpg")
        );

        when(uploader.upload(eq("https://lookaside.fbsbx.com/avatar.jpg"), any())).thenReturn(Map.of(
                "secure_url", "https://res.cloudinary.com/test/image/upload/smarttijara/avatars/seller/ig_1234567890.jpg",
                "public_id", "smarttijara/avatars/" + sellerId + "/ig_" + igsid
        ));

        Conversation conversation = new Conversation();
        conversation.setId(conversationId);
        conversation.setSellerId(sellerId);
        conversation.setChannel("INSTAGRAM");
        conversation.setProviderExternalId(igsid);
        when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(conversationRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.enrichCustomerProfileAsync(sellerId, conversationId, igsid);

        assertThat(conversation.getCustomerName()).isEqualTo("Kenza Lahlou");
        assertThat(conversation.getInstagramUsername()).isEqualTo("kenza_l");
        assertThat(conversation.getCustomerAvatarUrl()).isEqualTo("https://res.cloudinary.com/test/image/upload/smarttijara/avatars/seller/ig_1234567890.jpg");
        assertThat(conversation.getCustomerAvatarPublicId()).isEqualTo("smarttijara/avatars/" + sellerId + "/ig_" + igsid);
        assertThat(conversation.getProfileUpdatedAt()).isNotNull();

        verify(conversationRepository).save(conversation);
        verify(conversationService).publishProviderConversationUpdate(conversation);
    }

    @Test
    void enrichCustomerProfileAsyncUnsafeUrlDoesNotUploadToCloudinary() throws Exception {
        var integration = new SellerIntegrationStore.Integration(
                UUID.randomUUID(), sellerId, "account-1", "my_store", "PROFESSIONAL",
                "ciphertext", Instant.now().plusSeconds(3600), List.of("instagram_basic"),
                "CONNECTED", 1L, Instant.now(), 1L, InstagramConnectionMode.UNIFIED_LOGIN, false
        );
        when(store.seller(sellerId)).thenReturn(Optional.of(integration));
        when(integrationService.call(eq(integration), any())).thenReturn(
                new CustomerProfile("Hassan", "hassan_99", "https://127.0.0.1/private_avatar.jpg")
        );

        Conversation conversation = new Conversation();
        conversation.setId(conversationId);
        conversation.setSellerId(sellerId);
        when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(conversationRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.enrichCustomerProfileAsync(sellerId, conversationId, igsid);

        verifyNoInteractions(uploader);
        assertThat(conversation.getCustomerName()).isEqualTo("Hassan");
        assertThat(conversation.getInstagramUsername()).isEqualTo("hassan_99");
        assertThat(conversation.getCustomerAvatarUrl()).isNull();
        assertThat(conversation.getProfileUpdatedAt()).isNotNull();
        verify(conversationRepository).save(conversation);
    }

    @Test
    void enrichCustomerProfileAsyncEmptyProfileUpdatesTimestampOnly() throws Exception {
        var integration = new SellerIntegrationStore.Integration(
                UUID.randomUUID(), sellerId, "account-1", "my_store", "PROFESSIONAL",
                "ciphertext", Instant.now().plusSeconds(3600), List.of("instagram_basic"),
                "CONNECTED", 1L, Instant.now(), 1L, InstagramConnectionMode.UNIFIED_LOGIN, false
        );
        when(store.seller(sellerId)).thenReturn(Optional.of(integration));
        when(integrationService.call(eq(integration), any())).thenReturn(CustomerProfile.EMPTY);

        Conversation conversation = new Conversation();
        conversation.setId(conversationId);
        conversation.setSellerId(sellerId);
        when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(conversationRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.enrichCustomerProfileAsync(sellerId, conversationId, igsid);

        verifyNoInteractions(uploader);
        assertThat(conversation.getProfileUpdatedAt()).isNotNull();
        verify(conversationRepository).save(conversation);
        verifyNoInteractions(conversationService);
    }

    @Test
    void deleteAvatarAsyncDestroysImageInCloudinary() throws Exception {
        String publicId = "smarttijara/avatars/" + sellerId + "/ig_123";
        service.deleteAvatarAsync(publicId);

        verify(uploader).destroy(eq(publicId), eq(Map.of("resource_type", "image", "invalidate", true)));
    }

    @Test
    void cleanupAvatarsOnDisconnectDestroysAllAvatars() throws Exception {
        List<String> publicIds = List.of(
                "smarttijara/avatars/" + sellerId + "/ig_1",
                "smarttijara/avatars/" + sellerId + "/ig_2"
        );
        when(conversationRepository.findInstagramAvatarPublicIdsBySellerId(sellerId)).thenReturn(publicIds);

        service.cleanupAvatarsOnDisconnect(sellerId);

        verify(conversationRepository).clearInstagramAvatarsBySellerId(sellerId);
        verify(uploader).destroy(eq(publicIds.get(0)), eq(Map.of("resource_type", "image", "invalidate", true)));
        verify(uploader).destroy(eq(publicIds.get(1)), eq(Map.of("resource_type", "image", "invalidate", true)));
    }
}
