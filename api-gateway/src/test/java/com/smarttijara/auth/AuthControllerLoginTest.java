package com.smarttijara.auth;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = AuthController.class, properties = {
        "smarttijara.security.jwt.secret=test-secret-test-secret-test-secret-test-secret",
        "smarttijara.security.internal-api.secret=test-internal-secret-test-internal-secret",
        "smarttijara.security.auth-cookie-secure=true"
})
@AutoConfigureMockMvc(addFilters = false)
class AuthControllerLoginTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private AuthService authService;

    @MockBean
    private SellerService sellerService;

    @MockBean
    private com.smarttijara.exception.ApiProblemFactory apiProblemFactory;

    @MockBean
    private org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate;
 
    @MockBean
    private com.smarttijara.config.EvolutionApiProperties evolutionApiProperties;
 
    @MockBean
    private com.smarttijara.security.ApiProblemResponseWriter apiProblemResponseWriter;

    @MockBean
    private com.smarttijara.security.JwtUtils jwtUtils;

    @MockBean
    private com.smarttijara.security.PublicRouteMatcher publicRouteMatcher;

    @MockBean
    private com.smarttijara.config.GatewaySecurityProperties gatewaySecurityProperties;

    @MockBean
    private io.micrometer.core.instrument.MeterRegistry meterRegistry;

    @MockBean
    private com.smarttijara.config.RateLimitProperties rateLimitProperties;

    @MockBean
    private com.smarttijara.security.SellerPlanResolver sellerPlanResolver;

    @MockBean
    private java.time.Clock clock;

    @MockBean
    private com.smarttijara.auth.SellerRepository sellerRepository;

    @MockBean
    private org.springframework.data.jpa.mapping.JpaMetamodelMappingContext jpaMappingContext;

    @Test
    @DisplayName("POST /api/auth/login returns onboarding redirect for incomplete seller")
    void loginReturnsPendingOnboardingPayload() throws Exception {
        UUID sellerId = UUID.randomUUID();
        when(authService.login(any())).thenReturn(new AuthDTOs.AuthResponse(
                "jwt-token",
                sellerId,
                "Test Seller",
                AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING,
                "/auth/onboarding"
        ));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "seller@example.com",
                                  "password": "password123"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").doesNotExist())
                .andExpect(jsonPath("$.sessionMarker").value(matchesPattern("s1_[0-9a-f]{32}")))
                .andExpect(content().string(not(containsString("jwt-token"))))
                .andExpect(jsonPath("$.sellerId").value(sellerId.toString()))
                .andExpect(jsonPath("$.name").value("Test Seller"))
                .andExpect(jsonPath("$.whatsappProvisioningStatus").value("PENDING_ONBOARDING"))
                .andExpect(jsonPath("$.redirectTo").value("/auth/onboarding"))
                .andExpect(header().string("Set-Cookie", containsString("jwt=jwt-token")))
                .andExpect(header().string("Set-Cookie", containsString("HttpOnly")))
                .andExpect(header().string("Set-Cookie", containsString("Secure")));

        verify(authService).login(any(AuthDTOs.LoginRequest.class));
    }
}
