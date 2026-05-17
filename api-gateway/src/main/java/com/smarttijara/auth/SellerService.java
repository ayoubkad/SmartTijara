package com.smarttijara.auth;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class SellerService {

    private final SellerRepository sellerRepository;

    @Transactional(readOnly = true)
    public String getCustomPrompt(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));
        return seller.getCustomPrompt() == null ? "" : seller.getCustomPrompt();
    }

    @Transactional
    public void updateCustomPrompt(UUID sellerId, String customPrompt) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));
        seller.setCustomPrompt(normalizeCustomPrompt(customPrompt));
        sellerRepository.save(seller);
    }

    private static String normalizeCustomPrompt(String customPrompt) {
        if (!StringUtils.hasText(customPrompt)) {
            return null;
        }
        return customPrompt.trim();
    }
}
