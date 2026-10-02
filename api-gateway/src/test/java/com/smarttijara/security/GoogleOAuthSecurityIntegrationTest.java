package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.AuthController;
import com.smarttijara.auth.AuthDTOs;
import com.smarttijara.auth.AuthService;
import com.smarttijara.auth.GoogleIdentityService;
import com.smarttijara.auth.GoogleOAuthFailureHandler;
import com.smarttijara.auth.GoogleOAuthSuccessHandler;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.auth.SellerService;
import com.smarttijara.config.GatewaySecurityProperties;
import com.smarttijara.config.GoogleOAuthConfiguration;
import com.smarttijara.config.SecurityConfig;
import com.smarttijara.exception.ApiProblemFactory;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

/** Exercises the production filter chain without Google, Redis, or database network calls. */
@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(classes = GoogleOAuthSecurityIntegrationTest.TestConfiguration.class)
@TestPropertySource(properties = {
        "smarttijara.oauth.google.client-id=test-google-client",
        "smarttijara.oauth.google.client-secret=test-google-secret",
        "smarttijara.oauth.google.frontend-url=http://localhost:3000"
})
class GoogleOAuthSecurityIntegrationTest {
    private static final UUID SELLER_ID = UUID.fromString("8d7886f4-33ec-41cf-bad1-905f1ec5036d");
    @Autowired private WebApplicationContext context;
    @Autowired private JwtUtils jwtUtils;
    @Autowired private SellerRepository sellerRepository;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private AuthService authService;
    @Autowired private GoogleIdentityService googleIdentityService;
    @Autowired private TemporaryOAuth2AuthorizationRequestRepository authorizationRequests;
    @Autowired private ClientRegistrationRepository registrations;
    @Autowired private OAuth2AuthorizedClientRepository authorizedClients;
    @Autowired private SecurityFilterChain securityFilterChain;
    private MockMvc mvc;
    private Seller seller;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        reset(jwtUtils, sellerRepository, redisTemplate, authService, googleIdentityService);
        SecurityContextHolder.clearContext();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        seller = new Seller();
        seller.setId(SELLER_ID);
        seller.setName("Existing Seller");
        seller.setEmail("seller@example.com");
        seller.setGoogleSubject("stable-google-subject");
        seller.setPersonalPhone("+212612345678");
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        when(sellerRepository.findById(SELLER_ID)).thenReturn(Optional.of(seller));
        when(jwtUtils.decode("existing-smarttijara-jwt")).thenReturn(
                new AuthenticatedSeller(SELLER_ID, "seller@example.com", Set.of("SELLER")));
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(values);
        when(values.get(WhatsAppRedisStatePublisher.statusKey(SELLER_ID))).thenReturn("READY");
    }

    @Test
    void authorizationEntryUsesOnlyIdentityScopesAndTemporaryState() throws Exception {
        MvcResult result = mvc.perform(get("/oauth2/authorization/google").with(request -> {
                    request.setServerPort(8080); return request;
                }))
                .andExpect(status().isFound()).andReturn();
        String location = result.getResponse().getRedirectedUrl();
        var query = UriComponentsBuilder.fromUriString(location).build().getQueryParams();
        String scopes = UriUtils.decode(query.getFirst("scope"), StandardCharsets.UTF_8);
        assertThat(Arrays.asList(scopes.split(" "))).containsExactlyInAnyOrder("openid", "profile", "email");
        assertThat(query.getFirst("state")).isNotBlank();
        assertThat(UriUtils.decode(query.getFirst("redirect_uri"), StandardCharsets.UTF_8))
                .isEqualTo("http://localhost:8080/login/oauth2/code/google");
        assertThat(registrations.findByRegistrationId("google").getScopes())
                .containsExactlyInAnyOrder("openid", "profile", "email");
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(session).isNotNull();
        assertThat(session.getMaxInactiveInterval()).isEqualTo(300);
        assertThat(session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY)).isNull();
        MockHttpServletRequest stateRequest = new MockHttpServletRequest();
        stateRequest.setSession(session);
        stateRequest.setParameter("state", UriUtils.decode(query.getFirst("state"), StandardCharsets.UTF_8));
        assertThat(authorizationRequests.loadAuthorizationRequest(stateRequest)).isNotNull();
        verifyNoInteractions(googleIdentityService, authService);
    }

    @Test
    void oauthCallbackWithInvalidStateFailsWithoutCreatingSmarttijaraIdentity() throws Exception {
        MvcResult start = mvc.perform(get("/oauth2/authorization/google")).andReturn();
        MockHttpSession session = (MockHttpSession) start.getRequest().getSession(false);
        mvc.perform(get("/login/oauth2/code/google").session(session)
                        .param("code", "not-a-real-code").param("state", "incorrect-state"))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("http://localhost:3000/auth/login?error=google_auth_failed"));
        assertThat(session.isInvalid()).isTrue();
        verifyNoInteractions(googleIdentityService, authService);
    }

    @Test
    void deniedGoogleAuthorizationReturnsSafeFailureAndDestroysTemporarySession() throws Exception {
        MvcResult start = mvc.perform(get("/oauth2/authorization/google")).andReturn();
        String state = UriUtils.decode(UriComponentsBuilder.fromUriString(start.getResponse().getRedirectedUrl())
                .build().getQueryParams().getFirst("state"), StandardCharsets.UTF_8);
        MockHttpSession session = (MockHttpSession) start.getRequest().getSession(false);
        mvc.perform(get("/login/oauth2/code/google").session(session)
                        .param("error", "access_denied").param("state", state))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("http://localhost:3000/auth/login?error=google_auth_failed"));
        assertThat(session.isInvalid()).isTrue();
        verifyNoInteractions(googleIdentityService, authService);
    }

    @Test
    void protectedApisAndUnknownOauthProvidersRemainPrivate() throws Exception {
        for (String path : List.of("/api/products", "/api/conversations", "/oauth2/authorization/other",
                "/login/oauth2/code/other", "/api/auth/session", "/api/auth/profile")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void providerTokensAreNotSavedAndOAuthStillUsesNullSecurityContextRepository() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        var authentication = org.springframework.security.authentication.UsernamePasswordAuthenticationToken
                .authenticated("seller", null, List.of());
        var client = new OAuth2AuthorizedClient(registrations.findByRegistrationId("google"), "seller",
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "private-google-token",
                        Instant.now(), Instant.now().plusSeconds(300), Set.of("openid", "profile", "email")));
        authorizedClients.saveAuthorizedClient(client, authentication, request, new org.springframework.mock.web.MockHttpServletResponse());

        assertThat(authorizedClients.<OAuth2AuthorizedClient>loadAuthorizedClient("google", authentication, request)).isNull();
        assertThat(request.getSession(false)).isNull();
        List<Filter> filters = securityFilterChain.getFilters();
        Filter contextFilter = filters.stream().filter(SecurityContextHolderFilter.class::isInstance).findFirst().orElseThrow();
        Filter oauthFilter = filters.stream().filter(OAuth2LoginAuthenticationFilter.class::isInstance).findFirst().orElseThrow();
        assertThat(ReflectionTestUtils.getField(contextFilter, "securityContextRepository"))
                .isInstanceOf(NullSecurityContextRepository.class);
        assertThat(ReflectionTestUtils.getField(oauthFilter, "securityContextRepository"))
                .isInstanceOf(NullSecurityContextRepository.class);
        int redirectIndex = java.util.stream.IntStream.range(0, filters.size())
                .filter(i -> filters.get(i) instanceof OAuth2AuthorizationRequestRedirectFilter).findFirst().orElseThrow();
        int rateIndex = java.util.stream.IntStream.range(0, filters.size())
                .filter(i -> filters.get(i) instanceof RateLimitFilter).findFirst().orElseThrow();
        int loggingIndex = java.util.stream.IntStream.range(0, filters.size())
                .filter(i -> filters.get(i) instanceof RequestLoggingFilter).findFirst().orElseThrow();
        assertThat(rateIndex).isLessThan(redirectIndex);
        assertThat(loggingIndex).isLessThan(redirectIndex);
    }

    @Test
    void oidcSessionCannotAuthenticateSmarttijaraBusinessApis() throws Exception {
        var token = new OidcIdToken("google-id-token", Instant.now(), Instant.now().plusSeconds(300),
                java.util.Map.of("sub", "google-sub", "email", "seller@example.com"));
        var oidc = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_SELLER")), token);
        var securityContext = SecurityContextHolder.createEmptyContext();
        securityContext.setAuthentication(new OAuth2AuthenticationToken(oidc, oidc.getAuthorities(), "google"));
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, securityContext);

        mvc.perform(get("/api/products").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/conversations").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void existingJwtBearerAndCookieKeepSellerAndTenantIdentity() throws Exception {
        mvc.perform(get("/api/products").header("Authorization", "Bearer existing-smarttijara-jwt"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sellerId").value(SELLER_ID.toString()));
        mvc.perform(get("/api/conversations").cookie(jwtCookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sellerId").value(SELLER_ID.toString()));
        mvc.perform(get("/api/products").cookie(jwtCookie()).header("X-Tenant-Id", UUID.randomUUID()))
                .andExpect(status().isForbidden());
    }

    @Test
    void conversationStreamRequiresCookieOrExplicitBearerAndRejectsQueryOnlyAuthentication() throws Exception {
        mvc.perform(get("/api/conversations/stream").cookie(jwtCookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sellerId").value(SELLER_ID.toString()));
        mvc.perform(get("/api/conversations/stream").param("access_token", "existing-smarttijara-jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void sessionBootstrapReturnsMetadataWithoutExposingOrRenewingTheJwt() throws Exception {
        when(authService.getSession(SELLER_ID, "existing-smarttijara-jwt")).thenReturn(new AuthDTOs.AuthResponse(
                "existing-smarttijara-jwt", SELLER_ID, seller.getName(), seller.getWhatsAppStatus(), "/dashboard"));
        MvcResult result = mvc.perform(get("/api/auth/session").cookie(jwtCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").doesNotExist())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        assertThat(result.getResponse().getHeaders("Set-Cookie"))
                .noneMatch(value -> value.startsWith("jwt="));
        verify(authService).getSession(SELLER_ID, "existing-smarttijara-jwt");
    }

    @Test
    void missingPhoneBlocksBusinessApisAndAuthPromptDespiteReadyWhatsappCache() throws Exception {
        seller.setPersonalPhone(null);
        for (String path : List.of("/api/products", "/api/conversations", "/api/auth/prompt")) {
            mvc.perform(get(path).cookie(jwtCookie())).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("PHONE_COMPLETION_REQUIRED"))
                    .andExpect(jsonPath("$.redirect").value("/auth/phone"));
        }
        mvc.perform(get("/api/auth/profile").cookie(jwtCookie())).andExpect(status().isOk());
        mvc.perform(get("/api/auth/session").cookie(jwtCookie())).andExpect(status().isOk());
    }

    @Test
    void staleJwtForDeletedSellerCannotAccessProductsOrConversations() throws Exception {
        when(sellerRepository.findById(SELLER_ID)).thenReturn(Optional.empty());
        mvc.perform(get("/api/products").cookie(jwtCookie())).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/conversations").cookie(jwtCookie())).andExpect(status().isUnauthorized());
    }

    @Test
    void blankPhoneIsRejectedBeforeDomainUpdate() throws Exception {
        seller.setPersonalPhone(null);
        Cookie csrf = csrfCookie();
        mvc.perform(post("/api/auth/profile/phone").cookie(jwtCookie(), csrf).header("X-XSRF-TOKEN", csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"personalPhone\":\"   \"}"))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verify(authService, org.mockito.Mockito.never()).completePersonalPhone(any(), any());
    }

    @Test
    void phoneAndLogoutRequireCsrfAndAuthenticatedIdentity() throws Exception {
        seller.setPersonalPhone(null);
        mvc.perform(post("/api/auth/profile/phone").cookie(jwtCookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"personalPhone\":\"+212612345678\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout").cookie(jwtCookie())).andExpect(status().isForbidden());
        verifyNoInteractions(authService);

        Cookie csrf = csrfCookie();
        UUID suppliedOtherId = UUID.randomUUID();
        mvc.perform(post("/api/auth/profile/phone").cookie(jwtCookie(), csrf).header("X-XSRF-TOKEN", csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"personalPhone\":\"+212612345678\",\"userId\":\"" + suppliedOtherId + "\"}"))
                .andExpect(status().isOk());
        verify(authService).completePersonalPhone(SELLER_ID, "+212612345678");

        mvc.perform(post("/api/auth/logout").secure(true).cookie(jwtCookie(), csrf).header("X-XSRF-TOKEN", csrf.getValue()))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")))
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Secure")));
        mvc.perform(post("/api/auth/profile/phone").cookie(csrf).header("X-XSRF-TOKEN", csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"personalPhone\":\"+212612345678\"}"))
                .andExpect(status().isUnauthorized());
    }

    private Cookie csrfCookie() throws Exception {
        return mvc.perform(get("/api/auth/session").cookie(jwtCookie())).andReturn()
                .getResponse().getCookie("XSRF-TOKEN");
    }

    private static Cookie jwtCookie() { return new Cookie("jwt", "existing-smarttijara-jwt"); }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, GoogleOAuthConfiguration.class, GoogleOAuthSuccessHandler.class,
            GoogleOAuthFailureHandler.class, JwtAuthFilter.class, PublicRouteMatcher.class,
            GatewayAuthenticationEntryPoint.class, GatewayAccessDeniedHandler.class, ApiProblemResponseWriter.class,
            OnboardingStatusFilter.class, TenantContextEnrichmentFilter.class, RequestLoggingFilter.class})
    static class TestConfiguration {
        @Bean AuthController authController(AuthService auth, SellerService sellers) { return new AuthController(auth, sellers); }
        @Bean ProbeController probeController() { return new ProbeController(); }
        @Bean AuthService authService() { return mock(AuthService.class); }
        @Bean SellerService sellerService() { return mock(SellerService.class); }
        @Bean GoogleIdentityService googleIdentityService() { return mock(GoogleIdentityService.class); }
        @Bean JwtUtils jwtUtils() { return mock(JwtUtils.class); }
        @Bean SellerRepository sellerRepository() { return mock(SellerRepository.class); }
        @Bean StringRedisTemplate redisTemplate() { return mock(StringRedisTemplate.class); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean Clock clock() { return Clock.systemUTC(); }
        @Bean ApiProblemFactory apiProblemFactory(Clock clock) { return new ApiProblemFactory(clock); }
        @Bean MeterRegistry meterRegistry() { return new SimpleMeterRegistry(); }
        @Bean TenantCorsConfigurationSource cors() { return mock(TenantCorsConfigurationSource.class); }
        @Bean RateLimitFilter rateLimit() throws Exception { return passthrough(RateLimitFilter.class); }
        @Bean EvolutionWebhookSecurityFilter webhookSecurity() throws Exception { return passthrough(EvolutionWebhookSecurityFilter.class); }
        @Bean InternalServiceAuthenticationFilter internalSecurity() throws Exception { return passthrough(InternalServiceAuthenticationFilter.class); }
        @Bean GatewaySecurityProperties securityProperties() {
            return new GatewaySecurityProperties(List.of("POST:/api/auth/login", "POST:/api/auth/register",
                    "GET:/oauth2/authorization/google", "GET:/login/oauth2/code/google"),
                    "X-Tenant-Id", "X-Seller-Id", "X-Request-Id",
                    new GatewaySecurityProperties.InternalApiProperties("X-Internal-Secret", "test-secret"),
                    new GatewaySecurityProperties.JwtProperties("test-signing-secret", "smarttijara", "sellerId", "roles"),
                    new GatewaySecurityProperties.CorsProperties(10, Duration.ofMinutes(1), true,
                            List.of("GET", "POST"), List.of("Content-Type", "X-XSRF-TOKEN"), List.of("X-Request-Id"),
                            Duration.ofMinutes(1), List.of()));
        }

        private static <T extends Filter> T passthrough(Class<T> type) throws Exception {
            T filter = mock(type);
            doAnswer(invocation -> {
                ((FilterChain) invocation.getArgument(2)).doFilter((ServletRequest) invocation.getArgument(0),
                        (ServletResponse) invocation.getArgument(1));
                return null;
            }).when(filter).doFilter(any(), any(), any());
            return filter;
        }
    }

    @RestController
    static class ProbeController {
        @GetMapping({"/api/products", "/api/conversations", "/api/conversations/stream"})
        java.util.Map<String, String> protectedResource() {
            AuthenticatedSeller seller = AuthenticatedSellerResolver.currentSeller().orElseThrow();
            return java.util.Map.of("sellerId", seller.sellerId().toString());
        }
    }
}
