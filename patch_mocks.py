import re

with open('api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java', 'r') as f:
    content = f.read()

import_statement = "import com.smarttijara.auth.SellerRepository;\nimport com.smarttijara.notification.SmsNotificationService;\n"
if "import com.smarttijara.auth.SellerRepository;" not in content:
    content = content.replace("import com.smarttijara.conversation.ConversationService;", "import com.smarttijara.conversation.ConversationService;\n" + import_statement)

mock_statement = '''
    @Mock
    private ConversationService conversationService;
    @Mock
    private SellerRepository sellerRepository;
    @Mock
    private SmsNotificationService smsNotificationService;
'''
content = content.replace('''
    @Mock
    private ConversationService conversationService;''', mock_statement)

with open('api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java', 'w') as f:
    f.write(content)
