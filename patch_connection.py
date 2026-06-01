import re

with open('api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java', 'r') as f:
    content = f.read()

new_methods = """    private void handleConnectionUpdate(UUID sellerId, JsonNode rawWebhookNode) {
        if (isWhatsappConnection(rawWebhookNode)) {
            markWhatsappConnected(sellerId);
            return;
        }

        if (!isWhatsappDisconnection(rawWebhookNode)) {
            log.debug("connection.update without disconnection signal sellerId={}", sellerId);
            return;
        }

        markWhatsappDisconnected(sellerId);
    }

    private void markWhatsappConnected(UUID sellerId) {
        try {
            redisTemplate.execute(new org.springframework.data.redis.core.SessionCallback<java.util.List<Object>>() {
                @Override
                @SuppressWarnings("unchecked")
                public java.util.List<Object> execute(org.springframework.data.redis.core.RedisOperations operations) throws org.springframework.dao.DataAccessException {
                    operations.multi();
                    operations.opsForValue().set(WHATSAPP_STATUS_KEY_PREFIX + sellerId, "READY");
                    operations.delete(WHATSAPP_QRCODE_KEY_PREFIX + sellerId);
                    operations.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
                    operations.delete(WHATSAPP_SETTINGS_STATUS_CACHE_KEY_PREFIX + sellerId);
                    return operations.exec();
                }
            });
            log.info("WhatsApp connected successfully sellerId={}", sellerId);
        } catch (Exception exception) {
            log.warn("Failed to mark WhatsApp connected sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
        }
    }

    private static boolean isWhatsappConnection(JsonNode rawWebhookNode) {
        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            return false;
        }
        if (isConnectionNode(rawWebhookNode)) {
            return true;
        }
        return isConnectionNode(rawWebhookNode.path("data"));
    }

    private static boolean isConnectionNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return false;
        }

        JsonNode stateNode = node.get("state");
        if (stateNode != null && stateNode.isTextual()) {
            String state = stateNode.asText();
            if ("open".equalsIgnoreCase(state) || "CONNECTED".equalsIgnoreCase(state)) {
                return true;
            }
        }
        return false;
    }

"""

content = re.sub(r'    private void handleConnectionUpdate\(UUID sellerId, JsonNode rawWebhookNode\) \{.*?(?=    private void markWhatsappDisconnected)', new_methods, content, flags=re.DOTALL)

with open('api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java', 'w') as f:
    f.write(content)
