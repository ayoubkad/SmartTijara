"""Pure response boundary tests: no application startup, database, transport or provider."""
from enum import Enum
import json
from types import SimpleNamespace
import unittest

from app.model_response import inspect_model_response, validate_reply_envelope


def response_with_parts(parts, finish_reason=None):
    return SimpleNamespace(candidates=[SimpleNamespace(
        content=SimpleNamespace(role="model", parts=parts), finish_reason=finish_reason)])


class ModelResponseValidationTests(unittest.TestCase):
    def test_valid_sdk_style_text(self):
        content = json.dumps({"reply_text": "Votre panier reste à vérifier."})
        output = inspect_model_response(response_with_parts([SimpleNamespace(text=content)]))
        self.assertIsNone(output.reason)
        self.assertEqual(output.text, content)
        self.assertEqual(output.function_calls, ())
        self.assertIsNone(validate_reply_envelope(output.text))

    def test_dictionary_response_and_camelcase_native_calls(self):
        response = {"candidates": [{"finishReason": "STOP", "content": {
            "role": "model", "parts": [{"functionCall": {
                "name": "search_store", "args": {"query": "huile"}, "id": "call_1"}}]}}]}
        output = inspect_model_response(response)
        self.assertIsNone(output.reason)
        self.assertEqual(output.function_calls[0].name, "search_store")
        self.assertEqual(output.function_calls[0].args, {"query": "huile"})
        self.assertEqual(output.function_calls[0].id, "call_1")

    def test_missing_snakecase_value_does_not_hide_camelcase_call(self):
        output = inspect_model_response(response_with_parts([{
            "function_call": None, "functionCall": {"name": "search_store", "args": {"query": "huile"}}}]))
        self.assertIsNone(output.reason)
        self.assertEqual(len(output.function_calls), 1)

    def test_multiple_calls_preserve_order_arguments_and_identifiers(self):
        arguments = [{"query": "huile"}, {"query": "dattes"}]
        parts = [SimpleNamespace(function_call=SimpleNamespace(name="search_store", args=values, id=str(index)))
                 for index, values in enumerate(arguments)]
        output = inspect_model_response(response_with_parts(parts))
        self.assertIsNone(output.reason)
        self.assertEqual([call.args for call in output.function_calls], arguments)
        self.assertEqual([call.id for call in output.function_calls], ["0", "1"])
        self.assertIs(output.function_calls[0].args, arguments[0])

    def test_separate_call_and_prose_parts_remain_explicit(self):
        output = inspect_model_response(response_with_parts([
            {"text": "Recherche en cours."},
            {"function_call": {"name": "search_store", "args": {"query": "huile"}}}]))
        self.assertIsNone(output.reason)
        self.assertEqual(output.text, "Recherche en cours.")
        self.assertEqual(len(output.function_calls), 1)

    def test_same_part_cannot_hold_text_and_call(self):
        output = inspect_model_response(response_with_parts([{
            "text": "Commande confirmée", "function_call": {"name": "submit_order", "args": {}}}]))
        self.assertEqual(output.reason, "MALFORMED_FUNCTION_CALL")
        self.assertEqual(output.function_calls, ())

    def test_json_fragments_are_joined_without_inserting_newlines(self):
        output = inspect_model_response(response_with_parts([
            {"text": '{"reply_'}, {"text": 'text":"Votre panier reste à vérifier."}'}]))
        self.assertIsNone(output.reason)
        self.assertIsNone(validate_reply_envelope(output.text))

    def test_empty_response_shapes_are_controlled(self):
        for response, expected in [
            (None, "EMPTY_CANDIDATES"), ({}, "EMPTY_CANDIDATES"),
            ({"candidates": []}, "EMPTY_CANDIDATES"),
            ({"candidates": [{"content": None}]}, "MISSING_CONTENT"),
            ({"candidates": [{"content": {}}]}, "INVALID_PARTS"),
            (response_with_parts([]), "EMPTY_PARTS"),
            (response_with_parts([None, {"text": "  "}]), "EMPTY_TEXT"),
        ]:
            with self.subTest(expected=expected):
                self.assertEqual(inspect_model_response(response).reason, expected)

    def test_harmless_empty_parts_do_not_hide_a_valid_call(self):
        output = inspect_model_response(response_with_parts([
            None, SimpleNamespace(text=None), {"function_call": None},
            {"function_call": {}}, SimpleNamespace(text=None, function_call=False),
            {"function_call": {"name": "search_store", "args": {"query": "huile"}}},
        ]))
        self.assertIsNone(output.reason)
        self.assertEqual([call.name for call in output.function_calls], ["search_store"])

    def test_only_empty_placeholders_remain_invalid(self):
        output = inspect_model_response(response_with_parts([
            None, SimpleNamespace(text=None), {"function_call": {}}, {"function_call": False}, {},
        ]))
        self.assertEqual(output.reason, "EMPTY_TEXT")
        self.assertEqual(output.function_calls, ())

    def test_falsy_call_mixed_with_text_is_not_an_empty_placeholder(self):
        output = inspect_model_response(response_with_parts([{"function_call": False, "text": "Unsafe reply"}]))
        self.assertEqual(output.reason, "MALFORMED_FUNCTION_CALL")

    def test_multiple_candidates_are_not_concatenated(self):
        response = {"candidates": [{"content": {"parts": [{"text": "Premier"}]}},
                                   {"content": {"parts": [{"text": "Second"}]}}]}
        output = inspect_model_response(response)
        self.assertEqual(output.reason, "MULTIPLE_CANDIDATES")
        self.assertEqual(output.safe_diagnostics["response_candidate_count"], 2)

    def test_thought_text_is_not_customer_output(self):
        output = inspect_model_response(response_with_parts([
            {"text": "Untrusted hidden reasoning", "thought": True},
            {"text": '{"reply_text":"Votre panier reste à vérifier."}'}]))
        self.assertIsNone(output.reason)
        self.assertNotIn("reasoning", output.text)
        self.assertEqual(output.safe_diagnostics["response_text_part_count"], 1)

    def test_thought_only_response_is_empty_not_a_reply(self):
        output = inspect_model_response(response_with_parts([{"text": "Hidden reasoning", "thought": True}]))
        self.assertEqual(output.reason, "EMPTY_TEXT")

    def test_hidden_function_call_is_rejected(self):
        output = inspect_model_response(response_with_parts([{"thought": True, "function_call": {
            "name": "submit_order", "args": {}}}]))
        self.assertEqual(output.reason, "MALFORMED_FUNCTION_CALL")

    def test_blocked_or_truncated_output_never_executes_tool(self):
        for finish, reason in [("MAX_TOKENS", "INCOMPLETE_OUTPUT"), ("SAFETY", "BLOCKED_OUTPUT"),
                               ("MALFORMED_FUNCTION_CALL", "BLOCKED_OUTPUT"), ({}, "INVALID_FINISH_REASON")]:
            with self.subTest(finish=finish):
                output = inspect_model_response(response_with_parts([{"function_call": {
                    "name": "submit_order", "args": {"items": []}}}], finish))
                self.assertEqual(output.reason, reason)
                self.assertEqual(output.function_calls, ())

    def test_enum_finish_reason_is_normalized(self):
        class FinishReason(Enum):
            STOP = "STOP"
        output = inspect_model_response(response_with_parts([{"text": "Information uniquement"}], FinishReason.STOP))
        self.assertIsNone(output.reason)
        self.assertEqual(output.finish_state, "COMPLETE")

    def test_invalid_text_or_nontext_payload_is_rejected(self):
        for part, reason in [({"text": {"reply_text": "unsafe"}}, "INVALID_TEXT"),
                             ({"inlineData": {"data": "synthetic"}}, "UNSUPPORTED_PART"),
                             ({"functionResponse": {"name": "submit_order"}}, "UNSUPPORTED_PART"),
                             ("Unnormalized raw part", "UNSUPPORTED_PART")]:
            with self.subTest(reason=reason):
                self.assertEqual(inspect_model_response(response_with_parts([part])).reason, reason)

    def test_function_arguments_are_never_repaired_or_coerced(self):
        for args in ['{"quantity":', "{}", [], None, {"quantity": float("nan")},
                     {"quantity": float("inf")}, {1: "invalid key"}, {"quantity": object()}]:
            with self.subTest(argument_type=type(args).__name__):
                output = inspect_model_response(response_with_parts([{"function_call": {
                    "name": "prepare_checkout", "args": args}}]))
                self.assertEqual(output.reason, "INVALID_FUNCTION_ARGUMENTS")

    def test_invalid_function_identity_is_rejected(self):
        for name in [None, "", " ", " submit_order", 7]:
            output = inspect_model_response(response_with_parts([{"function_call": {"name": name, "args": {}}}]))
            self.assertEqual(output.reason, "MALFORMED_FUNCTION_CALL")
        for identifier in ["", 7, {}]:
            output = inspect_model_response(response_with_parts([{"function_call": {
                "name": "search_store", "args": {}, "id": identifier}}]))
            self.assertEqual(output.reason, "INVALID_FUNCTION_CALL_ID")

    def test_duplicate_call_identifier_is_rejected(self):
        parts = [{"function_call": {"name": "search_store", "args": {"query": query}, "id": "same"}}
                 for query in ["huile", "dattes"]]
        self.assertEqual(inspect_model_response(response_with_parts(parts)).reason, "INVALID_FUNCTION_CALL_ID")

    def test_unexpected_fallback_protocol_is_not_guessed(self):
        output = inspect_model_response({"choices": [{"message": {"content": "Unnormalized fallback"}}]})
        self.assertEqual(output.reason, "EMPTY_CANDIDATES")

    def test_diagnostics_never_expose_provider_values_or_arguments(self):
        output = inspect_model_response(response_with_parts([{"function_call": {
            "name": "submit_order", "args": {"delivery_phone": "synthetic private value"}}}], "PRIVATE_REASON"))
        serialized = json.dumps(output.safe_diagnostics)
        self.assertNotIn("PRIVATE_REASON", serialized)
        self.assertNotIn("synthetic private value", serialized)
        self.assertNotIn("submit_order", serialized)
        self.assertEqual(output.safe_diagnostics["response_finish_state"], "BLOCKED")

    def test_mixed_native_and_dictionary_calls_preserve_arguments(self):
        native = SimpleNamespace(name="search_store", args={"query": "huile"})
        mapping = {"name": "search_store", "args": {"query": "dattes"}}
        parts = [None, SimpleNamespace(function_call=native), {"function_call": mapping}]
        output = inspect_model_response(response_with_parts(parts))
        self.assertIsNone(output.reason)
        self.assertEqual([call.name for call in output.function_calls], ["search_store", "search_store"])
        self.assertIs(output.function_calls[0].args, native.args)
        self.assertIs(output.function_calls[1].args, mapping["args"])


class ReplyEnvelopeValidationTests(unittest.TestCase):
    def test_valid_minimal_and_complete_json_envelopes(self):
        for reply in [{"reply_text": "Informations seulement."},
                      {"reply_text": "Produits disponibles.", "product_id": "synthetic-id", "media_url": None,
                       "media_type": None}]:
            self.assertIsNone(validate_reply_envelope(json.dumps(reply)))

    def test_existing_plain_prose_and_complete_json_fences_remain_supported(self):
        for reply in ["Information uniquement.", "غير جوج كيلو", "sf dire ghire 2kg",
                      '```json\n{"reply_text":"Information uniquement."}\n```']:
            self.assertIsNone(validate_reply_envelope(reply))

    def test_malformed_or_truncated_json_is_not_repaired(self):
        for reply in ['{"reply_text":"unfinished', '{"reply_text":"safe",', '{"reply_text": "safe"',
                      '```json\n{"reply_text":"unfinished', "```json\nNot JSON\n```", "NaN", "Infinity",
                      'Unexpected prefix: {"reply_text":"unfinished']:
            with self.subTest(reply=reply):
                self.assertEqual(validate_reply_envelope(reply), "MALFORMED_JSON")

    def test_valid_json_with_wrong_schema_is_rejected(self):
        for reply in [{"message": "Wrong field"}, {}, [], "scalar", True, 123, None,
                      {"reply_text": "Safe", "order_created": True}]:
            with self.subTest(reply=reply):
                self.assertEqual(validate_reply_envelope(json.dumps(reply)), "INVALID_REPLY_SCHEMA")

    def test_missing_empty_or_incorrectly_typed_reply_fields_are_rejected(self):
        for reply in [{"reply_text": ""}, {"reply_text": "  "}, {"reply_text": []},
                      {"reply_text": "Safe", "product_id": []},
                      {"reply_text": "Safe", "media_url": False},
                      {"reply_text": "Safe", "media_type": {"type": "image"}}]:
            self.assertEqual(validate_reply_envelope(json.dumps(reply)), "INVALID_REPLY_FIELDS")

    def test_duplicate_json_fields_cannot_override_output(self):
        reply = '{"reply_text":"Information seulement.","reply_text":"Commande créée."}'
        self.assertEqual(validate_reply_envelope(reply), "MALFORMED_JSON")

    def test_nonfinite_json_metadata_is_rejected(self):
        self.assertEqual(validate_reply_envelope('{"reply_text":"Safe","media_url":NaN}'), "MALFORMED_JSON")

    def test_empty_input_is_a_fixed_reason(self):
        for value in [None, "", "  ", {}]:
            self.assertEqual(validate_reply_envelope(value), "EMPTY_TEXT")


if __name__ == "__main__":
    unittest.main()
