package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smarttijara.security.AuthenticatedSeller;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class InstagramMessageMediaControllerTest {
    @Mock private InstagramMessageMediaService media;
    private InstagramMessageMediaController controller;
    private MockMvc http;
    private final UUID sellerId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID attachmentId = UUID.randomUUID();

    @BeforeEach void setup() {
        controller = new InstagramMessageMediaController(media);
        http = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(new ObjectMapper().registerModule(new JavaTimeModule())
                        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)))
                .build();
    }

    @AfterEach void clearAuthentication() { SecurityContextHolder.clearContext(); }

    @Test void authenticatedRouteUsesOnlyThePrincipalOwnerAndDisablesCaching() throws Exception {
        var principal = new AuthenticatedSeller(sellerId, "synthetic-owner", Set.of("SELLER"));
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, "unused", List.of()));
        Instant expiresAt = Instant.parse("2026-10-21T12:05:00Z");
        String temporaryUrl = "https://api.cloudinary.com/v1_1/synthetic/image/download?expires_at=1792584300";
        when(media.access(sellerId, conversationId, attachmentId)).thenReturn(new InstagramMessageMediaService.Access(temporaryUrl, expiresAt));
        http.perform(get("/api/conversations/{conversationId}/attachments/{attachmentId}/access", conversationId, attachmentId)
                        .queryParam("sellerId", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.url").value(temporaryUrl))
                .andExpect(jsonPath("$.expiresAt").value(expiresAt.toString()));
        verify(media).access(sellerId, conversationId, attachmentId);
        verifyNoMoreInteractions(media);
    }

    @Test void unauthenticatedAccessIsRejectedBeforeRepositoryOrStorageUse() throws Exception {
        http.perform(get("/api/conversations/{conversationId}/attachments/{attachmentId}/access", conversationId, attachmentId))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(media);
    }

    @Test void principalWithoutAnOwnedSellerCannotAccessAnAttachment() {
        assertThatThrownBy(() -> controller.access(new AuthenticatedSeller(null, "synthetic-owner", Set.of()), conversationId, attachmentId))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        verifyNoInteractions(media);
    }

    @Test void foreignOrUnknownAttachmentRetainsTheOwnerScopedNotFoundResponse() throws Exception {
        var principal = new AuthenticatedSeller(sellerId, "synthetic-owner", Set.of("SELLER"));
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, "unused", List.of()));
        when(media.access(sellerId, conversationId, attachmentId)).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));
        http.perform(get("/api/conversations/{conversationId}/attachments/{attachmentId}/access", conversationId, attachmentId))
                .andExpect(status().isNotFound());
        verify(media).access(sellerId, conversationId, attachmentId);
    }

    @Test void expiredMediaRetainsItsGoneResponseWithoutReturningAnAccessUrl() throws Exception {
        var principal = new AuthenticatedSeller(sellerId, "synthetic-owner", Set.of("SELLER"));
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, "unused", List.of()));
        when(media.access(sellerId, conversationId, attachmentId)).thenThrow(new ResponseStatusException(HttpStatus.GONE));
        http.perform(get("/api/conversations/{conversationId}/attachments/{attachmentId}/access", conversationId, attachmentId))
                .andExpect(status().isGone())
                .andExpect(content().string(""));
        verify(media).access(sellerId, conversationId, attachmentId);
    }

    @Test void attachmentJsonIncludesDeliveryUrlOnlyWhenPresent() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        UUID productId = UUID.randomUUID();
        var catalogAttachment = new InstagramMessageAttachment(
                attachmentId, 0, "image", "image", "READY", "image/jpeg", 12_345L, null, 1L, productId,
                "https://res.cloudinary.com/demo/image/upload/f_jpg,w_1080/p.jpg", null,
                "https://res.cloudinary.com/demo/image/upload/f_jpg,w_1080/p.jpg");
        var privateAttachment = new InstagramMessageAttachment(
                attachmentId, 0, "image", "image", "READY", "image/png", 12_345L, null, 1L, null,
                null, null, null);

        assertThat(mapper.writeValueAsString(catalogAttachment)).contains("\"deliveryUrl\":\"https://res.cloudinary.com/");
        assertThat(mapper.writeValueAsString(privateAttachment)).doesNotContain("deliveryUrl");
    }
}
