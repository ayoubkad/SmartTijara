package com.smarttijara.config;

import com.smarttijara.security.CsrfCookieFilter;
import com.smarttijara.security.EvolutionWebhookSecurityFilter;
import com.smarttijara.security.GatewayAccessDeniedHandler;
import com.smarttijara.security.GatewayAuthenticationEntryPoint;
import com.smarttijara.security.InternalServiceAuthenticationFilter;
import com.smarttijara.security.JwtAuthFilter;
import com.smarttijara.security.PublicRouteMatcher;
import com.smarttijara.security.RateLimitFilter;
import com.smarttijara.security.RequestLoggingFilter;
import com.smarttijara.security.SpaCsrfTokenRequestHandler;
import com.smarttijara.security.TenantContextEnrichmentFilter;
import com.smarttijara.security.OnboardingStatusFilter;
import com.smarttijara.security.TenantCorsConfigurationSource;
import jakarta.servlet.DispatcherType;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.header.writers.StaticHeadersWriter;

@Configuration
@RequiredArgsConstructor
@EnableMethodSecurity
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final RateLimitFilter rateLimitFilter;
    private final RequestLoggingFilter requestLoggingFilter;
    private final TenantContextEnrichmentFilter tenantContextEnrichmentFilter;
    private final TenantCorsConfigurationSource tenantCorsConfigurationSource;
    private final PublicRouteMatcher publicRouteMatcher;
    private final GatewayAuthenticationEntryPoint gatewayAuthenticationEntryPoint;
    private final GatewayAccessDeniedHandler gatewayAccessDeniedHandler;
    private final EvolutionWebhookSecurityFilter evolutionWebhookSecurityFilter;
    private final InternalServiceAuthenticationFilter internalServiceAuthenticationFilter;
    private final OnboardingStatusFilter onboardingStatusFilter;

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(new SpaCsrfTokenRequestHandler())
                        .ignoringRequestMatchers(
                                "/error",
                                "/api/chat/webhook/**",
                                "/api/internal/**",
                                "/api/webhook/notify-seller"
                        ))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .rememberMe(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptionHandling -> exceptionHandling
                        .authenticationEntryPoint(gatewayAuthenticationEntryPoint)
                        .accessDeniedHandler(gatewayAccessDeniedHandler))
                .headers(headers -> {
                    headers.frameOptions(frame -> frame.deny());
                    headers.contentTypeOptions(Customizer.withDefaults());
                    headers.cacheControl(Customizer.withDefaults());
                    headers.httpStrictTransportSecurity(hsts -> hsts
                            .includeSubDomains(true)
                            .maxAgeInSeconds(31_536_000));
                    headers.referrerPolicy(referrer -> referrer
                            .policy(org.springframework.security.web.header.writers
                                    .ReferrerPolicyHeaderWriter.ReferrerPolicy
                                    .STRICT_ORIGIN_WHEN_CROSS_ORIGIN));
                    headers.permissionsPolicy(permissions -> permissions
                            .policy("camera=(), microphone=(), geolocation=()"));
                    headers.addHeaderWriter(new StaticHeadersWriter(
                            "Content-Security-Policy",
                            "default-src 'none'; frame-ancestors 'none'"));
                })
                .cors(cors -> cors.configurationSource(tenantCorsConfigurationSource))
                .authorizeHttpRequests(authz -> authz
                        .dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.ASYNC).permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/chat/webhook/**").permitAll()
                        .requestMatchers("/api/internal/**", "/api/webhook/notify-seller").permitAll()
                        .requestMatchers(publicRouteMatcher.asArray()).permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(requestLoggingFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(internalServiceAuthenticationFilter, RequestLoggingFilter.class)
                .addFilterAfter(evolutionWebhookSecurityFilter, InternalServiceAuthenticationFilter.class)
                .addFilterAfter(jwtAuthFilter, EvolutionWebhookSecurityFilter.class)
                .addFilterAfter(rateLimitFilter, JwtAuthFilter.class)
                .addFilterAfter(new CsrfCookieFilter(), RateLimitFilter.class)
                .addFilterAfter(tenantContextEnrichmentFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(onboardingStatusFilter, TenantContextEnrichmentFilter.class);

        return http.build();
    }
}
