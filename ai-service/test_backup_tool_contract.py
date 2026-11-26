"""Exercise the exact backup adapter without importing application lifecycles."""
import ast
from contextlib import asynccontextmanager
import json
import logging
import os
from pathlib import Path
import time
from types import SimpleNamespace
import unittest
from unittest.mock import AsyncMock, patch

from google.genai import types


@asynccontextmanager
async def provider_slot(*arguments):
    yield


def adapter_namespace():
    source = Path(__file__).parent / "app" / "main.py"
    selected_names = {"GeminiServerUnavailableError", "ProviderGenerationError", "MockGeminiPart",
                      "MockGeminiContent", "MockGeminiCandidate", "MockGeminiResponse", "call_backup_llm"}
    selected = [node for node in ast.parse(source.read_text()).body
                if isinstance(node, (ast.ClassDef, ast.AsyncFunctionDef)) and node.name in selected_names]
    namespace = {"os": os, "json": json, "time": time, "types": types,
                 "log": logging.getLogger(__name__), "ai_provider_slot": provider_slot}
    exec(compile(ast.Module(body=selected, type_ignores=[]), str(source), "exec"), namespace)
    return namespace


class BackupToolContractTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.namespace = adapter_namespace()
        self.environment = patch.dict(os.environ, {"BACKUP_LLM_URL": "https://synthetic.invalid/v1/chat/completions",
                                                   "BACKUP_LLM_API_KEY": "", "BACKUP_LLM_MODEL": "synthetic"})
        self.environment.start()
        self.addCleanup(self.environment.stop)

    async def invoke(self, message, config=None, anthropic=False, contents=None):
        payload = {"content": message} if anthropic else {"choices": [{"message": message}]}
        response = SimpleNamespace(raise_for_status=lambda: None, json=lambda: payload)
        self.namespace["http_post"] = AsyncMock(return_value=response)
        if anthropic:
            os.environ["BACKUP_LLM_URL"] = "https://api.anthropic.com/v1/messages"
        return await self.namespace["call_backup_llm"](
            contents if contents is not None else [
                types.Content(role="user", parts=[types.Part(text="Synthetic customer")])],
            config or types.GenerateContentConfig(system_instruction="Synthetic system"))

    async def test_preserves_all_native_calls_and_mixed_text_in_order(self):
        calls = [{"type": "function", "function": {"name": "search_store", "arguments": '{"query":"oil"}'}},
                 {"type": "function", "function": {"name": "search_store", "arguments": '{"query":"dates"}'}}]
        result = await self.invoke({"content": "Untrusted accompanying text", "tool_calls": calls})
        parts = result.candidates[0].content.parts
        self.assertEqual([part.function_call.name for part in parts[:-1]], ["search_store", "search_store"])
        self.assertEqual([part.function_call.args for part in parts[:-1]], [{"query": "oil"}, {"query": "dates"}])
        self.assertEqual([part.function_call.id for part in parts[:-1]], ["backup_call_1_0", "backup_call_1_1"])
        self.assertEqual(parts[-1].text, "Untrusted accompanying text")

    async def test_parallel_tool_results_continue_with_preserved_provider_ids(self):
        calls = [{"id": "native_oil", "type": "function", "function": {
            "name": "search_store", "arguments": '{"query":"oil"}'}},
                 {"id": "native_dates", "type": "function", "function": {
                     "name": "search_store", "arguments": '{"query":"dates"}'}}]
        first = await self.invoke({"content": "Searching", "tool_calls": calls})
        self.assertEqual([part.function_call.id for part in first.candidates[0].content.parts[:-1]],
                         ["native_oil", "native_dates"])
        contents = [types.Content(role="user", parts=[types.Part(text="Find both")]),
                    first.candidates[0].content,
                    types.Content(role="user", parts=[
                        types.Part(function_response=types.FunctionResponse(
                            id="native_dates", name="search_store", response={"result": ["dates"]})),
                        types.Part(function_response=types.FunctionResponse(
                            id="native_oil", name="search_store", response={"result": ["oil"]})),
                    ])]
        await self.invoke({"content": "Information only"}, contents=contents)
        messages = self.namespace["http_post"].await_args.kwargs["json"]["messages"]
        assistant = messages[2]
        self.assertEqual(assistant["role"], "assistant")
        self.assertEqual(assistant["content"], "Searching")
        self.assertEqual([call["id"] for call in assistant["tool_calls"]], ["native_oil", "native_dates"])
        self.assertEqual([json.loads(call["function"]["arguments"]) for call in assistant["tool_calls"]],
                         [{"query": "oil"}, {"query": "dates"}])
        self.assertEqual(messages[3:], [
            {"role": "tool", "tool_call_id": "native_dates", "content": '{"result": ["dates"]}'},
            {"role": "tool", "tool_call_id": "native_oil", "content": '{"result": ["oil"]}'},
        ])

    async def test_gemini_calls_without_ids_match_responses_by_name_and_order(self):
        contents = [types.Content(role="model", parts=[
            types.Part(function_call=types.FunctionCall(name="search_store", args={"query": "oil"})),
            types.Part(function_call=types.FunctionCall(name="search_store", args={"query": "dates"})),
        ]), types.Content(role="user", parts=[
            types.Part(function_response=types.FunctionResponse(name="search_store", response={"result": "oil"})),
            types.Part(function_response=types.FunctionResponse(name="search_store", response={"result": "dates"})),
        ])]
        await self.invoke({"content": "Information only"}, contents=contents)
        messages = self.namespace["http_post"].await_args.kwargs["json"]["messages"]
        self.assertEqual([call["id"] for call in messages[1]["tool_calls"]],
                         ["gemini_call_0_0", "gemini_call_0_1"])
        self.assertEqual([message["tool_call_id"] for message in messages[2:]],
                         ["gemini_call_0_0", "gemini_call_0_1"])

    async def test_incomplete_or_mismatched_tool_context_fails_before_http(self):
        call = {"function_call": {"id": "native", "name": "search_store", "args": {"query": "oil"}}}
        response = {"function_response": {"id": "native", "name": "search_store", "response": {"result": []}}}
        malformed = [
            [{"role": "model", "parts": [call]}],
            [{"role": "user", "parts": [response]}],
            [{"role": "model", "parts": [call]}, {"role": "user", "parts": [
                {"function_response": {"id": "other", "name": "search_store", "response": {}}}]}],
            [{"role": "model", "parts": [call]}, {"role": "user", "parts": [
                {"function_response": {"id": "native", "name": "submit_order", "response": {}}}]}],
            [{"role": "model", "parts": [call, call]}, {"role": "user", "parts": [response, response]}],
            [{"role": "model", "parts": [call]}, {"role": "user", "parts": [response, response]}],
            [{"role": "model", "parts": [call]}, {"role": "user", "parts": [{"text": "not a result"}]}],
            [{"role": "model", "parts": [call]}, {"role": "user", "parts": [response, {"text": "mixed"}]}],
        ]
        for contents in malformed:
            with self.subTest(contents=contents):
                with self.assertRaises(self.namespace["ProviderGenerationError"]) as captured:
                    await self.invoke({"content": "Unused"}, contents=contents)
                self.assertEqual(captured.exception.failure_category, "INVALID_REQUEST")
                self.namespace["http_post"].assert_not_awaited()

    async def test_media_and_anthropic_tool_context_fail_before_http(self):
        media = types.Content(role="user", parts=[types.Part(
            inline_data=types.Blob(mime_type="image/png", data=b"synthetic"))])
        with self.assertRaises(self.namespace["ProviderGenerationError"]):
            await self.invoke({"content": "Unused"}, contents=[media])
        self.namespace["http_post"].assert_not_awaited()
        contents = [types.Content(role="model", parts=[types.Part(function_call=types.FunctionCall(
            name="search_store", args={"query": "oil"}))])]
        with self.assertRaises(self.namespace["ProviderGenerationError"]):
            await self.invoke([], anthropic=True, contents=contents)
        self.namespace["http_post"].assert_not_awaited()

    async def test_anthropic_tool_declarations_fail_before_http(self):
        config = types.GenerateContentConfig(tools=[types.Tool(function_declarations=[
            types.FunctionDeclaration(name="search_store", parameters=types.Schema(type="OBJECT"))])])
        with self.assertRaises(self.namespace["ProviderGenerationError"]):
            await self.invoke([], config=config, anthropic=True)
        self.namespace["http_post"].assert_not_awaited()

    async def test_invalid_or_duplicate_provider_call_ids_are_rejected(self):
        for identifiers in (("same", "same"), ("", "second"), (False, "second")):
            with self.subTest(identifiers=identifiers):
                calls = [{"id": identifier, "function": {"name": "search_store", "arguments": "{}"}}
                         for identifier in identifiers]
                with self.assertRaises(self.namespace["ProviderGenerationError"]):
                    await self.invoke({"tool_calls": calls})

    async def test_invalid_arguments_are_not_replaced_with_empty_objects(self):
        for arguments in ("invalid", "[]", "null", "true", '{"query":"oil","query":"dates"}', None, {}):
            with self.subTest(arguments=arguments):
                with self.assertRaises(self.namespace["ProviderGenerationError"]) as captured:
                    await self.invoke({"tool_calls": [{"function": {"name": "search_store", "arguments": arguments}}]})
                self.assertEqual(captured.exception.failure_category, "INVALID_RESPONSE")

    async def test_invalid_second_call_cannot_be_silently_discarded(self):
        calls = [{"function": {"name": "search_store", "arguments": '{"query":"oil"}'}},
                 {"function": {"name": "submit_order", "arguments": "broken"}}]
        with self.assertRaises(self.namespace["ProviderGenerationError"]):
            await self.invoke({"tool_calls": calls})

    async def test_nested_schema_preserves_items_confirmation_and_required_keys(self):
        parameters = types.Schema(type="OBJECT", properties={
            "items": types.Schema(type="ARRAY", items=types.Schema(type="OBJECT", properties={
                "product_id": types.Schema(type="STRING"), "quantity": types.Schema(type="INTEGER"),
            }, required=["product_id", "quantity"])),
            "confirmation": types.Schema(type="OBJECT", properties={
                "intent": types.Schema(type="STRING", enum=["CONFIRM_ORDER", "UNCLEAR"]),
                "explicit_approval": types.Schema(type="BOOLEAN"),
            }, required=["intent", "explicit_approval"]),
        }, required=["items", "confirmation"])
        config = types.GenerateContentConfig(tools=[types.Tool(function_declarations=[
            types.FunctionDeclaration(name="submit_order", description="Synthetic", parameters=parameters)])])
        await self.invoke({"content": "Information only"}, config)
        body = self.namespace["http_post"].await_args.kwargs["json"]
        schema = body["tools"][0]["function"]["parameters"]
        self.assertEqual(schema["type"], "object")
        self.assertEqual(schema["required"], ["items", "confirmation"])
        item_schema = schema["properties"]["items"]["items"]
        self.assertEqual(item_schema["required"], ["product_id", "quantity"])
        self.assertEqual(item_schema["properties"]["quantity"]["type"], "integer")
        confirmation = schema["properties"]["confirmation"]
        self.assertEqual(confirmation["properties"]["intent"]["enum"], ["CONFIRM_ORDER", "UNCLEAR"])
        self.assertEqual(confirmation["properties"]["explicit_approval"]["type"], "boolean")

    async def test_anthropic_tool_use_rejects_instead_of_discarding_it(self):
        with self.assertRaises(self.namespace["ProviderGenerationError"]):
            await self.invoke([{"type": "text", "text": "Looks successful"},
                               {"type": "tool_use", "name": "submit_order", "input": {}}], anthropic=True)

    async def test_anthropic_text_only_response_remains_supported(self):
        result = await self.invoke([{"type": "text", "text": "Information only"}], anthropic=True)
        self.assertEqual(result.text, "Information only")


if __name__ == "__main__":
    unittest.main()
