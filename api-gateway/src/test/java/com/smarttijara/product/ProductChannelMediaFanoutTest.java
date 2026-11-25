package com.smarttijara.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProductChannelMediaFanoutTest {

    @Test
    void textAndImagesStaySentWhenTheTrailingVideoFails() {
        UUID productId = UUID.randomUUID();
        var image = new OutboundProductMedia(productId, "image", "https://res.cloudinary.com/demo/image/upload/a.jpg",
                "image/jpeg", 100L, null, null, 0);
        var video = new OutboundProductMedia(productId, "video", "https://res.cloudinary.com/demo/video/upload/a.mp4",
                "video/mp4", 200L, "https://res.cloudinary.com/demo/video/upload/poster.jpg", 18.5, 1);
        var result = ProductChannelMediaFanout.send(List.of(image, video), new ProductChannelMediaFanout.Transport() {
            @Override
            public boolean sendText() {
                return true;
            }

            @Override
            public boolean sendAsset(OutboundProductMedia asset) {
                return "image".equals(asset.mediaType());
            }
        });
        assertThat(result.textSent()).isTrue();
        assertThat(result.assets()).extracting(ProductChannelMediaFanout.AssetResult::sent).containsExactly(true, false);
    }

    @Test
    void failedTextDoesNotSendAssets() {
        var image = new OutboundProductMedia(UUID.randomUUID(), "image", "https://res.cloudinary.com/demo/a.jpg",
                "image/jpeg", 10L, null, null, 0);
        var result = ProductChannelMediaFanout.send(List.of(image), new ProductChannelMediaFanout.Transport() {
            @Override
            public boolean sendText() {
                return false;
            }

            @Override
            public boolean sendAsset(OutboundProductMedia asset) {
                throw new IllegalStateException("should not send");
            }
        });
        assertThat(result.textSent()).isFalse();
        assertThat(result.assets()).isEmpty();
    }
}
