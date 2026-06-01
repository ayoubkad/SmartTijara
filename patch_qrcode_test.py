import re

with open('api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java', 'r') as f:
    content = f.read()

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

content = content.replace("}\n", test_method + "\n", 1)

with open('api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java', 'w') as f:
    f.write(content)
