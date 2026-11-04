package com.smarttijara.instagram;

import com.smarttijara.common.CustomerMessageSanitizer;
import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class InstagramProductImageDelivery {
    private final ProductRepository products;
    private final InstagramMediaUrlPolicy policy;

    public InstagramProductImageDelivery(ProductRepository products, InstagramMediaUrlPolicy policy) {
        this.products = products;
        this.policy = policy;
    }

    public record ProductImage(UUID productId, String url, String content, String mimeType, long sizeBytes) {
        @Override public String toString() { return "ProductImage[productId=" + productId + ",mimeType=" + mimeType + ",sizeBytes=" + sizeBytes + "]"; }
    }

    public ProductImage prepare(UUID sellerId, UUID productId, String requestedUrl) {
        var product = catalogProduct(sellerId, productId, requestedUrl);
        InstagramMediaUrlPolicy.Media media;
        try {
            media = policy.download(requestedUrl, false);
        } catch (InstagramMediaUrlPolicy.MediaFailure failure) {
            throw rejected(failure.retryable() ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY, failure.reason());
        }
        return new ProductImage(productId, requestedUrl, content(product), media.mimeType(), media.bytes().length);
    }

    public void verifyCurrent(UUID sellerId, ProductImage image) {
        if (image == null) throw rejected(HttpStatus.BAD_REQUEST, "INVALID_PRODUCT_IMAGE_REPLY");
        var product = catalogProduct(sellerId, image.productId(), image.url());
        if (!content(product).equals(image.content())) throw rejected(HttpStatus.CONFLICT, "PRODUCT_IMAGE_CATALOG_CHANGED");
    }

    private Product catalogProduct(UUID sellerId, UUID productId, String requestedUrl) {
        if (sellerId == null || productId == null || requestedUrl == null || requestedUrl.isBlank())
            throw rejected(HttpStatus.BAD_REQUEST, "INVALID_PRODUCT_IMAGE_REPLY");
        var product = products.findBySellerIdAndId(sellerId, productId)
                .orElseThrow(() -> rejected(HttpStatus.NOT_FOUND, "PRODUCT_IMAGE_UNAVAILABLE"));
        if (!sellerId.equals(product.getSellerId()) || !productId.equals(product.getId())
                || !requestedUrl.equals(product.getCoverImageUrl()) || product.getName() == null || product.getName().isBlank()
                || product.getPrice() == null || product.getPrice().signum() < 0)
            throw rejected(HttpStatus.BAD_REQUEST, "PRODUCT_IMAGE_CATALOG_MISMATCH");
        return product;
    }

    private static String content(Product product) {
        String name = product.getName().replaceAll("[\\p{Cc}\\p{Cf}]", " ").strip();
        if (name.length() > 255) name = name.substring(0, 255);
        return CustomerMessageSanitizer.forCustomer("Image produit : " + name + " — " + product.getPrice().toPlainString() + " MAD");
    }

    private static ResponseStatusException rejected(HttpStatus status, String reason) { return new ResponseStatusException(status, reason); }
}
