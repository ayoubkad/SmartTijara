"""Replay contextual selection at real orchestration boundaries, with no live AI.

The provider double models a conservative review: it cannot establish a short
reference without the preceding presentation. These tests verify the evidence
actually sent to that review, not Gemini's ability to understand Darija.
"""
import copy
import json

import pytest

from app import main
from test_bounded_tool_continuation import dependencies, model_response
from test_whatsapp_purchase import decision, purchase


FOOTBALL = dict(id="77ebc1e7-e152-49bd-9ac7-5222a39a50fd",
                name="Ballon Football Taille 5", price=180, stock=10)
PRESENTATION = 'آه، كنبيعو الكرات. عندنا "Ballon Football Taille 5" بـ 180 درهم.'


def conversation(*, ending=None):
    rows = [main.types.Content(role="user" if i % 2 == 0 else "model",
                              parts=[main.types.Part(text=f"Earlier unrelated message {i}")])
            for i in range(18)]
    rows += [main.types.Content(role="user", parts=[main.types.Part(text="wax ttbi3o korate")]),
             main.types.Content(role="model", parts=[main.types.Part(text=ending or PRESENTATION)])]
    return rows


@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_short_selection_review_receives_the_same_presented_product_context(purchase, monkeypatch, entry):
    import test_whatsapp_purchase as fixtures
    monkeypatch.setattr(fixtures, "PRODUCTS", [FOOTBALL])
    purchase.catalog.return_value = (json.dumps([FOOTBALL]), "Sport", [FOOTBALL])
    purchase.history.return_value = conversation()
    seen = []

    async def provider(*, contents, config, deadline):
        main._private_model_calls.set(main._private_model_calls.get() + 1)
        seen.append(copy.deepcopy(contents))
        if len(seen) == 1:
            assert contents[-1].role == "user"
            assert PRESENTATION in [part.text for row in contents[:-1] for part in row.parts]
            return model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False,
                "items": [{"product_id": FOOTBALL["id"], "quantity": 2}]})])
        payload = json.loads(contents[0].parts[0].text)
        history = payload.get("chronological_history", [])
        grounded = history and history[-1] == {"role": "model", "content": PRESENTATION}
        return decision("CONTINUE" if grounded else "UNCLEAR")

    purchase.model.side_effect = provider
    result = await purchase.invoke(entry, text="bghite 2")
    assert purchase.state.quote_posts, "selection review lost the immediately preceding presentation"
    payload = purchase.state.quote_posts[0]
    assert payload["items"][0]["productId"] == FOOTBALL["id"]
    assert payload["items"][0]["quantity"] == 2
    assert payload["sourceMessageId"] == "source-1"
    assert purchase.state.context["total"] == "360.00"
    assert result["agent_reply"] == purchase.state.context["summary"]
    assert "235" not in result["agent_reply"]
    assert len(seen) == 2 and not purchase.state.order_posts and not purchase.state.reviews
    assert result["media_url"] is None
    purchase.search.assert_not_awaited()
    review = json.loads(seen[1][0].parts[0].text)
    assert review["customer_sources"] == [{"text": "bghite 2"}]
    assert len(review["chronological_history"]) == 20


@pytest.mark.parametrize("entry", ["single", "batch"])
@pytest.mark.parametrize("ending", [
    "Ballon Football Taille 5 ou Ballon Basket Taille 7 ?",
    "بالنسبة لساعات الخدمة، كنفتحو مع تسعود.",
])
async def test_contextual_review_veto_keeps_ambiguous_or_changed_topic_out_of_basket(purchase, monkeypatch, entry, ending):
    import test_whatsapp_purchase as fixtures
    monkeypatch.setattr(fixtures, "PRODUCTS", [FOOTBALL])
    purchase.catalog.return_value = (json.dumps([FOOTBALL]), "Sport", [FOOTBALL])
    purchase.history.return_value = conversation(ending=ending)
    result = await purchase.invoke(entry, text="bghite 2", responses=[
        model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False,
            "items": [{"product_id": FOOTBALL["id"], "quantity": 2}]})]), decision("UNCLEAR")])
    assert not purchase.state.quote_posts and not purchase.state.order_posts
    assert result["media_url"] is None
    payload = json.loads(purchase.model.await_args_list[-1].kwargs["contents"][0].parts[0].text)
    assert payload["chronological_history"][-1]["content"] == ending


@pytest.mark.parametrize("entry", ["single", "batch"])
@pytest.mark.parametrize("identifier", [None, "not-a-uuid", "438b3b1e-9687-4a83-9b9b-4debb20ee729"])
async def test_ungrounded_product_id_never_uses_retrieval_cache(purchase, entry, identifier):
    purchase.history.return_value = conversation()
    purchase.memory.return_value = FOOTBALL["id"]
    item = {"quantity": 2}
    if identifier is not None:
        item["product_id"] = identifier
    await purchase.invoke(entry, text="bghite 2", responses=[model_response([
        ("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False, "items": [item]})])])
    assert not purchase.state.quote_posts and not purchase.state.order_posts
    assert purchase.model.await_count == 1


@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_search_candidates_do_not_write_a_false_presentation_cache(purchase, entry):
    purchase.catalog.return_value = (None, "Sport", [])
    purchase.search.side_effect = None
    purchase.search.return_value = [FOOTBALL]
    purchase.save_memory.side_effect = ConnectionError("Unused retrieval cache is unavailable")
    result = await purchase.invoke(entry, text="wax ttbi3o korate", responses=[
        model_response([("search_store", {"query": "football"})]),
        model_response(text=PRESENTATION, product_id=FOOTBALL["id"])])
    assert result["agent_reply"] == PRESENTATION
    assert purchase.model.await_count == 2
    purchase.save_memory.assert_not_awaited()
    assert not purchase.state.quote_posts and not purchase.state.order_posts


@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_exact_presented_name_resolves_current_catalog_identity_and_quote(purchase, monkeypatch, entry):
    import test_whatsapp_purchase as fixtures
    monkeypatch.setattr(fixtures, "PRODUCTS", [FOOTBALL])
    purchase.pages.return_value = [FOOTBALL]
    purchase.history.return_value = conversation()
    await purchase.invoke(entry, text="bghite 2", responses=[model_response([
        ("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False,
            "items": [{"product_name": "Ballon Football Taille 5", "quantity": 2}]})]),
        decision("CONTINUE")])
    assert purchase.state.context["items"][0]["productId"] == FOOTBALL["id"]
    assert purchase.state.context["items"][0]["quantity"] == 2
    assert purchase.state.context["total"] == "360.00"
    assert not purchase.state.order_posts


async def test_mutation_veto_diagnostic_preserves_reason_without_customer_data(purchase, caplog):
    import logging
    caplog.set_level(logging.INFO)
    await purchase.invoke(text="PRIVATE_CURRENT_SOURCE", responses=[model_response([
        ("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False,
            "items": [{"product_id": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "quantity": 2}]})]),
        decision("UNCLEAR")])
    traces = [record.getMessage() for record in caplog.records if "stage=WA_MUTATION_REVIEW " in record.getMessage()]
    assert len(traces) == 1
    assert "reason=MUTATION_NOT_SUPPORTED" in traces[0] and "result=NOT_ELIGIBLE" in traces[0]
    assert "PRIVATE_CURRENT_SOURCE" not in traces[0] and "source-1" not in traces[0]
    assert not purchase.state.quote_posts and not purchase.state.order_posts
