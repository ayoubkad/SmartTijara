"""A failed Gateway acknowledgement must never manufacture a second reply."""
import time
from unittest.mock import AsyncMock, patch

import httpx
import pytest

from app import main
from app.chat_worker import ChatWorker
from test_instagram_ai import SELLER, CONVERSATION


@pytest.mark.asyncio
@pytest.mark.parametrize('outcome', ['QUEUED', 'SKIPPED', 'timeout', 'connect', 400, 409, 429, 500, 503])
async def test_whatsapp_dispatch_is_once_even_if_gateway_acknowledgement_is_uncertain(outcome):
    worker = ChatWorker()
    message = main.BufferedMessage(type='text', content='Bonjour, informations sur ce produit.', timestamp=1000,
        seller_id=SELLER, sender_phone='212600000001', message_id='owned-source', conversation_id=CONVERSATION, ai_epoch=2)
    request = httpx.Request('POST', 'https://gateway.invalid/send-reply')
    result = (httpx.ReadTimeout('synthetic lost acknowledgement') if outcome == 'timeout' else
              httpx.ConnectError('synthetic connection failure') if outcome == 'connect' else
              httpx.Response(outcome if isinstance(outcome, int) else 200,
                  headers={'X-SmartTijara-Reply-Outcome': str(outcome)}, request=request))
    post = AsyncMock(side_effect=result) if isinstance(result, Exception) else AsyncMock(return_value=result)
    with patch.object(worker, '_post', post), \
         patch.object(worker, '_log_customer_message_to_gateway', AsyncMock()), \
         patch.object(worker, '_upsert_conversation', AsyncMock(return_value={'id': CONVERSATION, 'status': 'AI_HANDLING'})), \
         patch.object(worker, '_fetch_custom_prompt', AsyncMock(return_value='')), \
         patch.object(worker, '_whatsapp_epoch_current', AsyncMock(return_value=True)), \
         patch.object(worker, '_send_managed_error_reply', AsyncMock()) as resend, \
         patch.object(worker, '_sync_terminal_failure', AsyncMock()) as terminal, \
         patch.object(main, 'chat_with_agent_batch', AsyncMock(return_value={'agent_reply': 'Information produit.',
             'generation_outcome': 'SUCCESS'})) as generate, \
         patch.object(main, 'chat_with_agent', generate), \
         patch.object(main, 'http_post', AsyncMock()) as business:
        await worker._execute_batch([message.model_dump_json()], time.time()+55)
    post.assert_awaited_once()
    payload = post.call_args.kwargs['json']
    assert payload['sourceMessageId'] == 'owned-source'
    assert payload['conversationId'] == CONVERSATION and payload['aiEpoch'] == 2
    assert payload['agentReply'] == 'Information produit.'
    generate.assert_awaited_once()
    resend.assert_not_awaited()
    terminal.assert_not_awaited()
    business.assert_not_awaited()
