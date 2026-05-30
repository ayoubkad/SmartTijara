import re

with open('api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java', 'r') as f:
    content = f.read()

# 1. sendMessage
content = content.replace(
    'public ConversationDTOs.ConversationSummary sendMessage(UUID sellerId, UUID conversationId, String message) {',
    'public ConversationDTOs.ConversationSummary sendMessage(UUID sellerId, UUID conversationId, String message, String clientSideCorrelationId) {'
)

# In sendMessage, update appendHistory call
content = content.replace(
    '''        String messageId = appendHistory(
                conversation.getSellerId(),
                conversation.getCustomerPhone(),
                "HUMAN",
                message.trim(),
                null,
                null
        );''',
    '''        String messageId = appendHistory(
                conversation.getSellerId(),
                conversation.getCustomerPhone(),
                "HUMAN",
                message.trim(),
                null,
                null,
                clientSideCorrelationId
        );'''
)

# 2. appendHistory
content = content.replace(
    'public String appendHistory(UUID sellerId, String customerPhone, String role, String content, String messageId, Instant createdAt) {',
    'public String appendHistory(UUID sellerId, String customerPhone, String role, String content, String messageId, Instant createdAt, String clientSideCorrelationId) {'
)
content = content.replace(
    'return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, null);',
    'return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, clientSideCorrelationId, null);'
)

# 3. internal appendHistory
content = content.replace(
    '''    String appendHistory(
            UUID sellerId,
            String customerPhone,
            String role,
            String content,
            String messageId,
            Instant createdAt,
            @Nullable UUID conversationId
    ) {''',
    '''    String appendHistory(
            UUID sellerId,
            String customerPhone,
            String role,
            String content,
            String messageId,
            Instant createdAt,
            String clientSideCorrelationId,
            @Nullable UUID conversationId
    ) {'''
)

# In internal appendHistory, update publishMessage call
content = content.replace(
    '        publishMessage(sellerId, phone, conversationId, id, normalizedRole, content, created);',
    '        publishMessage(sellerId, phone, conversationId, id, normalizedRole, content, created, clientSideCorrelationId);'
)

# 4. publishMessage
content = content.replace(
    '''    private void publishMessage(
            UUID sellerId,
            String phone,
            @Nullable UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt
    ) {''',
    '''    private void publishMessage(
            UUID sellerId,
            String phone,
            @Nullable UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt,
            String clientSideCorrelationId
    ) {'''
)
content = content.replace(
    'runAfterCommit(() -> doPublishMessage(sellerId, phone, conversationId, id, role, content, createdAt));',
    'runAfterCommit(() -> doPublishMessage(sellerId, phone, conversationId, id, role, content, createdAt, clientSideCorrelationId));'
)

# 5. doPublishMessage
content = content.replace(
    '''    private void doPublishMessage(
            UUID sellerId,
            String phone,
            @Nullable UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt
    ) {''',
    '''    private void doPublishMessage(
            UUID sellerId,
            String phone,
            @Nullable UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt,
            String clientSideCorrelationId
    ) {'''
)
content = content.replace(
    'doPublishMessageForConversation(sellerId, phone, conversationId, id, role, content, createdAt);',
    'doPublishMessageForConversation(sellerId, phone, conversationId, id, role, content, createdAt, clientSideCorrelationId);'
)
content = content.replace(
    'doPublishMessageForConversation(sellerId, phone, foundConversationId, id, role, content, createdAt));',
    'doPublishMessageForConversation(sellerId, phone, foundConversationId, id, role, content, createdAt, clientSideCorrelationId));'
)

# 6. doPublishMessageForConversation
content = content.replace(
    '''    private void doPublishMessageForConversation(
            UUID sellerId,
            String phone,
            UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt
    ) {''',
    '''    private void doPublishMessageForConversation(
            UUID sellerId,
            String phone,
            UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt,
            String clientSideCorrelationId
    ) {'''
)

# The new ChatMessage instance
content = content.replace(
    'new ConversationDTOs.ChatMessage(id, normalizeRole(role), content, createdAt)',
    'new ConversationDTOs.ChatMessage(id, normalizeRole(role), content, createdAt, clientSideCorrelationId)'
)

# Ensure there are no other missing instances of `appendHistory` or `publishMessage` causing compilation errors.
content = content.replace(
    'return appendHistory(sellerId, customerPhone, role, content, null, null);',
    'return appendHistory(sellerId, customerPhone, role, content, null, null, null);'
)

# Fix toChatMessage
content = content.replace(
    'new ConversationDTOs.ChatMessage(StringUtils.hasText(id) ? id : null, role, content, createdAt)',
    'new ConversationDTOs.ChatMessage(StringUtils.hasText(id) ? id : null, role, content, createdAt, null)'
)
content = content.replace(
    'new ConversationDTOs.ChatMessage(null, "AI", rawEntry, null)',
    'new ConversationDTOs.ChatMessage(null, "AI", rawEntry, null, null)'
)

with open('api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java', 'w') as f:
    f.write(content)
