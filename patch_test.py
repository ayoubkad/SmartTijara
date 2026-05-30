with open('api-gateway/src/test/java/com/smarttijara/webhook/InternalChatControllerTest.java', 'r') as f:
    c = f.read()

c = c.replace('FailedAgentReplyService failedAgentReplyService;', 'FailedAgentReplyService failedAgentReplyService; @Mock com.smarttijara.webhook.LiveChatDebouncer liveChatDebouncer;')
c = c.replace('new InternalChatController(evolutionApiService, objectMapper, sellerService, conversationService, conversationHistoryService, failedAgentReplyService, taskExecutor);', 'new InternalChatController(evolutionApiService, objectMapper, sellerService, conversationService, conversationHistoryService, failedAgentReplyService, liveChatDebouncer, taskExecutor);')

c = c.replace('new InternalChatController.LogMessageRequest(sellerId, phone, "HUMAN", "test", "msg123", Instant.now(), null);', 'new InternalChatController.LogMessageRequest(sellerId, phone, "HUMAN", "test", "msg123", Instant.now(), null, null);')

with open('api-gateway/src/test/java/com/smarttijara/webhook/InternalChatControllerTest.java', 'w') as f:
    f.write(c)
