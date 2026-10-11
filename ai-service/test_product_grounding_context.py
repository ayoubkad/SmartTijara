"""Synthetic grounding cache contracts, isolated from application imports and IO.

The standalone runner copies this file outside conftest.py. Functions come from
the current main.py AST: no substitute implementation, dotenv, clients or model.
"""
from __future__ import annotations

import ast
import asyncio
import copy
import hashlib
import json
import logging
import math
import os
from pathlib import Path
import time
from types import SimpleNamespace as NS
import unittest
from unittest.mock import AsyncMock, patch
import uuid
from datetime import datetime, timezone


SELLER = "a75fb482-5acc-4c21-9086-e093666814d1"
CONVERSATION = "6ffebd96-d8c7-420c-a943-bd677ce6a25b"
INTEGRATION = "45d26d32-a17d-4d90-9d0a-4514b126c7ca"
OTHER = "39738357-a9aa-49f5-b8a6-a63fa0e07777"
PRODUCT = "8c93183b-ff9d-4d2f-8934-d97c70679775"
NAME = "Balance Cuisine Digitale 5kg"
REPLY = "Synthetic product presentation, not a purchase or confirmation."
NOW = 1_700_000_200.0
SENT = NOW - 50
SOURCE = SENT - 10


def production_namespace():
    source = Path(os.environ.get("SMARTTIJARA_GROUNDING_SOURCE", Path(__file__).parent / "app" / "main.py"))
    definitions = {node.name: node for node in ast.parse(source.read_text()).body
                   if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))}
    wanted = {"presented_product_context", "remember_presented_product", "get_secure_session_key"}
    for name in tuple(wanted):
        if name not in definitions:
            raise AssertionError(f"Missing production helper: {name}")
    pending = list(wanted)
    while pending:
        for node in ast.walk(definitions[pending.pop()]):
            if isinstance(node, ast.Name) and node.id in definitions and node.id not in wanted:
                wanted.add(node.id)
                pending.append(node.id)
    body = [ast.ImportFrom(module="__future__", names=[ast.alias(name="annotations")], level=0)]
    body.extend(copy.deepcopy(definitions[name]) for name in wanted)
    for node in body:
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
            node.decorator_list = []
    store = NS(get_value=AsyncMock(), set_value=AsyncMock())
    namespace = {"hashlib": hashlib, "json": json, "time": time, "uuid": uuid,
                 "math": math, "datetime": datetime, "timezone": timezone,
                 "redis_store": store, "log": logging.getLogger("synthetic-grounding"),
                 "_trace_pipeline": lambda *args, **kwargs: None,
                 "NULL_SYNONYMS": {"", "none", "null", "undefined"}}
    exec(compile(ast.fix_missing_locations(ast.Module(body=body, type_ignores=[])), str(source), "exec"), namespace)
    return namespace, store


def request(**changes):
    value = {"seller_id": SELLER, "channel": "INSTAGRAM", "user_id": "1234567890123",
             "conversation_id": CONVERSATION, "integration_id": uuid.UUID(INTEGRATION),
             "request_id": uuid.UUID("74289ebe-8adc-4d35-9ee9-4c7f1d8c0c64"),
             "message_id": "synthetic-next", "message": "عجبني هذا صيفطو ليا",
             "message_fragments": [NS(message_id="synthetic-next", timestamp=NOW, content="عجبني هذا صيفطو ليا")],
             "history": [NS(role="AI", content=REPLY, createdAt=datetime.fromtimestamp(SENT, timezone.utc))]}
    value.update(changes)
    return NS(**value)


def record(**changes):
    value = {"sellerId": SELLER, "integrationId": INTEGRATION, "conversationId": CONVERSATION,
             "productId": PRODUCT, "productName": NAME, "sourceMessageIds": ["synthetic-offer-source"],
             "sourceTimestamp": SOURCE, "sentAt": SENT,
             "replyHash": hashlib.sha256(REPLY.encode()).hexdigest()}
    value.update(changes)
    return value


class ProductGroundingContextTest(unittest.TestCase):
    def setUp(self):
        self.namespace, self.store = production_namespace()

    def load(self, req=None, cached=None):
        self.store.get_value.return_value = json.dumps(record() if cached is None else cached)
        with patch.object(time, "time", return_value=NOW):
            return asyncio.run(self.namespace["presented_product_context"](req or request()))

    def remember(self, reference, req=None):
        req = req or request(message_fragments=[NS(message_id="synthetic-presented", timestamp=NOW - 1,
                                                  content="Synthetic catalog question")])
        with patch.object(time, "time", return_value=NOW):
            return asyncio.run(self.namespace["remember_presented_product"](req, reference, REPLY))

    def test_trusted_single_product_survives_two_turns_with_original_catalog_identity(self):
        prompt = self.load()
        self.assertIn(PRODUCT, prompt)
        self.assertIn(NAME, prompt)
        key = "last_product:" + self.namespace["get_secure_session_key"](SELLER, request().user_id, "INSTAGRAM", CONVERSATION)
        self.store.get_value.assert_awaited_once_with(key)
        self.store.set_value.assert_not_awaited()

    def test_customer_languages_do_not_rewrite_product_identity(self):
        for message in ("عجبني هذا صيفطو ليا", "أرسل لي هذا", "Envoyez-moi celui-ci", "Send this one"):
            with self.subTest(language_text=message):
                prompt = self.load(request(message=message))
                self.assertIn(PRODUCT, prompt)
                self.assertIn(NAME, prompt)

    def test_missing_integration_does_not_consult_bare_legacy_memory(self):
        self.assertEqual("", self.load(request(integration_id=None)))
        self.store.get_value.assert_not_awaited()

    def test_whatsapp_existing_memory_path_is_untouched(self):
        self.assertEqual("", self.load(request(channel="WHATSAPP")))
        self.remember({"product_id": PRODUCT, "product_name": NAME}, request(channel="WHATSAPP"))
        self.store.get_value.assert_not_awaited()
        self.store.set_value.assert_not_awaited()

    def test_legacy_bare_uuid_cannot_become_trusted_instagram_reference(self):
        self.assertEqual("", self.load(cached=PRODUCT))

    def test_invalid_json_is_an_empty_hint_without_customer_payload_leak(self):
        self.store.get_value.return_value = "SYNTHETIC_PRIVATE_MARKER {"
        with patch.object(time, "time", return_value=NOW):
            self.assertEqual("", asyncio.run(self.namespace["presented_product_context"](request())))

    def test_reference_requires_actual_sent_ai_history(self):
        for history in ([], [NS(role="HUMAN", content=REPLY, createdAt=datetime.fromtimestamp(SENT, timezone.utc))],
                        [NS(role="AI", content="different synthetic response", createdAt=datetime.fromtimestamp(SENT, timezone.utc))],
                        [NS(role="AI", content=REPLY, createdAt=None)]):
            with self.subTest(history_kind=str(history[0].role) if history else "none"):
                self.assertEqual("", self.load(request(history=history)))

    def test_later_sent_reply_does_not_ground_an_earlier_delayed_source(self):
        history = [NS(role="AI", content=REPLY, createdAt=datetime.fromtimestamp(NOW + 1, timezone.utc))]
        self.assertEqual("", self.load(request(history=history)))

    def test_replay_source_cannot_reuse_its_own_presentation(self):
        fragments = [NS(message_id="synthetic-offer-source", timestamp=NOW, content="synthetic replay")]
        self.assertEqual("", self.load(request(message_fragments=fragments)))

    def test_earliest_source_in_a_batch_controls_reference_chronology(self):
        fragments = [NS(message_id="later-source", timestamp=NOW, content="later"),
                     NS(message_id="delayed-earlier-source", timestamp=SENT - 1, content="earlier")]
        self.assertEqual("", self.load(request(message_fragments=fragments)))

    def test_cache_transport_failure_is_not_checkout_permission(self):
        self.store.get_value.side_effect = RuntimeError("SYNTHETIC_PRIVATE_CACHE_ERROR")
        with patch.object(time, "time", return_value=NOW):
            self.assertEqual("", asyncio.run(self.namespace["presented_product_context"](request())))

    def test_small_reference_uses_same_key_and_existing_300_second_expiry(self):
        self.remember({"product_id": PRODUCT, "product_name": NAME})
        self.store.set_value.assert_awaited_once()
        args, kwargs = self.store.set_value.call_args
        self.assertTrue(args[0].startswith("last_product:"))
        self.assertEqual(300, kwargs.get("expire", args[2] if len(args) > 2 else None))
        saved = json.loads(args[1])
        self.assertEqual(PRODUCT, saved["productId"])
        self.assertEqual(NAME, saved["productName"])
        self.assertEqual(SELLER, saved["sellerId"])
        self.assertEqual(CONVERSATION, saved["conversationId"])
        self.assertEqual(INTEGRATION, saved["integrationId"])
        self.assertEqual(hashlib.sha256(REPLY.encode()).hexdigest(), saved["replyHash"])
        self.assertNotIn("price", saved)
        self.assertNotIn("stock", saved)
        self.assertNotIn(REPLY, args[1])

    def test_ambiguous_new_offer_invalidates_old_product_on_the_same_key(self):
        self.remember(None)
        self.store.set_value.assert_awaited_once()
        self.assertIsNone(json.loads(self.store.set_value.call_args.args[1]))

    def test_second_product_replaces_previous_reference_not_an_order(self):
        self.remember({"product_id": OTHER, "product_name": "Synthetic Product B"})
        saved = json.loads(self.store.set_value.call_args.args[1])
        self.assertEqual(OTHER, saved["productId"])
        self.assertNotIn("orderId", saved)
        self.assertNotIn("checkoutId", saved)
        self.assertNotIn("confirmation", saved)

    def test_no_authoritative_fragments_cannot_ground_or_remember(self):
        req = request(message_fragments=None)
        self.assertEqual("", self.load(req))
        self.remember({"product_id": PRODUCT, "product_name": NAME}, req)
        self.store.set_value.assert_not_awaited()

    def test_nonfinite_second_fragment_cannot_hide_behind_a_valid_minimum(self):
        fragments = [NS(message_id="valid-current", timestamp=NOW, content="synthetic valid"),
                     NS(message_id="invalid-current", timestamp=float("nan"), content="synthetic invalid")]
        self.assertEqual("", self.load(request(message_fragments=fragments)))

    def test_nonfinite_second_fragment_cannot_be_saved_using_a_valid_maximum(self):
        fragments = [NS(message_id="valid-presented", timestamp=NOW - 1, content="synthetic valid"),
                     NS(message_id="invalid-presented", timestamp=float("nan"), content="synthetic invalid")]
        self.remember({"product_id": PRODUCT, "product_name": NAME}, request(message_fragments=fragments))
        self.store.set_value.assert_not_awaited()


def _invalid_record_test(changes):
    def test(self):
        self.assertEqual("", self.load(cached=record(**changes)))
    return test


for _name, _changes in {
    "foreign_seller": {"sellerId": OTHER},
    "other_conversation": {"conversationId": OTHER},
    "replaced_connection": {"integrationId": OTHER},
    "unknown_product_format": {"productId": "invalid UUID"},
    "expired": {"sentAt": NOW - 301},
    "future_presentation": {"sentAt": NOW + 1},
    "presentation_equal_to_current_source": {"sentAt": NOW},
    "future_source": {"sourceTimestamp": NOW + 1},
    "non_finite_source": {"sourceTimestamp": float("nan")},
    "non_finite_sent_time": {"sentAt": float("inf")},
    "boolean_time": {"sentAt": True},
    "missing_source_ids": {"sourceMessageIds": []},
    "malformed_source_ids": {"sourceMessageIds": "synthetic-not-an-array"},
    "bad_hash": {"replyHash": "invalid"},
}.items():
    setattr(ProductGroundingContextTest, f"test_rejects_{_name}", _invalid_record_test(_changes))


if __name__ == "__main__":
    unittest.main()
