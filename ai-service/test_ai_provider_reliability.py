"""Bounded provider retries: no external network, private data or real sends."""
import asyncio
import copy
import json
import logging
import os
import time
from contextlib import asynccontextmanager, nullcontext
from pathlib import Path
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest
from fastapi import HTTPException
from google.genai import types
from app import main
from whatsapp_test_support import approved_purchase_transport
from test_instagram_ai import ai_request
from test_instagram_context import answer


@asynccontextmanager
async def slot(*args):
    yield


def failure(status):
    # A numeric status suffices: classification must never inspect the body.
    error = RuntimeError('PRIVATE_ERROR_BODY_SENTINEL')
    error.code = status
    return error


@pytest.fixture(autouse=True)
def configured_provider(monkeypatch):
    """Isolate provider retry accounting from separately tested semantic vetoes."""
    monkeypatch.setenv('MOCK_DELIVERY_MODE', 'false')
    monkeypatch.delenv('BACKUP_LLM_API_KEY', raising=False)
    monkeypatch.delenv('BACKUP_LLM_URL', raising=False)
    with patch.object(main, 'check_and_increment_daily_quota', AsyncMock()), \
         patch.object(main, 'ai_provider_slot', slot), \
         patch.object(main, 'review_cart_completeness', AsyncMock(return_value=True)), \
         patch.object(main, 'review_informational_reply', AsyncMock(return_value=True)), \
         patch.object(main, '_provider_retry_wait', return_value=(0.01, 'TEST_BACKOFF')):
        yield


@pytest.mark.asyncio
@pytest.mark.parametrize('error', [TimeoutError(), failure(429), failure(500), failure(503), failure(504)])
async def test_transient_one_retry_succeeds_same_invocation(error, caplog):
    caplog.set_level(logging.INFO)
    contents = [types.Content(role='user', parts=[types.Part(text='PRIVATE_INPUT_SENTINEL')])]
    calls = []
    async def sdk(**kwargs):
        calls.append(kwargs)
        if len(calls) == 1: raise error
        return answer()
    async def turn(req, deadline=None):
        return await main.call_gemini_with_retry(contents, None, deadline=deadline)
    with patch.object(main.gemini_client.aio.models, 'generate_content', AsyncMock(side_effect=sdk)), \
         patch.object(main, '_chat_with_agent', side_effect=turn):
        await main.chat_with_agent(ai_request())
    assert len(calls) == 2 and calls[0]['contents'] is calls[1]['contents']
    assert 'retry_attempt=1' in caplog.text and 'AI_GENERATION_COMPLETED' in caplog.text
    assert 'AI_GENERATION_FAILED' not in caplog.text
    assert 'PRIVATE_INPUT_SENTINEL' not in caplog.text and 'PRIVATE_ERROR_BODY_SENTINEL' not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize('status,kind', [(401,'AUTH_ERROR'),(403,'AUTH_ERROR'),(400,'INVALID_REQUEST'),(413,'CONTEXT_TOO_LARGE')])
async def test_permanent_failure_never_retries_or_falls_back(status, kind, monkeypatch):
    monkeypatch.setenv('BACKUP_LLM_URL','https://synthetic.invalid')
    sdk = AsyncMock(side_effect=failure(status))
    with patch.object(main.gemini_client.aio.models, 'generate_content', sdk), \
         patch.object(main, 'call_backup_llm', AsyncMock()) as backup:
        with pytest.raises(main.ProviderGenerationError) as error: await main.call_gemini_with_retry([], None)
    assert error.value.failure_category == kind
    assert error.value.status_code == status
    assert sdk.await_count == 1
    backup.assert_not_awaited()
    assert main._model_failure_diagnostic(failure(status)) == (kind,status)


@pytest.mark.asyncio
@pytest.mark.parametrize('backup_succeeds',[True,False])
async def test_fallback_after_two_failures_keeps_exact_tool_result(backup_succeeds, monkeypatch):
    monkeypatch.setenv('BACKUP_LLM_URL','https://synthetic.invalid')
    contents = ['SYNTHETIC_HISTORY', 'SYNTHETIC_DURABLE_TOOL_RESULT']
    config = object()
    sdk = AsyncMock(side_effect=failure(503))
    backup = AsyncMock(return_value=answer(),side_effect=None if backup_succeeds else failure(503))
    with patch.object(main.gemini_client.aio.models,'generate_content',sdk), patch.object(main,'call_backup_llm',backup):
        if backup_succeeds: await main.call_gemini_with_retry(contents, config)
        else:
            with pytest.raises(main.ProviderGenerationError): await main.call_gemini_with_retry(contents,config)
    assert sdk.await_count == 2
    backup.assert_awaited_once()
    assert backup.call_args.args[0] is contents and backup.call_args.args[1] is config


@pytest.mark.asyncio
async def test_exhausted_budget_never_starts_network_or_fallback(monkeypatch):
    monkeypatch.setenv('BACKUP_LLM_URL','https://synthetic.invalid')
    with patch.object(main.gemini_client.aio.models,'generate_content',AsyncMock()) as sdk, \
         patch.object(main,'call_backup_llm',AsyncMock()) as backup:
        with pytest.raises(main.ProviderGenerationError) as error:
            await main.call_gemini_with_retry([],None,deadline=time.time()-1)
    assert error.value.failure_category == 'DEADLINE_EXCEEDED'
    sdk.assert_not_awaited();backup.assert_not_awaited()


@pytest.mark.asyncio
async def test_cancellation_does_not_retry_or_fallback(monkeypatch):
    monkeypatch.setenv('BACKUP_LLM_URL','https://synthetic.invalid')
    with patch.object(main.gemini_client.aio.models,'generate_content',AsyncMock(side_effect=asyncio.CancelledError())) as sdk, \
         patch.object(main,'call_backup_llm',AsyncMock()) as backup:
        with pytest.raises(asyncio.CancelledError): await main.call_gemini_with_retry([],None)
    assert sdk.await_count==1;backup.assert_not_awaited()


@pytest.mark.asyncio
async def test_sdk_hangs_but_outer_invocation_timeout_is_bounded():
    async def hang(**kwargs): await asyncio.sleep(10)
    with patch.object(main,'GEMINI_SINGLE_CALL_TIMEOUT_SECONDS',0.02), \
         patch.object(main.gemini_client.aio.models,'generate_content',AsyncMock(side_effect=hang)) as sdk:
        started=time.monotonic()
        with pytest.raises(main.ProviderGenerationError) as error: await main.call_gemini_with_retry([],None)
    assert error.value.failure_category=='TIMEOUT'
    assert sdk.await_count==2 and time.monotonic()-started < 1


@pytest.mark.asyncio
@pytest.mark.parametrize('delay',[0,10])
async def test_actual_elapsed_fast_and_ten_second_provider_are_measured(delay, caplog):
    caplog.set_level(logging.INFO)
    async def sdk(**kwargs):
        await asyncio.sleep(delay)
        return answer()
    async def turn(req,deadline=None): return await main.call_gemini_with_retry([],None,deadline=deadline)
    with patch.object(main.gemini_client.aio.models,'generate_content',AsyncMock(side_effect=sdk)), \
         patch.object(main,'_chat_with_agent',side_effect=turn):
        await main.chat_with_agent(ai_request())
    rows=[]
    for rec in caplog.records:
        text=rec.getMessage()
        if text.startswith('event=ai_pipeline '):
            values=dict(part.split('=',1) for part in text.split()[1:] if '=' in part)
            rows.append(values)
    successful=[r for r in rows if r.get('stage')=='AI_MODEL_CALL_SUCCEEDED']
    assert len(successful)==1 and delay*1000 <= int(successful[0]['duration_ms']) < delay*1000+1000
    destination=os.getenv('AI_TIMING_EVIDENCE')
    if destination:
        p=Path(destination); previous=json.loads(p.read_text()) if p.exists() else []
        previous.append({'kind':'ISOLATED_PROVIDER_DOUBLE_REAL_CLOCK','provider_delay_seconds':delay,'events':rows})
        p.write_text(json.dumps(previous,indent=2)+'\n')


def test_underlying_sdk_http_timeout_and_no_sdk_retry():
    # Installed SDK 1.0 has no retry layer; newer supported clients get attempts=1.
    options=main.gemini_client._api_client._http_options
    timeout=options.get('timeout') if isinstance(options,dict) else options.timeout
    assert timeout==int(main.GEMINI_SINGLE_CALL_TIMEOUT_SECONDS*1000)
    if 'retry_options' in types.HttpOptions.model_fields:
        assert options.retry_options.attempts==1


@pytest.mark.asyncio
async def test_read_only_tool_timeout_is_observable_and_not_replayed(caplog):
    caplog.set_level(logging.INFO)
    async def turn(req,deadline=None):
        return await main._timed_ai_step('AI_TOOL_CALL','search_store',tool())
    tool=AsyncMock(side_effect=TimeoutError('PRIVATE_TOOL_SENTINEL'))
    with patch.object(main,'_chat_with_agent',side_effect=turn):
        with pytest.raises(main.ProviderGenerationError) as error: await main.chat_with_agent(ai_request())
    assert error.value.failure_category == 'TOOL_FAILURE'
    tool.assert_awaited_once()
    assert 'AI_TOOL_CALL_FAILED' in caplog.text
    assert 'PRIVATE_TOOL_SENTINEL' not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize('channel,tool_name', [
    ('WHATSAPP', 'submit_order'), ('WHATSAPP', 'amend_order'),
    ('WHATSAPP_MONO', 'submit_order'), ('WHATSAPP_MONO', 'amend_order'),
    ('INSTAGRAM', 'amend_order'), ('INSTAGRAM', 'search_store'),
])
async def test_completed_tool_then_final_model_retry_never_reexecutes_tool(channel, tool_name):
    from test_shared_fallback import generate
    from app.channel_capabilities import OrderToolOutcome
    args = ({'query': 'SYNTHETIC_PRODUCT'} if tool_name == 'search_store' else
            {'items':[{'product_id':'synthetic-product','quantity':1}],
             'delivery_phone':'212600000001','delivery_name':'SYNTHETIC',
             'city':'Marrakech','address':'SYNTHETIC'})
    if tool_name == 'submit_order':
        args['confirmation'] = dict(intent='CONFIRM_ORDER', explicit_approval=True, requested_changes=False, ambiguous=False)
        args['items'] = [dict(product_id='dfc1efb4-28b9-42b0-804d-9971f96ec441',
                            product_name='Synthetic item', quantity=1, agreed_unit_price=10.0)]
    purchase = (approved_purchase_transport(args['items'], [dict(id=args['items'][0]['product_id'],
                    name='Synthetic item', price=10)], args, initial_delivery={})
                if tool_name == 'submit_order' else nullcontext())
    fc=NS(name=tool_name,args=args)
    initial=NS(candidates=[NS(content=NS(role='model',parts=[NS(function_call=fc)]))])
    attempts=iter([initial,failure(503),answer()])
    snapshots=[]
    async def sdk(**kwargs):
        snapshots.append(copy.deepcopy(kwargs['contents']))
        item=next(attempts)
        if isinstance(item,Exception):raise item
        return item
    with patch.object(main.gemini_client.aio.models,'generate_content',AsyncMock(side_effect=sdk)), \
         patch.object(main,'get_seller_catalog_context',AsyncMock(return_value=(None,'synthetic',[]))), \
         patch.object(main,'get_active_orders_context',AsyncMock(return_value='')), \
         patch.object(main.redis_store,'get_history',AsyncMock(return_value=[])), \
         patch.object(main,'get_langfuse',return_value=None), \
         patch.object(main,'has_product_intent',return_value=False), \
         patch.object(main,'guard_tool',return_value=None), \
         patch.object(main,'resolve_and_anchor_order_items',AsyncMock(return_value={'outcome':'SUCCESS','items':args.get('items',[])})), \
         patch.object(main,'review_mutation',AsyncMock(return_value=True)), \
         patch.object(main,'submit_order_to_gateway',AsyncMock(return_value=OrderToolOutcome(
             'SYNTHETIC_DURABLE_TOOL_RESULT', outcome='BUSINESS_REJECTION'))) as submit, \
         patch.object(main,'amend_order_to_gateway',AsyncMock(return_value='SYNTHETIC_DURABLE_TOOL_RESULT')) as amend, \
         patch.object(main.vector_db,'search_store_products',AsyncMock(return_value=[])) as search, purchase:
        result = await generate(channel, message='synthetic request catalogue')
    selected = {'submit_order': submit, 'amend_order': amend, 'search_store': search}[tool_name]
    selected.assert_awaited_once()
    for tool in (submit, amend, search):
        if tool is not selected:
            tool.assert_not_awaited()
    assert result['generation_outcome'] == 'SUCCESS'
    if tool_name == 'submit_order':
        assert len(snapshots) == 1
        assert result['agent_reply'] == 'SYNTHETIC_DURABLE_TOOL_RESULT'
        return
    assert len(snapshots)==3
    # Final invocation retries its existing function response, never initial input.
    assert len(snapshots[1])==len(snapshots[2])==3
    assert snapshots[1][-1].parts[0].function_response.response==snapshots[2][-1].parts[0].function_response.response
    if tool_name != 'search_store':
        assert snapshots[1][-1].parts[0].function_response.response == {'result': 'SYNTHETIC_DURABLE_TOOL_RESULT'}


@pytest.mark.parametrize('status,category',[(401,'AUTH_ERROR'),(429,'QUOTA_OR_RATE_LIMIT'),(503,'TEMPORARY_PROVIDER_ERROR')])
def test_fallback_http_status_is_numeric_without_private_body(status,category):
    import httpx
    response=httpx.Response(status,text='PRIVATE_BODY_SENTINEL',request=httpx.Request('POST','https://synthetic.invalid'))
    with pytest.raises(httpx.HTTPStatusError) as error: response.raise_for_status()
    assert main._model_failure_diagnostic(error.value)==(category,status)


@pytest.mark.asyncio
async def test_real_sdk_async_transport_cancels_before_retry_and_slot_release():
    import httpx
    from google import genai
    active=0;maximum=0;attempts=0;released=[]
    async def transport(request):
        nonlocal active,maximum,attempts
        active+=1;maximum=max(maximum,active);attempts+=1
        try:
            if attempts==1: await asyncio.sleep(10)
            return httpx.Response(200,json={'candidates':[{'content':{'role':'model','parts':[{'text':'SYNTHETIC_REPLY'}]}}]},request=request)
        finally: active-=1
    @asynccontextmanager
    async def limited_slot(*args):
        try: yield
        finally: released.append(active)
    async with httpx.AsyncClient(transport=httpx.MockTransport(transport)) as http:
        client=genai.Client(api_key='synthetic',http_options=types.HttpOptions(
            httpx_async_client=http,retry_options=types.HttpRetryOptions(attempts=1),timeout=20))
        try:
            with patch.object(main,'gemini_client',client),patch.object(main,'GEMINI_SINGLE_CALL_TIMEOUT_SECONDS',0.02), \
                 patch.object(main,'ai_provider_slot',limited_slot):
                result=await main.call_gemini_with_retry([types.Content(role='user',parts=[types.Part(text='SYNTHETIC')])],None)
            assert result.text=='SYNTHETIC_REPLY'
            assert attempts==2 and maximum==1 and released==[0,0] and active==0
        finally:
            await client.aio.aclose();client.close()


@pytest.mark.asyncio
@pytest.mark.parametrize('tool_name',['amend_order','search_store'])
async def test_supported_instagram_tool_then_retry_exhaustion_sends_one_degraded_reply(tool_name,monkeypatch):
    from app.chat_worker import ChatWorker
    from test_instagram_ai import buffered,claim,response
    monkeypatch.setenv('BACKUP_LLM_URL','https://synthetic.invalid')
    args = ({'query': 'SYNTHETIC_PRODUCT'} if tool_name == 'search_store' else
            {'items':[{'product_id':'synthetic-product','quantity':1}],
             'delivery_phone':'212600000001','delivery_name':'SYNTHETIC',
             'city':'Marrakech','address':'SYNTHETIC'})
    fc=NS(name=tool_name,args=args)
    initial=NS(candidates=[NS(content=NS(role='model',parts=[NS(function_call=fc)]))])
    sdk=AsyncMock(side_effect=[initial,failure(503),failure(503)])
    worker=ChatWorker()
    post=AsyncMock(side_effect=[response(claim()),response({})])
    with patch.object(worker,'_post',post),patch.object(worker,'_fetch_custom_prompt',AsyncMock(return_value='')), \
         patch.object(main.gemini_client.aio.models,'generate_content',sdk), \
         patch.object(main,'call_backup_llm',AsyncMock(side_effect=failure(503))) as backup, \
         patch.object(main,'get_seller_catalog_context',AsyncMock(return_value=(None,'synthetic',[]))), \
         patch.object(main,'get_active_orders_context',AsyncMock(return_value='')), \
         patch.object(main,'guard_tool',return_value=None), \
         patch.object(main,'resolve_and_anchor_order_items',AsyncMock(return_value={'outcome':'SUCCESS','items':[]})), \
         patch.object(main,'submit_order_to_gateway',AsyncMock(return_value='SYNTHETIC_DURABLE_TOOL_RESULT')) as submit, \
         patch.object(main,'amend_order_to_gateway',AsyncMock(return_value='SYNTHETIC_DURABLE_TOOL_RESULT')) as amend, \
         patch.object(main.vector_db,'search_store_products',AsyncMock(return_value=[])) as search:
        await worker._execute_instagram_turn(buffered(),deadline=time.time()+55)
    (search if tool_name=='search_store' else amend).assert_awaited_once()
    (amend if tool_name=='search_store' else search).assert_not_awaited()
    submit.assert_not_awaited()
    assert sdk.await_count==3 and backup.await_count==1
    assert post.await_count==2
    assert post.call_args_list[-1].args[0].endswith('/send-reply')
    payload = post.call_args_list[-1].kwargs['json']
    assert payload['generationOutcome'] == 'DEGRADED'
    assert payload['failureCategory'] == 'TEMPORARY_PROVIDER_ERROR'
    assert not any('/ai-turn/fail' in c.args[0] for c in post.call_args_list)


@pytest.mark.asyncio
async def test_whatsapp_observability_reports_actual_redis_history_count(caplog):
    caplog.set_level(logging.INFO)
    req=main.ChatRequest(seller_id=ai_request().seller_id,user_id='212600000001',message='synthetic catalogue question')
    with patch.object(main.redis_store,'get_history',AsyncMock(return_value=[types.Content(role='user',parts=[types.Part(text='SYNTHETIC_HISTORY')])])), \
         patch.object(main,'get_seller_catalog_context',AsyncMock(return_value=('[]','synthetic',[]))), \
         patch.object(main,'get_active_orders_context',AsyncMock(return_value='')), \
         patch.object(main.gemini_client.aio.models,'generate_content',AsyncMock(return_value=answer())):
        await main.chat_with_agent(req)
    rows=[r.getMessage() for r in caplog.records if 'stage=AI_MODEL_CALL_SUCCEEDED' in r.getMessage()]
    assert len(rows)==1 and 'history_message_count=1' in rows[0] and 'channel=WHATSAPP' in rows[0]
    assert '212600000001' not in caplog.text and 'SYNTHETIC_HISTORY' not in caplog.text


@pytest.mark.asyncio
async def test_model_invocation_limit_stops_fourth_logical_call(caplog):
    caplog.set_level(logging.INFO)
    async def four(req,deadline=None):
        for _ in range(4): await main.call_gemini_with_retry([],None,deadline=deadline)
    with patch.object(main,'_chat_with_agent',side_effect=four), \
         patch.object(main.gemini_client.aio.models,'generate_content',AsyncMock(return_value=answer())) as sdk:
        with pytest.raises(main.ProviderGenerationError) as error: await main.chat_with_agent(ai_request())
    assert sdk.await_count==3 and error.value.failure_category=='INVALID_REQUEST'
    final=[r.getMessage() for r in caplog.records if 'stage=AI_GENERATION_FAILED' in r.getMessage()]
    assert len(final)==1 and 'model_call_index=3' in final[0]


@pytest.mark.asyncio
async def test_context_and_tool_time_are_inside_complete_generation_budget():
    async def slow(req,deadline=None):
        return await main._timed_ai_step('AI_TOOL_CALL','search_store',asyncio.sleep(10))
    with patch.object(main,'GEMINI_DEFAULT_DEADLINE_SECONDS',0.02),patch.object(main,'_chat_with_agent',side_effect=slow):
        started=time.monotonic()
        with pytest.raises(main.ProviderGenerationError) as error: await main.chat_with_agent(ai_request())
    assert error.value.failure_category == 'DEADLINE_EXCEEDED'
    assert time.monotonic()-started < 1


@pytest.mark.asyncio
async def test_segmented_tool_turn_records_real_elapsed_safe_metadata(caplog):
    caplog.set_level(logging.INFO)
    call=0
    async def sdk(**kwargs):
        nonlocal call
        call+=1
        await asyncio.sleep(0.02 if call==1 else 0.03)
        if call==1:
            return NS(candidates=[NS(content=NS(role='model',parts=[NS(function_call=NS(name='search_store',args={'query':'SYNTHETIC'}))]))])
        return answer()
    async def catalogue(*args): await asyncio.sleep(0.01); return None,'synthetic',[]
    async def orders(*args): await asyncio.sleep(0.005); return ''
    async def search(**kwargs): await asyncio.sleep(0.01); return []
    with patch.object(main.gemini_client.aio.models,'generate_content',AsyncMock(side_effect=sdk)), \
         patch.object(main,'get_seller_catalog_context',AsyncMock(side_effect=catalogue)), \
         patch.object(main,'get_active_orders_context',AsyncMock(side_effect=orders)), \
         patch.object(main.vector_db,'search_store_products',AsyncMock(side_effect=search)), \
         patch.object(main.redis_store,'set_value',AsyncMock()),patch.object(main,'guard_tool',return_value=None):
        await main.chat_with_agent(ai_request(message='synthetic catalogue information'))
    rows=[]
    for rec in caplog.records:
        text=rec.getMessage()
        if text.startswith('event=ai_pipeline '): rows.append(dict(part.split('=',1) for part in text.split()[1:] if '=' in part))
    assert len([r for r in rows if r['stage']=='AI_MODEL_CALL_SUCCEEDED'])==2
    assert len([r for r in rows if r['stage']=='AI_TOOL_CALL_SUCCEEDED'])==1
    destination=os.getenv('AI_TIMING_EVIDENCE')
    if destination:
        p=Path(destination); previous=json.loads(p.read_text()) if p.exists() else []
        previous.append({'kind':'ISOLATED_TOOL_TURN_REAL_CLOCK','provider_delay_seconds':[0.02,0.03],'events':rows})
        p.write_text(json.dumps(previous,indent=2)+'\n')


@pytest.mark.asyncio
@pytest.mark.parametrize('channel', ['INSTAGRAM', 'WHATSAPP_MONO', 'WHATSAPP'])
@pytest.mark.parametrize('stage', ['catalogue', 'active_orders', 'history'])
@pytest.mark.parametrize('error', [TimeoutError('PRIVATE_CONTEXT_SENTINEL'), failure(503)])
async def test_context_outage_cannot_be_misclassified_as_provider_fallback(channel, stage, error, caplog):
    from test_shared_fallback import generate
    caplog.set_level(logging.INFO)
    if channel == 'INSTAGRAM' and stage == 'history':
        # Instagram SQL history has already been validated by the claim gateway.
        # Exercise an untyped local failure instead of fabricating a Redis read.
        with patch.object(main, '_chat_with_agent', AsyncMock(side_effect=error)):
            with pytest.raises(main.ProviderGenerationError) as raised:
                await generate(channel)
        assert raised.value.failure_category in {'DEADLINE_EXCEEDED', 'TEMPORARY_PROVIDER_ERROR'}
    else:
        catalogue = AsyncMock(return_value=('[]', 'synthetic', []))
        orders = AsyncMock(return_value='')
        history = AsyncMock(return_value=[])
        {'catalogue': catalogue, 'active_orders': orders, 'history': history}[stage].side_effect = error
        with patch.object(main, 'get_seller_catalog_context', catalogue), \
             patch.object(main, 'get_active_orders_context', orders), \
             patch.object(main.redis_store, 'get_history', history), \
             patch.object(main.gemini_client.aio.models, 'generate_content', AsyncMock()) as sdk:
            with pytest.raises(main.ProviderGenerationError) as raised:
                await generate(channel)
        assert raised.value.failure_category == ('INTERNAL_ERROR' if stage == 'history' else 'CONTEXT_FAILURE')
        sdk.assert_not_awaited()
    assert 'AI_FALLBACK_CREATED' not in caplog.text
    assert 'AI_GENERATION_DEGRADED' not in caplog.text
    assert 'PRIVATE_CONTEXT_SENTINEL' not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize('channel', ['WHATSAPP_MONO', 'WHATSAPP'])
async def test_untyped_history_failure_exports_only_fixed_observation_error(channel):
    from test_shared_fallback import generate
    from unittest.mock import MagicMock
    observation = MagicMock()
    private_error = RuntimeError('PRIVATE_HISTORY_FAILURE_SENTINEL')
    with patch.object(main, 'get_langfuse', return_value=object()), \
         patch.object(main, 'start_langfuse_observation', return_value=observation), \
         patch.object(main, 'enter_langfuse_observation'), \
         patch.object(main, 'exit_langfuse_observation') as exit_observation, \
         patch.object(main.redis_store, 'get_history', AsyncMock(side_effect=private_error)):
        with pytest.raises(main.ProviderGenerationError) as raised:
            await generate(channel)
    assert raised.value.failure_category == 'INTERNAL_ERROR'
    exit_observation.assert_called_once()
    exported = exit_observation.call_args.args[1]
    assert isinstance(exported, main.ProviderGenerationError)
    assert exported.failure_category == 'INTERNAL_ERROR'
    assert exported is not private_error
    assert 'PRIVATE_HISTORY_FAILURE_SENTINEL' not in str(exported)


def sdk_diagnostic_errors():
    """Actual exception classes with synthetic private data that must never be exported."""
    import httpx
    from google.genai.errors import APIError, ClientError, ServerError
    from pydantic import ValidationError
    secret = 'PRIVATE_SDK_ERROR_BODY_SENTINEL'
    request = httpx.Request('POST', 'https://private-sdk.invalid/PRIVATE_URL_SENTINEL?access_token=PRIVATE_TOKEN_SENTINEL')
    families = [
        (httpx.ConnectTimeout(secret, request=request), 'HTTPX', 'CONNECT_TIMEOUT'),
        (httpx.ReadTimeout(secret, request=request), 'HTTPX', 'READ_TIMEOUT'),
        (httpx.WriteTimeout(secret, request=request), 'HTTPX', 'WRITE_TIMEOUT'),
        (httpx.PoolTimeout(secret, request=request), 'HTTPX', 'POOL_TIMEOUT'),
        (httpx.TimeoutException(secret, request=request), 'HTTPX', 'TIMEOUT'),
        (httpx.ReadError(secret, request=request), 'HTTPX', 'READ_ERROR'),
        (httpx.WriteError(secret, request=request), 'HTTPX', 'WRITE_ERROR'),
        (httpx.CloseError(secret, request=request), 'HTTPX', 'CLOSE_ERROR'),
        (httpx.ConnectError(secret, request=request), 'HTTPX', 'CONNECT_ERROR'),
        (httpx.RemoteProtocolError(secret, request=request), 'HTTPX', 'REMOTE_PROTOCOL_ERROR'),
        (httpx.LocalProtocolError(secret, request=request), 'HTTPX', 'LOCAL_PROTOCOL_ERROR'),
        (httpx.ProxyError(secret, request=request), 'HTTPX', 'PROXY_ERROR'),
        (httpx.TransportError(secret, request=request), 'HTTPX', 'TRANSPORT_ERROR'),
        (httpx.RequestError(secret, request=request), 'HTTPX', 'REQUEST_ERROR'),
        (httpx.HTTPError(secret), 'HTTPX', 'HTTP_ERROR'),
        (httpx.HTTPStatusError(secret, request=request, response=httpx.Response(403, request=request, text=secret)),
         'HTTPX', 'HTTP_STATUS_ERROR'),
        (ClientError(400, {'error': {'message': secret, 'status': 'PRIVATE_STATUS_SENTINEL', 'code': 400}}), 'GENAI', 'CLIENT_ERROR'),
        (ServerError(503, {'error': {'message': secret, 'status': 'PRIVATE_STATUS_SENTINEL', 'code': 503}}), 'GENAI', 'SERVER_ERROR'),
        (APIError(418, {'error': {'message': secret, 'status': 'PRIVATE_STATUS_SENTINEL', 'code': 418}}), 'GENAI', 'API_ERROR'),
        (ValidationError.from_exception_data('PRIVATE_VALIDATION_NAME_SENTINEL',
            [{'type': 'int_parsing', 'loc': ('PRIVATE_FIELD_SENTINEL',), 'input': secret}]), 'PYDANTIC', 'VALIDATION_ERROR'),
        (json.JSONDecodeError(secret, 'PRIVATE_JSON_PAYLOAD_SENTINEL', 0), 'JSON', 'JSON_DECODE_ERROR'),
        (TimeoutError(secret), 'PYTHON', 'TIMEOUT'),
        (TypeError(secret), 'PYTHON', 'TYPE_ERROR'),
        (ValueError(secret), 'PYTHON', 'VALUE_ERROR'),
        (RuntimeError(secret), 'PYTHON', 'RUNTIME_ERROR'),
        (KeyError(secret), 'PYTHON', 'KEY_ERROR'),
        (AttributeError(secret), 'PYTHON', 'ATTRIBUTE_ERROR'),
        (NameError(secret), 'PYTHON', 'NAME_ERROR'),
        (NotImplementedError(secret), 'PYTHON', 'NOT_IMPLEMENTED_ERROR'),
        (OSError(secret), 'PYTHON', 'OS_ERROR'),
        (asyncio.CancelledError(secret), 'ASYNC', 'CANCELLED'),
    ]
    return [pytest.param(error, family, kind, id=family + '-' + kind) for error, family, kind in families]


@pytest.mark.asyncio
@pytest.mark.parametrize('channel', ['INSTAGRAM', 'WHATSAPP'])
@pytest.mark.parametrize('error,family,kind', sdk_diagnostic_errors())
async def test_sdk_failure_log_uses_fixed_family_for_both_channels_without_private_data(error, family, kind, channel, caplog):
    caplog.set_level(logging.INFO)
    diagnostic_before = main._model_failure_diagnostic(error)
    req = (ai_request() if channel == 'INSTAGRAM' else main.ChatRequest(
        seller_id='a75fb482-5acc-4c21-9086-e093666814d1', user_id='212600000001',
        conversation_id='44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df', message='Synthetic question'))

    async def turn(request, deadline=None):
        return await main._invoke_gemini(['PRIVATE_INPUT_SENTINEL'], None, timeout=1, attempt=0)

    with patch.object(main.gemini_client.aio.models, 'generate_content', AsyncMock(side_effect=error)) as sdk, \
         patch.object(main, '_chat_with_agent', side_effect=turn), patch.object(main, 'get_langfuse', return_value=None):
        with pytest.raises(asyncio.CancelledError if isinstance(error, asyncio.CancelledError) else main.ProviderGenerationError):
            await main.chat_with_agent(req)

    rows = [rec.getMessage() for rec in caplog.records if 'stage=AI_MODEL_SDK_CALL_FAILED ' in rec.getMessage()]
    assert len(rows) == 1
    assert 'exception_family=' + family in rows[0] and 'error_type=' + kind in rows[0]
    assert 'channel=' + channel in rows[0]
    assert main._model_failure_diagnostic(error) == diagnostic_before
    sdk.assert_awaited_once()
    for private in ['PRIVATE_SDK_ERROR_BODY_SENTINEL', 'PRIVATE_URL_SENTINEL', 'PRIVATE_TOKEN_SENTINEL',
                    'PRIVATE_STATUS_SENTINEL', 'PRIVATE_VALIDATION_NAME_SENTINEL', 'PRIVATE_FIELD_SENTINEL',
                    'PRIVATE_JSON_PAYLOAD_SENTINEL', 'PRIVATE_INPUT_SENTINEL', 'private-sdk.invalid']:
        assert private not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize('channel', ['INSTAGRAM', 'WHATSAPP'])
async def test_unclassified_malicious_error_name_message_never_leaks_or_changes_unknown_policy(channel, caplog):
    caplog.set_level(logging.INFO)

    def prohibited_stringify(self):
        raise AssertionError('Error data must not be rendered')

    private_error_class = type('PRIVATE_DYNAMIC_CLASS_SENTINEL', (Exception,),
                               {'__str__': prohibited_stringify, '__repr__': prohibited_stringify})
    error = private_error_class('PRIVATE_EXCEPTION_ARG_SENTINEL')
    assert main._sdk_failure_family(error) == ('UNCLASSIFIED', 'UNCLASSIFIED')
    assert main._model_failure_diagnostic(error) == ('UNKNOWN', 0)
    req = (ai_request() if channel == 'INSTAGRAM' else main.ChatRequest(
        seller_id='a75fb482-5acc-4c21-9086-e093666814d1', user_id='212600000001', message='Synthetic question'))

    async def turn(request, deadline=None):
        return await main.call_gemini_with_retry(['PRIVATE_INPUT_SENTINEL'], None, deadline=deadline)

    with patch.object(main.gemini_client.aio.models, 'generate_content', AsyncMock(side_effect=error)) as sdk, \
         patch.object(main, '_chat_with_agent', side_effect=turn), patch.object(main, 'get_langfuse', return_value=None), \
         patch.object(main, 'call_backup_llm', AsyncMock()) as backup:
        with pytest.raises(main.ProviderGenerationError) as raised:
            await main.chat_with_agent(req)
    assert raised.value.failure_category == 'UNKNOWN' and raised.value.status_code == 0
    sdk.assert_awaited_once(); backup.assert_not_awaited()
    assert 'exception_family=UNCLASSIFIED error_type=UNCLASSIFIED' in caplog.text
    assert 'AI_FALLBACK_CREATED' not in caplog.text and 'AI_GENERATION_DEGRADED' not in caplog.text
    assert 'AI_MODEL_RETRY_SCHEDULED' not in caplog.text
    for private in ['PRIVATE_DYNAMIC_CLASS_SENTINEL', 'PRIVATE_EXCEPTION_ARG_SENTINEL', 'PRIVATE_INPUT_SENTINEL']:
        assert private not in caplog.text
