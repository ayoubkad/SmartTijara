"""Offline Langfuse regression checks using the installed SDK and an in-memory exporter."""
import asyncio
import importlib.util
import json
import unittest
import uuid
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock, patch

from langfuse import Langfuse
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter

from app.langfuse_tracing import (
    enter_langfuse_observation,
    exit_langfuse_observation,
    gemini_usage_details,
    mark_langfuse_observation_error,
    safe_user_id,
    start_langfuse_observation,
    update_langfuse_observation,
)


class LangfuseContextTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.exporter = InMemorySpanExporter()
        self.client = Langfuse(
            public_key=f"pk-lf-test-{uuid.uuid4().hex}",
            secret_key="sk-lf-offline-test",
            tracing_enabled=True,
            tracer_provider=TracerProvider(),
            span_exporter=self.exporter,
        )
        self.addCleanup(self.client.shutdown)

    def finished(self):
        self.client.flush()
        return {span.name: span for span in self.exporter.get_finished_spans()}

    def root(self, name, session):
        return start_langfuse_observation(
            self.client,
            name=name,
            trace_attributes={
                "session_id": session,
                "user_id": safe_user_id("212600000001"),
                "tags": ["test"],
                "trace_name": name,
            },
        )

    def test_root_and_generation_inherit_attributes_and_finish(self):
        root_cm = self.root("api.chat", "session-one")
        self.assertIsNotNone(enter_langfuse_observation(root_cm))
        child_cm = start_langfuse_observation(
            self.client, name="gemini.generate_content", as_type="generation", model="gemini-2.5-flash"
        )
        child = enter_langfuse_observation(child_cm)
        self.assertIsNotNone(child)
        update_langfuse_observation(child, usage_details={"input": 10, "output": 5, "total": 15})
        exit_langfuse_observation(child_cm)
        exit_langfuse_observation(root_cm)

        with start_langfuse_observation(self.client, name="next-request"):
            pass

        spans = self.finished()
        root, child = spans["api.chat"], spans["gemini.generate_content"]
        for span in (root, child):
            self.assertEqual(span.attributes["session.id"], "session-one")
            self.assertEqual(span.attributes["user.id"], safe_user_id("212600000001"))
            self.assertEqual(span.attributes["langfuse.trace.name"], "api.chat")
            self.assertEqual(span.attributes["langfuse.trace.tags"], ("test",))
            self.assertIsNotNone(span.end_time)
        self.assertEqual(child.parent.span_id, root.context.span_id)
        self.assertEqual(child.context.trace_id, root.context.trace_id)
        self.assertEqual(json.loads(child.attributes["langfuse.observation.usage_details"]),
                         {"input": 10, "output": 5, "total": 15})
        self.assertNotIn("session.id", spans["next-request"].attributes)
        self.assertNotIn("user.id", spans["next-request"].attributes)

    async def test_concurrent_requests_keep_separate_sessions(self):
        async def request(session):
            with self.root(f"root-{session}", session):
                await asyncio.sleep(0)
                with start_langfuse_observation(self.client, name=f"child-{session}"):
                    await asyncio.sleep(0)

        await asyncio.gather(request("one"), request("two"))
        spans = self.finished()
        for session in ("one", "two"):
            root, child = spans[f"root-{session}"], spans[f"child-{session}"]
            self.assertEqual(root.attributes["session.id"], session)
            self.assertEqual(child.attributes["session.id"], session)
            self.assertEqual(child.parent.span_id, root.context.span_id)
        self.assertNotEqual(spans["root-one"].context.trace_id, spans["root-two"].context.trace_id)

    def test_exception_finishes_trace_and_detaches_attributes(self):
        root_cm = self.root("failed-request", "failed-session")
        enter_langfuse_observation(root_cm)
        exit_langfuse_observation(root_cm, RuntimeError("offline test failure"))
        with start_langfuse_observation(self.client, name="following-request"):
            pass
        spans = self.finished()
        self.assertIsNotNone(spans["failed-request"].end_time)
        self.assertNotIn("session.id", spans["following-request"].attributes)

    def test_failed_generation_exports_error_without_provider_content(self):
        with start_langfuse_observation(
            self.client, name="failed-generation", as_type="generation", model="gemini-2.5-flash"
        ) as generation:
            mark_langfuse_observation_error(
                generation, status_message="Gemini client request failed", status_code=429
            )
        span = self.finished()["failed-generation"]
        self.assertEqual(span.attributes["langfuse.observation.level"], "ERROR")
        self.assertEqual(span.attributes["langfuse.observation.status_message"],
                         "Gemini client request failed (HTTP 429)")
        self.assertIsNotNone(span.end_time)

    def test_non_numeric_error_code_cannot_leak_provider_content(self):
        with start_langfuse_observation(
            self.client, name="unknown-generation-error", as_type="generation"
        ) as generation:
            mark_langfuse_observation_error(
                generation, status_message="Gemini request failed", status_code="sensitive-provider-message"
            )
        span = self.finished()["unknown-generation-error"]
        self.assertEqual(span.attributes["langfuse.observation.level"], "ERROR")
        self.assertEqual(span.attributes["langfuse.observation.status_message"], "Gemini request failed")


class GeminiUsageTests(unittest.TestCase):
    def test_older_google_sdk_preserves_thinking_usage_from_total(self):
        from google.genai.types import GenerateContentResponseUsageMetadata

        response = SimpleNamespace(usage_metadata=GenerateContentResponseUsageMetadata(
            prompt_token_count=100, cached_content_token_count=40,
            candidates_token_count=20, total_token_count=150,
        ))
        self.assertEqual(gemini_usage_details(response),
                         {"input": 60, "input_cached_tokens": 40, "output": 50, "total": 150})

    def test_cached_input_and_thinking_are_counted_once(self):
        response = SimpleNamespace(usage_metadata=SimpleNamespace(
            prompt_token_count=100, cached_content_token_count=40,
            candidates_token_count=20, thoughts_token_count=30, total_token_count=150,
        ))
        self.assertEqual(gemini_usage_details(response),
                         {"input": 60, "input_cached_tokens": 40, "output": 50, "total": 150})

    def test_dictionary_usage_derives_total_without_double_counting(self):
        response = {"usage_metadata": {
            "prompt_token_count": 100, "cached_content_token_count": 40,
            "candidates_token_count": 20, "thoughts_token_count": 30,
        }}
        self.assertEqual(gemini_usage_details(response),
                         {"input": 60, "input_cached_tokens": 40, "output": 50, "total": 150})

    def test_missing_usage_does_not_invent_token_counts(self):
        self.assertIsNone(gemini_usage_details(SimpleNamespace()))
        self.assertIsNone(gemini_usage_details({"usage_metadata": {}}))

    def test_invalid_counts_are_ignored(self):
        response = {"usage_metadata": {
            "prompt_token_count": -1, "candidates_token_count": "5", "thoughts_token_count": True,
        }}
        self.assertIsNone(gemini_usage_details(response))


class IngestionTracingTests(unittest.IsolatedAsyncioTestCase):
    async def test_empty_poll_does_not_create_traces_or_run_ingestion(self):
        fake_db = SimpleNamespace(encode_passages_batch=AsyncMock(), vector_db=MagicMock())
        fake_metrics = SimpleNamespace(
            InstrumentedRedis=MagicMock(), REDIS_STREAM_LAG=MagicMock(), REDIS_STREAM_PENDING=MagicMock(),
        )
        spec = importlib.util.spec_from_file_location(
            "offline_ingestion_worker", Path(__file__).parent / "app" / "worker.py"
        )
        worker_module = importlib.util.module_from_spec(spec)
        with patch.dict("sys.modules", {"app.db": fake_db, "app.metrics": fake_metrics}):
            with patch("redis.asyncio.from_url"):
                spec.loader.exec_module(worker_module)

        with patch.object(worker_module, "get_langfuse") as get_client:
            with patch.object(worker_module, "start_langfuse_observation") as start_observation:
                await worker_module.ingestion_worker._process_batch([])
        get_client.assert_not_called()
        start_observation.assert_not_called()
        fake_db.encode_passages_batch.assert_not_awaited()
        worker_module.ingestion_worker.redis.xack.assert_not_called()


if __name__ == "__main__":
    unittest.main()
