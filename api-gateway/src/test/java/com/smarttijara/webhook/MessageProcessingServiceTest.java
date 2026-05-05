package com.smarttijara.webhook;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class MessageProcessingServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private AiServiceClient aiServiceClient;

    @Mock
    private EvolutionApiService evolutionApiService;

    @InjectMocks
    private MessageProcessingService service;

    @Captor
    private ArgumentCaptor<AiModels.ChatRequest> chatRequestCaptor;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void testProcessIncomingMessage() {
        UUID sellerId = UUID.randomUUID();
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload(
                "messages.upsert",
                "instance-1",
                "apikey",
                new EvolutionWebhookPayload.Data(
                        null,
                        new EvolutionWebhookPayload.MessageKey("msg-1", "1234567890@s.whatsapp.net", false),
                        new EvolutionWebhookPayload.MessageContent("Hello World", null),
                        null
                )
        );

        when(redisTemplate.hasKey(anyString())).thenReturn(false);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any())).thenReturn(true);
        when(aiServiceClient.chat(any())).thenReturn(new AiModels.ChatResponse("Reply from AI", "conv-1", List.of()));
        when(valueOperations.get(anyString())).thenReturn("StoreName");

        service.processIncomingMessage(sellerId, payload);

        verify(aiServiceClient).chat(chatRequestCaptor.capture());
        AiModels.ChatRequest req = chatRequestCaptor.getValue();
        assertEquals("1234567890", req.userId());
        assertEquals("Hello World", req.message());

        verify(evolutionApiService).sendTextMessage(eq(sellerId), eq("1234567890"), eq("Reply from AI"));
    }
}
