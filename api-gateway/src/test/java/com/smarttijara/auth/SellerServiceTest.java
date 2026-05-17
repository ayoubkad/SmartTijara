package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SellerServiceTest {

    @Test
    void getCustomPromptReturnsEmptyStringWhenSellerPromptIsNull() {
        UUID sellerId = UUID.randomUUID();
        Seller seller = new Seller();
        seller.setId(sellerId);
        SellerService sellerService = new SellerService(sellerRepositoryFor(seller, new AtomicReference<>()));

        String customPrompt = sellerService.getCustomPrompt(sellerId);

        assertThat(customPrompt).isEmpty();
    }

    @Test
    void updateCustomPromptTrimsAndSavesPrompt() {
        UUID sellerId = UUID.randomUUID();
        Seller seller = new Seller();
        seller.setId(sellerId);
        AtomicReference<Seller> savedSeller = new AtomicReference<>();
        SellerService sellerService = new SellerService(sellerRepositoryFor(seller, savedSeller));

        sellerService.updateCustomPrompt(sellerId, "  Speak in a friendly tone.  ");

        assertThat(seller.getCustomPrompt()).isEqualTo("Speak in a friendly tone.");
        assertThat(savedSeller.get()).isSameAs(seller);
    }

    @Test
    void updateCustomPromptStoresNullForBlankPrompt() {
        UUID sellerId = UUID.randomUUID();
        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setCustomPrompt("Mention Instagram.");
        AtomicReference<Seller> savedSeller = new AtomicReference<>();
        SellerService sellerService = new SellerService(sellerRepositoryFor(seller, savedSeller));

        sellerService.updateCustomPrompt(sellerId, "   ");

        assertThat(seller.getCustomPrompt()).isNull();
        assertThat(savedSeller.get()).isSameAs(seller);
    }

    private static SellerRepository sellerRepositoryFor(Seller seller, AtomicReference<Seller> savedSeller) {
        return (SellerRepository) Proxy.newProxyInstance(
                SellerRepository.class.getClassLoader(),
                new Class<?>[] { SellerRepository.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "findById" -> Optional.of(seller);
                    case "save" -> {
                        savedSeller.set((Seller) args[0]);
                        yield args[0];
                    }
                    case "toString" -> "SellerRepositoryTestDouble";
                    default -> throw new UnsupportedOperationException(method.toString());
                }
        );
    }
}
