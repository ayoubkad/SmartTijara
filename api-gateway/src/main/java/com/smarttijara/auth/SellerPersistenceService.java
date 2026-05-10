package com.smarttijara.auth;

import com.smarttijara.common.PhoneNormalizer;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SellerPersistenceService {

    private final SellerRepository sellerRepository;
    private final PasswordEncoder passwordEncoder;

    @Transactional
    public Seller createSeller(UUID id, String name, String email, String rawPassword, String personalPhone) {
        Seller seller = new Seller();
        seller.setId(id);
        seller.setName(name);
        seller.setEmail(email);
        seller.setPassword(passwordEncoder.encode(rawPassword));
        seller.setPersonalPhone(PhoneNormalizer.normalizeMoroccan(personalPhone));
        return sellerRepository.saveAndFlush(seller);
    }

    @Transactional
    public void deleteSeller(UUID id) {
        sellerRepository.deleteById(id);
    }
}