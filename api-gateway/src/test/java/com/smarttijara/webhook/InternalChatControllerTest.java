package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.SellerService;
import com.smarttijara.conversation.ConversationService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

@ExtendWith(MockitoExtension.class)
class InternalChatControllerTest {

    @Mock
    private EvolutionApiService evolutionApiService;
    @Mock
    private SellerService sellerService;
    @Mock
    private ConversationService conversationService;

    private InternalChatController internalChatController;

    @BeforeEach
    void setUp() {
        internalChatController = new InternalChatController(
                evolutionApiService,
                new ObjectMapper(),
                sellerService,
                conversationService
        );
    }

    @Test
    void sendReplyAlsoRecordsAiReplyInConversation() {
        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String agentReply = "Salam! Kayn stock daba.";

        ResponseEntity<Void> response = internalChatController.sendReply(
                new InternalChatController.SendReplyRequest(sellerId, phone, agentReply)
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(evolutionApiService).sendTextMessage(sellerId, "212600000000@s.whatsapp.net", agentReply);
        verify(conversationService).recordAiReply(sellerId, phone, agentReply);
    }
}
