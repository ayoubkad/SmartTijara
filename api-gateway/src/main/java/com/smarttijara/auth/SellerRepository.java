package com.smarttijara.auth;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SellerRepository extends JpaRepository<Seller, UUID> {

    boolean existsByEmail(String email);

    Optional<Seller> findByEmail(String email);
}
