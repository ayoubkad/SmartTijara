package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class InstagramProductImageDeliveryTest {
    private final ProductRepository products = mock(ProductRepository.class);
    private final InstagramMediaUrlPolicy policy = mock(InstagramMediaUrlPolicy.class);
    private final InstagramProductImageDelivery delivery = new InstagramProductImageDelivery(products, policy);
    private final UUID seller = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();
    private final String cover = "https://res.cloudinary.com/synthetic/image/upload/green-caftan.png";
    private Product product;

    @BeforeEach void setup() {
        product = new Product();
        product.setId(productId);
        product.setSellerId(seller);
        product.setName("قفطان الأخضر");
        product.setPrice(new BigDecimal("1350.00"));
        product.setCoverImageUrl(cover);
        when(products.findBySellerIdAndId(seller, productId)).thenReturn(Optional.of(product));
        when(policy.download(cover, false)).thenReturn(new InstagramMediaUrlPolicy.Media(new byte[]{1,2,3}, "image/png", "png"));
    }

    @Test void preparesAnActualOwnedCatalogueImageWithItsValidatedMediaMetadata() {
        var image = delivery.prepare(seller, productId, cover);
        assertThat(image.productId()).isEqualTo(productId);
        assertThat(image.url()).isEqualTo(cover);
        assertThat(image.content()).contains("قفطان الأخضر", "1350.00 MAD");
        assertThat(image.mimeType()).isEqualTo("image/png");
        assertThat(image.sizeBytes()).isEqualTo(3);
        assertThat(image.toString()).doesNotContain(cover);
        delivery.verifyCurrent(seller, image);
        verify(policy, times(1)).download(cover, false);
    }

    @Test void rejectsCrossSellerAndNonCatalogueUrlsBeforeAnyDownload() {
        UUID otherSeller = UUID.randomUUID();
        when(products.findBySellerIdAndId(otherSeller, productId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> delivery.prepare(otherSeller, productId, cover)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> delivery.prepare(seller, productId, "https://res.cloudinary.com/other.png"))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(policy);
    }

    @Test void mediaFailureIsReportedWithoutPretendingAnImageWasSent() {
        when(policy.download(cover, false)).thenThrow(new InstagramMediaUrlPolicy.MediaFailure(
                InstagramMediaUrlPolicy.FailureReason.MEDIA_EXPIRED, false));
        assertThatThrownBy(() -> delivery.prepare(seller, productId, cover))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getReason()).isEqualTo("MEDIA_EXPIRED"));
    }

    @Test void aChangedCoverCannotBeSentAfterPreflightValidation() {
        var image = delivery.prepare(seller, productId, cover);
        product.setCoverImageUrl("https://res.cloudinary.com/replacement.png");
        assertThatThrownBy(() -> delivery.verifyCurrent(seller, image)).isInstanceOf(ResponseStatusException.class);
        verify(policy, times(1)).download(anyString(), anyBoolean());
    }

    @Test void aChangedPriceCannotBePresentedAsThePreflightPrice() {
        var image = delivery.prepare(seller, productId, cover);
        product.setPrice(new BigDecimal("1400.00"));
        assertThatThrownBy(() -> delivery.verifyCurrent(seller, image))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getReason()).isEqualTo("PRODUCT_IMAGE_CATALOG_CHANGED"));
        verify(policy, times(1)).download(anyString(), anyBoolean());
    }
}
