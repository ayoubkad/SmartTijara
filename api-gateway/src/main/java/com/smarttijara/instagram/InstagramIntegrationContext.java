package com.smarttijara.instagram;

import java.time.Clock;

record InstagramIntegrationContext(
        InstagramProperties properties,
        InstagramApiClient api,
        SellerIntegrationStore store,
        IntegrationTokenCipher cipher,
        Clock clock
) {}
