package com.smarttijara.storage;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CloudinaryConversationMediaStorageTest {
    @Test void storesOnlyAuthenticatedAssetsUnderTheAttachmentIdentity() throws Exception {
        var cloudinary = mock(Cloudinary.class);
        var uploader = mock(Uploader.class);
        when(cloudinary.uploader()).thenReturn(uploader);
        UUID attachment = UUID.randomUUID();
        String reference = "smarttijara/conversations/" + attachment;
        when(uploader.upload(any(), anyMap())).thenReturn(Map.of("public_id", reference, "type", "authenticated"));
        var storage = new CloudinaryConversationMediaStorage(cloudinary);
        assertThat(storage.store(attachment, new byte[]{1,2,3}, "image/png")).isEqualTo(reference);
        var options = ArgumentCaptor.forClass(Map.class);
        verify(uploader).upload(any(), options.capture());
        assertThat(options.getValue()).containsEntry("type", "authenticated").containsEntry("overwrite", false)
                .containsEntry("format", "png").containsEntry("resource_type", "image")
                .containsEntry("timeout", 20_000).containsEntry("connect_timeout", 10_000)
                .containsEntry("connection_request_timeout", 5_000);
    }

    @Test void privateDownloadSignsAnActualExpirationWithoutANetworkCall() {
        var cloudinary = new Cloudinary(Map.of("cloud_name", "synthetic", "api_key", "synthetic-key", "api_secret", "synthetic-secret"));
        var storage = new CloudinaryConversationMediaStorage(cloudinary);
        Instant expiration = Instant.now().plusSeconds(300);
        String url = storage.read("smarttijara/conversations/" + UUID.randomUUID(), "image/jpeg", expiration);
        assertThat(url).startsWith("https://api.cloudinary.com/").contains("expires_at=" + expiration.getEpochSecond())
                .contains("type=authenticated").contains("signature=").doesNotContain("synthetic-secret");
    }

    @Test void refusesOtherAssetNamespacesAndExpiredAccess() {
        var cloudinary = mock(Cloudinary.class);
        var storage = new CloudinaryConversationMediaStorage(cloudinary);
        assertThatThrownBy(() -> storage.read("catalog/product", "image/png", Instant.now().plusSeconds(300)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.read("smarttijara/conversations/" + UUID.randomUUID(), "image/png", Instant.now().minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(cloudinary);
    }

    @Test void deletionIsScopedAndAlreadyMissingAssetsAreAccepted() throws Exception {
        var cloudinary = mock(Cloudinary.class);
        var uploader = mock(Uploader.class);
        when(cloudinary.uploader()).thenReturn(uploader);
        when(uploader.destroy(anyString(), anyMap())).thenReturn(Map.of("result", "ok"), Map.of("result", "not found"));
        var storage = new CloudinaryConversationMediaStorage(cloudinary);
        String reference = "smarttijara/conversations/" + UUID.randomUUID();
        storage.delete(reference);
        storage.delete(reference);
        verify(uploader, times(2)).destroy(eq(reference), eq(Map.of("resource_type", "image", "type", "authenticated", "invalidate", true,
                "timeout", 20_000, "connect_timeout", 10_000, "connection_request_timeout", 5_000)));
    }

    @Test void providerFailuresDoNotExposeKeysOrSignedUrls() throws Exception {
        var cloudinary = mock(Cloudinary.class);
        var uploader = mock(Uploader.class);
        when(cloudinary.uploader()).thenReturn(uploader);
        when(uploader.upload(any(), anyMap())).thenThrow(new java.io.IOException("access_token=secret"));
        var storage = new CloudinaryConversationMediaStorage(cloudinary);
        assertThatThrownBy(() -> storage.store(UUID.randomUUID(), new byte[]{1}, "image/png"))
                .isInstanceOf(IllegalStateException.class).hasMessage("MEDIA_STORAGE_FAILED").hasNoCause();
    }
}
