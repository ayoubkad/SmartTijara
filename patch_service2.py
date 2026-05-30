import re

with open('api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java', 'r') as f:
    content = f.read()

# 1. Update sendMessage signature and inner call to appendHistory
content = content.replace(
    'public ConversationDTOs.ConversationSummary sendMessage(UUID sellerId, UUID conversationId, String message) {',
    'public ConversationDTOs.ConversationSummary sendMessage(UUID sellerId, UUID conversationId, String message, String clientSideCorrelationId) {'
)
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

# 2. Update appendHistory signatures (there are 2)
# Public one:
content = content.replace(
    'public String appendHistory(UUID sellerId, String customerPhone, String role, String content, String messageId, Instant createdAt) {',
    'public String appendHistory(UUID sellerId, String customerPhone, String role, String content, String messageId, Instant createdAt, String clientSideCorrelationId) {'
)
content = content.replace(
    'return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, null);',
    'return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, clientSideCorrelationId, null);'
)

# Internal one:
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
content = content.replace(
    'publishMessage(sellerId, phone, conversationId, id, normalizedRole, content, created);',
    'publishMessage(sellerId, phone, conversationId, id, normalizedRole, content, created, clientSideCorrelationId);'
)

# Wait, there's another appendHistory:
content = content.replace(
    'private String appendHistory(UUID sellerId, String customerPhone, String role, String content) {',
    'private String appendHistory(UUID sellerId, String customerPhone, String role, String content) {'
)
content = content.replace(
    'return appendHistory(sellerId, customerPhone, role, content, null, null);',
    'return appendHistory(sellerId, customerPhone, role, content, null, null, null);'
)

# 3. Update publishMessage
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

# 4. Update doPublishMessage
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

# 5. Update doPublishMessageForConversation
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

# 6. Update ChatMessage constructors
content = content.replace(
    'new ConversationDTOs.ChatMessage(id, normalizeRole(role), content, createdAt)',
    'new ConversationDTOs.ChatMessage(id, normalizeRole(role), content, createdAt, clientSideCorrelationId)'
)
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
