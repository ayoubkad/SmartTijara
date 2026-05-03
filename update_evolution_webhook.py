import re
import os

payload_path = "api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java"
controller_path = "api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java"
service_path = "api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java"

with open(payload_path, "r") as f:
    payload_content = f.read()

payload_content = payload_content.replace(
    """    public record WebhookMessage(
            MessageKey key,
            String pushName,
            MessageContent message
    ) {
    }""",
    """    public record WebhookMessage(
            MessageKey key,
            String pushName,
            MessageContent message,
            String status
    ) {
    }"""
)

with open(payload_path, "w") as f:
    f.write(payload_content)

with open(controller_path, "r") as f:
    controller_content = f.read()

if "log.info(\"📩 Webhook received for seller" not in controller_content:
    controller_content = controller_content.replace(
        "messageProcessingService.processIncomingMessage(sellerId, payload);",
        "log.info(\"📩 Webhook received for seller [{}]. Event: {}\", sellerId, payload != null ? payload.event() : null);\n        messageProcessingService.processIncomingMessage(sellerId, payload);"
    )

with open(controller_path, "w") as f:
    f.write(controller_content)

print("Update script completed successfully.")
