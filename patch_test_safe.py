import re

with open('api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java', 'r') as f:
    content = f.read()

import_statement = "import static org.mockito.Mockito.lenient;\nimport org.springframework.data.redis.core.SessionCallback;\n"
if "import static org.mockito.Mockito.lenient;" not in content:
    content = content.replace("import static org.mockito.Mockito.when;", "import static org.mockito.Mockito.when;\n" + import_statement)

# Replace when(execute) with lenient().when
setup_mock = '''
        lenient().when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return callback.execute(redisTemplate);
        });
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
'''
content = content.replace('when(redisTemplate.opsForValue()).thenReturn(valueOperations);', setup_mock)

# Find the last brace and insert the test
test_method = """

    @Test
    void ignoresQrCodeErrorPayloadWithoutExceptions() throws Exception {
        JsonNode rawWebhook = OBJECT_MAPPER.readTree(\"\"\"
                {
                  "event": "qrcode.updated",
                  "data": {
                    "message": "QR code limit reached, please login again",
                    "statusCode": 500
                  }
                }
                \"\"\");
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload("qrcode.updated", instanceName, "apikey", null);

        messageProcessingService.processIncomingMessage(sellerId, payload, rawWebhook);

        verify(redisTemplate, never()).opsForValue();
    }
}"""
content = re.sub(r'}\s*$', test_method, content)

with open('api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java', 'w') as f:
    f.write(content)
