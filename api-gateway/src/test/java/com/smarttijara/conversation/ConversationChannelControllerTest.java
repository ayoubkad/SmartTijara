package com.smarttijara.conversation;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.security.AuthenticatedSeller;
import com.smarttijara.webhook.EvolutionApiService;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ConversationChannelControllerTest {
    private final UUID sellerId = UUID.randomUUID();
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ConversationService service = new ConversationService(conversations, mock(SellerRepository.class),
            mock(StringRedisTemplate.class), mock(EvolutionApiService.class), new ObjectMapper());
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var principal = new AuthenticatedSeller(sellerId, "fixture@example.test", Set.of("ROLE_SELLER"));
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        mvc = MockMvcBuilders.standaloneSetup(new ConversationController(service))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();
        when(conversations.findBySellerIdOrderByLastActivityDesc(eq(sellerId), any()))
                .thenAnswer(invocation -> Page.empty(invocation.getArgument(1)));
        when(conversations.findBySellerIdAndChannelOrderByLastActivityDescIdDesc(eq(sellerId), any(), any()))
                .thenAnswer(invocation -> Page.empty(invocation.getArgument(2)));
        when(conversations.findBySellerIdAndChannelAndStatusOrderByPriorityScoreDescLastActivityDescIdDesc(
                eq(sellerId), any(), any(), any())).thenAnswer(invocation -> Page.empty(invocation.getArgument(3)));
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"WHATSAPP", "INSTAGRAM"})
    void channelListKeepsThePageResponseAndAuthenticatedTenant(String channel) throws Exception {
        mvc.perform(get("/api/conversations").param("channel", channel))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.totalElements").value(0));
        verify(conversations).findBySellerIdAndChannelOrderByLastActivityDescIdDesc(
                sellerId, channel, PageRequest.of(0, 20));
    }

    @ParameterizedTest
    @ValueSource(strings = {"WHATSAPP", "INSTAGRAM"})
    void countsAcceptsTheSameChannelAndPreservesAllCountFields(String channel) throws Exception {
        mvc.perform(get("/api/conversations/counts").param("channel", channel))
                .andExpect(status().isOk()).andExpect(jsonPath("$.all").value(0))
                .andExpect(jsonPath("$.requiresAttention").value(0)).andExpect(jsonPath("$.hotLead").value(0))
                .andExpect(jsonPath("$.aiHandling").value(0)).andExpect(jsonPath("$.humanTaken").value(0))
                .andExpect(jsonPath("$.resolved").value(0)).andExpect(jsonPath("$.orderConfirmed").value(0));
        verify(conversations).countBySellerIdAndChannelGroupByStatus(sellerId, channel);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "instagram", "whatsapp", "FACEBOOK", "ALL", "INSTAGRAM ", "WHATSAPP,INSTAGRAM"})
    void providedInvalidOrBlankChannelIsBadRequestForListAndCounts(String channel) throws Exception {
        mvc.perform(get("/api/conversations").param("channel", channel)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/conversations/counts").param("channel", channel)).andExpect(status().isBadRequest());
        verifyNoInteractions(conversations);
    }

    @Test
    void omittedChannelKeepsLegacyMixedQueries() throws Exception {
        mvc.perform(get("/api/conversations")).andExpect(status().isOk());
        mvc.perform(get("/api/conversations/counts")).andExpect(status().isOk());
        verify(conversations).findBySellerIdOrderByLastActivityDesc(sellerId, PageRequest.of(0, 20));
        verify(conversations).countBySellerIdGroupByStatus(sellerId);
    }

    @Test
    void statusAndPaginationRemainPartOfTheFilteredDatabaseQuery() throws Exception {
        mvc.perform(get("/api/conversations").param("channel", "INSTAGRAM")
                .param("status", "HOT_LEAD").param("page", "2").param("size", "20"))
                .andExpect(status().isOk());
        verify(conversations).findBySellerIdAndChannelAndStatusOrderByPriorityScoreDescLastActivityDescIdDesc(
                sellerId, "INSTAGRAM", "HOT_LEAD", PageRequest.of(2, 20));
    }

    @Test
    void nullableInstagramPhoneAndSeparateExternalIdentityRemainValidJson() throws Exception {
        var conversation = new Conversation();
        conversation.setId(UUID.randomUUID());
        conversation.setSellerId(sellerId);
        conversation.setChannel("INSTAGRAM");
        conversation.setProviderExternalId("17841400000123456");
        conversation.setIntegrationId(UUID.randomUUID());
        conversation.setLastActivity(Instant.parse("2026-10-05T10:00:00Z"));
        when(conversations.findBySellerIdAndChannelOrderByLastActivityDescIdDesc(
                sellerId, "INSTAGRAM", PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(conversation), PageRequest.of(0, 20), 1));

        mvc.perform(get("/api/conversations").param("channel", "INSTAGRAM"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].channel").value("INSTAGRAM"))
                .andExpect(jsonPath("$.content[0].customerPhone").value(nullValue()))
                .andExpect(jsonPath("$.content[0].providerExternalId").value("17841400000123456"));
    }

    @Test
    void missingAuthenticatedSellerCannotReadEitherEndpoint() throws Exception {
        SecurityContextHolder.clearContext();
        mvc.perform(get("/api/conversations").param("channel", "INSTAGRAM")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/conversations/counts").param("channel", "WHATSAPP")).andExpect(status().isUnauthorized());
        verifyNoInteractions(conversations);
    }

    @Test
    void principalWithoutSellerIdCannotReadEitherEndpoint() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new AuthenticatedSeller(null, "fixture@example.test", Set.of("ROLE_SELLER")), null, List.of()));
        mvc.perform(get("/api/conversations")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/conversations/counts")).andExpect(status().isUnauthorized());
        verifyNoInteractions(conversations);
    }
}
