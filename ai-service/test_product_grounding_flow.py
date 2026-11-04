"""Actual chat/worker paths with synthetic model, SQL, Redis and gateway IO."""
import copy
import datetime
import json
import time
from contextlib import ExitStack
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest

from app import main
from app.pending_basket import PendingBasketStore
from app.chat_worker import chat_worker
from test_pending_basket import MemoryRedis
from test_instagram_ai import buffered, claim, response
from test_instagram_sequential_orders import NEW_PURCHASE, fresh_context

SELLER = '9be99887-3986-47b5-b5d2-6a6b7da0a6a1'
CONVERSATION = '384ca9dc-5d8b-4b0a-88cb-8ad596da6ddd'
INTEGRATION = 'e4ed7f75-ff45-4c7a-a8f8-27fcd7518c70'
PRODUCT = 'b210e74c-a2dd-4a5b-86c7-e38b1d69bdcf'
SECOND = 'f6bf1c27-bf44-4db0-bfd8-48e2e76a4f42'
CATALOG = [dict(id=PRODUCT, name='Balance Cuisine Digitale 5kg', price=130, stock=8),
           dict(id=SECOND, name='Balance de précision', price=150, stock=3)]
SUMMARY = 'Synthetic new summary; please confirm.'


@pytest.fixture(autouse=True)
async def seed_database():
    yield  # Never connects to an existing DB in this module.


@pytest.fixture(autouse=True)
def isolated_semantic_veto():
    """Keep identity proofs isolated; dedicated suites exercise real semantic vetoes."""
    with patch.object(main, "review_cart_completeness", AsyncMock(return_value=True)), \
         patch.object(main, "review_informational_reply", AsyncMock(return_value=True)):
        yield


def answer(tool=None, args=None, product=PRODUCT, reply='Synthetic product presentation'):
    part = NS(function_call=NS(name=tool, args=args) if tool else None,
              text=None if tool else json.dumps(dict(reply_text=reply, product_id=product)))
    return NS(candidates=[NS(content=NS(role='model', parts=[part]))])


def request(text, stamp, source, **changes):
    fields = dict(seller_id=SELLER, user_id='123456789', channel='INSTAGRAM',
                  conversation_id=CONVERSATION, integration_id=INTEGRATION, message_id=source,
                  request_id='b92e5aac-09a9-49ed-b4a4-6b14b56cb9fe', message=text, history=[],
                  message_fragments=[dict(message_id=source, timestamp=stamp, content=text)])
    fields.update(changes)
    return main.ChatRequest(**fields)


@pytest.fixture
def io():
    cache = {}
    async def get(key):
        return cache.get(key)
    async def put(key, value, expire):
        assert key.startswith('last_product:') and expire == 300
        cache[key] = value
    async def owned(ids, seller, **kwargs):
        assert seller == SELLER
        return [copy.deepcopy(row) for row in CATALOG if row['id'] in ids]
    quote = dict(status='AWAITING_CONFIRMATION', summary=SUMMARY,
                 checkoutId='e72ea7e9-92e3-465e-aae4-bf19a69b8e17')
    with ExitStack() as stack:
        stack.enter_context(patch.object(main, "PendingBasketStore", return_value=PendingBasketStore(MemoryRedis())))
        def mock(owner, name, **kw):
            return stack.enter_context(patch.object(owner, name, AsyncMock(**kw)))
        yield NS(cache=cache,
            get=mock(main.redis_store, 'get_value', side_effect=get),
            put=mock(main.redis_store, 'set_value', side_effect=put),
            catalog=mock(main, 'get_seller_catalog_context', return_value=(None, 'Synthetic', [])),
            active=mock(main, 'get_active_orders_context', return_value=None),
            search=mock(main.vector_db, 'search_store_products', return_value=CATALOG[:1]),
            lookup=mock(main.postgres_db, 'get_products_by_ids', side_effect=owned),
            page=mock(main.postgres_db, 'get_seller_products', return_value=CATALOG),
            model=mock(main, 'call_gemini_with_retry'),
            post=mock(main, 'http_post', return_value=NS(status_code=200, json=lambda **kwargs: quote)))


@pytest.mark.asyncio
@pytest.mark.parametrize('small_catalog', [False, True])
@pytest.mark.parametrize('followup', ['عجبني هذا صيفطو ليا', 'أريد شراء هذا الميزان',
                                      'Je voudrais acheter celui-ci', 'Please send me this scale'])
async def test_presented_catalog_identity_survives_next_turn_without_extra_model_call(io, small_catalog, followup):
    stamp = time.time() - 20
    first = request('بغيت ميزان 5kg', stamp, 'source-offer')
    if small_catalog:
        io.catalog.return_value = ('Synthetic catalog', 'Synthetic', CATALOG)
        io.model.side_effect = [answer()]
    else:
        io.model.side_effect = [answer('search_store', {'query': 'balance 5kg'}), answer()]
    result = await main.chat_with_agent(first)
    assert result['product_reference'] == dict(product_id=PRODUCT, product_name=CATALOG[0]['name'])
    io.put.assert_not_awaited()  # No speculative memory before provider acceptance.
    await main.remember_presented_product(first, result['product_reference'], result['agent_reply'])
    second = request(followup, time.time() + 1, 'source-purchase', history=[
        dict(role='AI', content=result['agent_reply'], createdAt=datetime.datetime.now(datetime.timezone.utc))])
    io.model.reset_mock()
    args = dict(delivery_name='Synthetic buyer', delivery_phone='212600000123', city='Synthetic city',
                address='Synthetic address', items=[dict(product_id=PRODUCT, product_name='ميزان', quantity=2)])
    io.model.side_effect = [answer('prepare_checkout', args)]
    reply = await main.chat_with_agent(second)
    assert reply['agent_reply'] == SUMMARY
    io.model.assert_awaited_once()
    assert PRODUCT in io.model.call_args.kwargs['config'].system_instruction
    io.lookup.assert_awaited_once()
    io.page.assert_not_awaited()
    io.post.assert_awaited_once()
    assert io.post.call_args.args[0].endswith('/checkout/prepare')
    assert io.post.call_args.kwargs['json']['items'][0]['productId'] == PRODUCT
    assert io.post.call_args.kwargs['json']['items'][0]['quantity'] == 2


@pytest.mark.asyncio
async def test_intake_reply_without_product_annotation_preserves_the_previous_verified_hint(io):
    first = request('Show the scale', time.time()-20, 'source-offer')
    io.model.side_effect = [answer('search_store', {'query': 'scale'}), answer()]
    offer = await main.chat_with_agent(first)
    await main.remember_presented_product(first, offer['product_reference'], offer['agent_reply'])
    history = [dict(role='AI', content=offer['agent_reply'], createdAt=datetime.datetime.now(datetime.timezone.utc))]
    io.catalog.return_value = ('Synthetic catalog', 'Synthetic', CATALOG)
    io.model.side_effect = [answer(product=None, reply='Please provide delivery details.')]
    intake = await main.chat_with_agent(request('I want this scale', time.time()+1, 'source-intake', history=history))
    assert 'product_reference' not in intake  # Collection is not a new ambiguous search/presentation.
    io.put.assert_awaited_once()
    req = request('Synthetic delivery details', time.time()+2, 'source-details', history=history)
    assert PRODUCT in await main.presented_product_context(req)
    io.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_ambiguous_multiple_offer_clears_previous_hint_instead_of_choosing_first(io):
    io.search.return_value = CATALOG
    io.model.side_effect = [answer('search_store', {'query': 'balances'}), answer(product=None)]
    result = await main.chat_with_agent(request('Montrez les balances', time.time()-20, 'source-many'))
    assert 'product_reference' in result and result['product_reference'] is None
    io.put.assert_not_awaited()
    await main.remember_presented_product(request('Montrez les balances', time.time()-20, 'source-many'), None, result['agent_reply'])
    assert list(io.cache.values()) == ['null']


@pytest.mark.asyncio
async def test_foreign_model_id_cannot_become_a_catalog_reference(io):
    io.model.side_effect = [answer('search_store', {'query': 'balance'}),
                           answer(product='ce1b6340-b984-4440-809d-0e13fe820a9e')]
    result = await main.chat_with_agent(request('Montrez une balance', time.time()-20, 'source-foreign'))
    assert result.get('product_reference') is None
    io.put.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize('outcome', ['SENT', 'FAILED', 'UNKNOWN', 'SKIPPED', 'QUEUED'])
async def test_worker_persists_only_catalog_metadata_after_sent_and_never_duplicate(outcome):
    sent = response({})
    sent.headers = {'X-SmartTijara-Reply-Outcome': outcome}
    post = AsyncMock(side_effect=[response(claim()), sent,
                                 response({'result': 'SKIPPED', 'reason': 'DUPLICATE'})])
    model = AsyncMock(return_value=dict(agent_reply='Synthetic response', generation_outcome='SUCCESS',
                 product_reference=dict(product_id=PRODUCT, product_name='Synthetic scale')))
    with patch.object(chat_worker, '_post', post), \
         patch.object(chat_worker, '_fetch_custom_prompt', AsyncMock(return_value='')), \
         patch('app.main.chat_with_agent', model), \
         patch('app.main.remember_presented_product', AsyncMock(), create=True) as remember:
        await chat_worker._execute_batch([buffered().model_dump_json()])
        await chat_worker._execute_batch([buffered().model_dump_json()])
    model.assert_awaited_once()
    assert remember.await_count == (1 if outcome == 'SENT' else 0)
    if outcome == 'SENT':
        req, ref, reply = remember.call_args.args
        assert str(req.integration_id) == claim()['conversation']['integrationId']
        assert ref['product_id'] == PRODUCT and reply == 'Synthetic response'


@pytest.mark.asyncio
async def test_truncated_presentation_does_not_remember_a_product_missing_from_the_sent_text():
    sent = response({})
    sent.headers = {'X-SmartTijara-Reply-Outcome': 'SENT'}
    post = AsyncMock(side_effect=[response(claim()), sent])
    model = AsyncMock(return_value=dict(agent_reply='Synthetic prefix ' * 100 + 'Synthetic scale',
        generation_outcome='SUCCESS', product_reference=dict(product_id=PRODUCT, product_name='Synthetic scale')))
    with patch.object(chat_worker, '_post', post), \
         patch.object(chat_worker, '_fetch_custom_prompt', AsyncMock(return_value='')), \
         patch('app.main.chat_with_agent', model), \
         patch('app.main.remember_presented_product', AsyncMock(), create=True) as remember:
        await chat_worker._execute_batch([buffered().model_dump_json()])
    assert remember.call_args.args[1] is None  # Clear the old hint instead of guessing what was presented.
    assert len(post.call_args.kwargs['json']['agentReply'].encode()) <= 1000


@pytest.mark.asyncio
@pytest.mark.parametrize('identifier', [False, 0, 'not-a-uuid'])
async def test_checkout_adapter_preserves_explicit_invalid_identity_without_name_substitution(io, identifier):
    args = dict(delivery_name='Synthetic buyer', delivery_phone='212600000123', city='Synthetic city',
                address='Synthetic address', product_id=identifier, product_name=CATALOG[0]['name'], quantity=1)
    result = await main.prepare_checkout_to_gateway(request('Synthetic purchase', time.time(), 'source-invalid'), args, 'Synthetic purchase')
    assert result.rejection_code == 'INVALID_PRODUCT'
    io.lookup.assert_not_awaited()
    io.page.assert_not_awaited()
    io.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_second_product_purchase_keeps_sequential_quote_proof_and_never_posts_order(io):
    stamp = time.time()-20
    offer = request('Please show the second product', stamp, 'source-B')
    await main.remember_presented_product(offer, dict(product_id=SECOND, product_name=CATALOG[1]['name']), 'Synthetic B offer')
    req = request('I want a new order for B', time.time()+1, 'source-purchase-B',
        history=[dict(role='AI', content='Synthetic B offer', createdAt=datetime.datetime.now(datetime.timezone.utc))],
        checkout_context=fresh_context())
    io.model.side_effect = [answer('prepare_checkout', dict(delivery_name='Synthetic buyer', delivery_phone='212600000123',
        city='Synthetic city', address='Synthetic address', items=[dict(product_id=SECOND, quantity=1)],
        purchase_intent=NEW_PURCHASE))]
    result = await main.chat_with_agent(req)
    assert result['agent_reply'] == SUMMARY
    assert SECOND in io.model.call_args.kwargs['config'].system_instruction
    payload = io.post.call_args.kwargs['json']
    assert payload['items'][0]['productId'] == SECOND and payload['purchaseEvidence'] == req.checkout_context['purchaseEvidence']
    assert io.post.call_args.args[0].endswith('/checkout/prepare') and io.post.await_count == 1
