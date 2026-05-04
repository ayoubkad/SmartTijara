Plan to fix the issue:

The objective is to fix the `api-gateway` processing of incoming Evolution API webhooks in `MessageProcessingService` to make sure it properly passes data to the FastAPI RAG agent and responds back on WhatsApp via Evolution API. The issue description states that the payload is ignored because it doesn't process the requests.

Actually, looking closely at `EvolutionWebhookController.java`, it does:
```java
messageProcessingService.processIncomingMessage(sellerId, payload);
```

Looking at `MessageProcessingService.java`:
```java
            if (payload == null || !"messages.upsert".equalsIgnoreCase(payload.event())) {
                String event = payload == null ? null : payload.event();
                log.debug("Ignoring unsupported webhook event sellerId={} event={}", sellerId, event);
                return;
            }
```

Then we look at `EvolutionWebhookPayload.java`:
```java
@JsonIgnoreProperties(ignoreUnknown = true)
public record EvolutionWebhookPayload(
        String event,
        String instance,
        @JsonProperty("apikey")
        @JsonAlias("apiKey")
        String apiKey,
        Data data
) {
```

Then look at `Data` and `WebhookMessage`:
```java
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Data(
            List<WebhookMessage> messages
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WebhookMessage(
            MessageKey key,
            String pushName,
            MessageContent message,
            String status
    ) {
    }
```

And in `MessageProcessingService.java`, there are these checks:
```java
                if (StringUtils.hasText(webhookMessage.status())) {
                    log.debug("Ignoring webhook message with status sellerId={} status={}", sellerId, webhookMessage.status());
                    continue;
                }

                if (Boolean.TRUE.equals(webhookMessage.key().fromMe())) {
                    log.debug("Ignoring webhook message fromMe=true sellerId={}", sellerId);
                    continue;
                }
```

Wait, if the user says "Actuellement, EvolutionWebhookController reçoit bien le webhook d'Evolution API (MESSAGES_UPSERT) et retourne un HTTP 200 OK. Cependant, le payload est ignoré. Aucune requête n'est envoyée à notre service fastapi", what is really wrong with the current implementation? Let's re-read it.

Ah, `MessageProcessingService.java` expects `payload.data().messages()`. Wait, does the JSON payload match this structure?
In `EvolutionWebhookPayloadTest.java`:
```json
                {
                  "event": "messages.upsert",
                  "instance": "smarttijara-test",
                  "apikey": "test-api-key",
                  "data": {
                    "messages": [
                      {
                        "key": {
                          "id": "message-id",
                          "remoteJid": "212600000000@s.whatsapp.net",
                          "fromMe": false
                        },
                        "message": {
                          "conversation": "Salam"
                        }
                      }
                    ]
                  }
                }
```
Wait, Evolution API webhook payload actually doesn't have `messages` inside `data` in newer versions! Let me search the internet or test data.
Actually, wait, in Evolution API v1.x/v2.x, the payload structure for `MESSAGES_UPSERT` often directly puts the `data` object containing `key`, `message`, `pushName`, etc. OR maybe `data` is an object and it doesn't have `messages` array, but rather it IS the message object? Or maybe `data` is the message itself!

Let me check the `MessageProcessingService.java` file. Everything described by the user is ALREADY implemented in `MessageProcessingService.java`! The user says "Je veux que tu implémentes ou corriges la logique dans EvolutionWebhookController.java (ou le service associé) pour faire le pont entre Evolution API et FastAPI."

Wait, what if the structure of `EvolutionWebhookPayload` is correct according to the test, but the event is not `"messages.upsert"`? Or wait, let's look at `Data` record:
```java
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Data(
            List<WebhookMessage> messages
    ) {
    }
```
Wait, could it be that Evolution API sends `data` as an object that directly maps to `WebhookMessage` without a `messages` array, or maybe `data` *is* the `WebhookMessage`?
If I look at the user prompt:
"1. Filtrage du Payload :
Vérifie que l'événement est bien une réception de message (ex: messages.upsert).
Ignore les messages où fromMe est true (pour ne pas créer de boucle infinie).
Ignore les accusés de réception (ex: status: 'DELIVERY_ACK') et assure-toi qu'il y a bien du texte dans message.conversation ou message.extendedTextMessage.text.
2. Appel à FastAPI (RAG Agent) :
Si le message est valide, extrais :
- Le texte du message.
- Le numéro de l'utilisateur (remoteJid ou sender).
- Le sellerId (déjà présent dans l'URL/Path variable du webhook).
Ensuite, fais un POST vers le service FastAPI (ex: http://fastapi:8000/chat) avec le JSON correspondant à la classe ChatRequest attendue par FastAPI (seller_id, user_id, message).
3. Réponse vers WhatsApp (via Evolution) :
Récupère la réponse texte (agent_reply) renvoyée par FastAPI.
Fais une requête HTTP POST vers Evolution API sur l'endpoint /message/sendText/{instance} en utilisant la clé d'API d'Evolution (apikey dans les headers) pour renvoyer la réponse à l'utilisateur (number = user_id)."

Wait! Let me read the `MessageProcessingService.java` again very carefully!

```java
                String remoteJid = webhookMessage.key().remoteJid();
                if (!StringUtils.hasText(remoteJid) || remoteJid.contains("@g.us")) {
                    continue;
                }

                String senderPhone = extractSenderPhone(remoteJid);
```

Wait, `EvolutionWebhookPayload` `data` structure:
Let's see if there is any bug in `MessageProcessingService.java`.
Wait, in `MessageProcessingService.java`, the call to `chatRequest` uses `senderPhone`, but the instructions say:
"Ensuite, fais un POST vers le service FastAPI ... (seller_id, user_id, message)"
And in `AiModels.java`:
```java
    public record ChatRequest(
            UUID sellerId,
            String userId,
            String message,
            String sellerName
    ) {
    }
```
The FastAPI expects `user_id`, not `senderPhone`. But `ChatRequest` has `String userId`, and `MessageProcessingService` calls it with `senderPhone`:
`AiModels.ChatRequest chatRequest = new AiModels.ChatRequest(sellerId, senderPhone, messageText, resolveStoreName(sellerId));`
Wait, `userId` is `senderPhone`. That is not a bug, it's just naming.

Wait! The user says "Actuellement, EvolutionWebhookController reçoit bien le webhook d'Evolution API (MESSAGES_UPSERT) et retourne un HTTP 200 OK. Cependant, le payload est ignoré. Aucune requête n'est envoyée à notre service fastapi (qui gère l'Agent RAG LLM), et aucun message n'est renvoyé sur WhatsApp."
Could it be that Evolution API webhook `event` is NOT `messages.upsert`, but `MESSAGES_UPSERT`? The code does: `"messages.upsert".equalsIgnoreCase(payload.event())` - so it's case insensitive.

Let's check `EvolutionWebhookPayload.java`. Evolution API payload for `MESSAGES_UPSERT` (v1/v2):
It usually looks like this:
```json
{
  "event": "messages.upsert",
  "instance": "inst",
  "data": {
    "key": { ... },
    "pushName": "Name",
    "message": { "conversation": "text" },
    "messageType": "conversation"
  }
}
```
Wait! Is `data` a single object instead of containing a `messages` list?
Let me check the `MessageProcessingService.java`:
```java
            List<EvolutionWebhookPayload.WebhookMessage> messages = payload.data() != null
                    && payload.data().messages() != null
                    ? payload.data().messages()
                    : List.of();
```
Ah! Evolution API v2 sends `data` as the message itself, or is it an array, or what?
Evolution API `MESSAGES_UPSERT` payload docs say `data` is an object representing the message. It does NOT have a `messages` array inside it. Wait, in Baileys, `messages.upsert` sends an object with `messages` array:
```json
{
  "messages": [ ... ],
  "type": "notify"
}
```
Wait, Evolution API docs:
```json
{
  "event": "messages.upsert",
  "instance": "instance_name",
  "data": {
    "key": {
      "remoteJid": "5511999999999@s.whatsapp.net",
      "fromMe": false,
      "id": "BAE5XXXXXX"
    },
    "pushName": "John Doe",
    "message": {
      "conversation": "Hello!"
    },
    "messageType": "conversation"
  }
}
```
Yes! In Evolution API, `data` is directly the message object! It does not contain a `messages` array!
If `data` is the message object itself, then `payload.data().messages()` will be null, and `messages` will be an empty list! That's why the payload is ignored!

Let's check the memory:
"Evolution API webhook payload events are identified as 'messages.upsert' and delivery acknowledgments (like 'DELIVERY_ACK', 'READ') are indicated by a 'status' field located within the 'WebhookMessage' object."

Let's change `EvolutionWebhookPayload.Data` to be the `WebhookMessage` itself!
Wait, in `EvolutionWebhookPayloadTest.java`, the test passes because they constructed a mock JSON that has `data.messages`:
```json
                  "data": {
                    "messages": [
                      {
...
```
If we change `EvolutionWebhookPayload`, we need to change the test too.

Let's check `EvolutionWebhookPayload.java`:
```java
@JsonIgnoreProperties(ignoreUnknown = true)
public record EvolutionWebhookPayload(
        String event,
        String instance,
        @JsonProperty("apikey")
        @JsonAlias("apiKey")
        String apiKey,
        Data data
) {
```
If `data` is exactly the message:
```java
@JsonIgnoreProperties(ignoreUnknown = true)
public record EvolutionWebhookPayload(
        String event,
        String instance,
        @JsonProperty("apikey")
        @JsonAlias("apiKey")
        String apiKey,
        WebhookMessage data
) {
```
Then `data` is of type `WebhookMessage`.

Let's verify this hypothesis. Evolution API sends `data` as the webhook message directly.
If I change `EvolutionWebhookPayload.java`:
```java
package com.smarttijara.webhook;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record EvolutionWebhookPayload(
        String event,
        String instance,
        @JsonProperty("apikey")
        @JsonAlias("apiKey")
        String apiKey,
        WebhookMessage data
) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WebhookMessage(
            MessageKey key,
            String pushName,
            MessageContent message,
            String status
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MessageKey(
            String id,
            String remoteJid,
            Boolean fromMe
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MessageContent(
            String conversation,
            ExtendedTextMessage extendedTextMessage
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExtendedTextMessage(
            String text
    ) {
    }
}
```
And in `MessageProcessingService.java`:
```java
            EvolutionWebhookPayload.WebhookMessage webhookMessage = payload.data();

            if (webhookMessage == null || webhookMessage.key() == null) {
                return;
            }

            // no loop needed!
```

Wait, the instructions say:
"Ignore les accusés de réception (ex: status: 'DELIVERY_ACK') et assure-toi qu'il y a bien du texte dans message.conversation ou message.extendedTextMessage.text."

Let's check the user prompt again.
"Vérifie que l'événement est bien une réception de message (ex: messages.upsert).
Ignore les messages où fromMe est true (pour ne pas créer de boucle infinie).
Ignore les accusés de réception (ex: status: 'DELIVERY_ACK') et assure-toi qu'il y a bien du texte dans message.conversation ou message.extendedTextMessage.text."

In `MessageProcessingService.java`:
```java
                if (StringUtils.hasText(webhookMessage.status())) {
                    log.debug("Ignoring webhook message with status sellerId={} status={}", sellerId, webhookMessage.status());
                    return; // because it's not a loop anymore
                }

                if (Boolean.TRUE.equals(webhookMessage.key().fromMe())) {
                    log.debug("Ignoring webhook message fromMe=true sellerId={}", sellerId);
                    return; // no loop
                }
```

Wait! Is there any other place where `Data` is used? No.
Let's modify `MessageProcessingService.java` to handle a single `WebhookMessage` under `data`.

Let's update `EvolutionWebhookPayloadTest.java` as well:
```java
                {
                  "event": "messages.upsert",
                  "instance": "smarttijara-test",
                  "apikey": "test-api-key",
                  "data": {
                    "key": {
                      "id": "message-id",
                      "remoteJid": "212600000000@s.whatsapp.net",
                      "fromMe": false
                    },
                    "message": {
                      "conversation": "Salam"
                    }
                  }
                }
```

Is there anything else that needs to be fixed?
"3. Réponse vers WhatsApp (via Evolution) :
Récupère la réponse texte (agent_reply) renvoyée par FastAPI.
Fais une requête HTTP POST vers Evolution API sur l'endpoint /message/sendText/{instance} en utilisant la clé d'API d'Evolution (apikey dans les headers) pour renvoyer la réponse à l'utilisateur (number = user_id)."

In `EvolutionApiService.java`:
```java
    @Retryable(...)
    public void sendTextMessage(UUID sellerId, String remoteJid, String text) {
        String instanceName = resolveInstanceName(sellerId);

        restClient.post()
                .uri(SEND_TEXT_PATH, instanceName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new SendTextRequest(remoteJid, text))
                ...
    }
```
Wait! The instruction says: "pour renvoyer la réponse à l'utilisateur (number = user_id)"
The `SendTextRequest` uses `number` instead of `remoteJid` according to the instruction?
Wait, in `EvolutionApiService.java`:
```java
    private record SendTextRequest(
            String number,
            String text
    ) {
    }
```
It already uses `number`! And it receives `remoteJid` as the parameter and assigns it to `number`.
Wait, the instruction says: `number = user_id`.
Is `user_id` the formatted phone number without `@s.whatsapp.net`, or is it the `remoteJid`?
Memory says:
"When the api-gateway sends requests to the FastAPI RAG agent, the user_id must be formatted strictly as digits, which requires stripping suffixes such as '@s.whatsapp.net' or '@lid' from the Evolution API's 'remoteJid'."
Yes, `extractSenderPhone(remoteJid)` strips `@s.whatsapp.net`, leaving digits, which becomes `senderPhone` (the `user_id`).
But when calling `evolutionApiService.sendTextMessage(sellerId, remoteJid, agentReply);`, it currently uses `remoteJid`. Is it okay to use `remoteJid` for `number` in Evolution API? Yes, Evolution API `/message/sendText/{instance}` accepts both raw phone numbers and remoteJids for the `number` field. Wait, the instruction explicitly says: "pour renvoyer la réponse à l'utilisateur (number = user_id)".
If I use `senderPhone` instead of `remoteJid` there, it matches the instruction perfectly.
Let's see in `MessageProcessingService.java`:
```java
try {
    log.info("Sending reply to Evolution API sellerId={} remoteJid={}", sellerId, remoteJid);
    evolutionApiService.sendTextMessage(sellerId, senderPhone, agentReply); // change remoteJid to senderPhone
    log.info("Successfully sent reply to Evolution API sellerId={} remoteJid={}", sellerId, remoteJid);
}
```
Wait, let's keep `remoteJid` as the parameter name in `sendTextMessage` but pass `senderPhone`. Or change `sendTextMessage(UUID sellerId, String userId, String text)`.

Let's read `EvolutionWebhookController.java`. It logs the payload and event.

So the plan is:
1. Update `EvolutionWebhookPayload.java` to reflect the correct JSON structure: `data` should be `WebhookMessage`, not an object with a `messages` list.
2. Update `MessageProcessingService.java` to process the single `WebhookMessage` payload directly instead of iterating over a list.
3. In `MessageProcessingService.java`, ensure `sendTextMessage` is called with the extracted `user_id` (`senderPhone`) rather than the original `remoteJid` to perfectly match the instruction "number = user_id".
4. Update `EvolutionWebhookPayloadTest.java` to use the correct JSON structure without the `messages` array.
5. Review logging to ensure it meets the requirements: "Ajoute des logs (log.info) à chaque étape (Réception, Envoi vers FastAPI, Réception de FastAPI, Envoi vers Evolution) pour que je puisse déboguer facilement."
Currently, `MessageProcessingService` already has:
```java
log.info("incoming_whatsapp_message sellerId={} senderPhone={} messageText={}", sellerId, senderPhone, messageText);
log.info("Sending request to FastAPI (RAG Agent) sellerId={} senderPhone={}", sellerId, senderPhone);
log.info("Received response from FastAPI (RAG Agent) sellerId={} senderPhone={} agentReply={}", sellerId, senderPhone, chatResponse == null ? null : chatResponse.agentReply());
log.info("Sending reply to Evolution API sellerId={} remoteJid={}", sellerId, remoteJid);
log.info("Successfully sent reply to Evolution API sellerId={} remoteJid={}", sellerId, remoteJid);
```
I'll just adjust the Evolution API ones to use `userId` / `senderPhone`.

Let's request plan review!
