package com.smarttijara.auth;

import java.util.UUID;

record NewSellerSpec(
        UUID id,
        String name,
        String email,
        String whatsappInstanceName
) {}
