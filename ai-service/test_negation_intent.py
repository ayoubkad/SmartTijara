import pytest

from app.conversation_intent import guard_tool, intent


HISTORY = (
    'CMD-000051 | CONFIRMED | Huile 1L x1 | PRODUCT_NAMES=["Huile 1L"]\n'
    'CMD-000052 | CONFIRMED | Ballon x1 | PRODUCT_NAMES=["Ballon"]'
)


@pytest.mark.parametrize("text,expected", [
    ("ما بغيت نبدل والو", "unchanged"),
    ("لا، خلي الطلبية كيف ما هي", "unchanged"),
    ("ما تبدلش الزيت", "unchanged"),
    ("بغيت نبدل الزيت", "amendment"),
    ("نقص الزيت لوحدة", "amendment"),
    ("ما تبدلش الزيت ولكن زيد العسل", "amendment"),
    ("La, matbdel walo", "unchanged"),
    ("Bghit nbdel quantité", "amendment"),
    ("Je ne veux rien modifier", "unchanged"),
    ("Keep everything the same", "unchanged"),
    ("نفس المنتجات والكميات فالملخص الأخير", "current_basket"),
    ("كنأكد نفس الطلبية بلا تغيير", "unchanged"),
])
def test_required_multilingual_intent_examples(text, expected):
    assert intent(text) == expected


@pytest.mark.parametrize("text", [
    "لا، ما بغيت نبدل والو. كنقصد نفس المنتجات والكميات اللي فالملخص الأخير.",
    "Don't change the oil",
    "Do not remove the honey",
    "Change nothing",
    "Je ne veux pas changer l'huile",
    "Ne modifie pas l'huile",
    "Sans modification de la commande",
    "ما نبدل الزيت وما نحيد العسل",
    "ماتبدلش الزيت",
    "لا تبدل الزيت",
    "ما بغيت نبدّل والو",
])
def test_locally_negated_change_is_not_an_amendment(text):
    assert intent(text) == "unchanged"


@pytest.mark.parametrize("text", [
    "Don't change the oil, add the honey",
    "Do not remove the oil but add honey",
    "Je ne veux rien modifier mais ajoute le miel",
    "Ne change pas l'huile mais réduis le miel",
    "La matbdel zit walakin zid l3sel",
    "ما تبدلش الزيت ولكن نقص العسل لوحدة",
    "ما بغيت نبدل والو. زيد العسل",
    "Change the quantity",
    "Je veux modifier la quantité",
    "Réduire le miel à une unité",
    "نبدل الزيت",
    "حيد العسل",
])
def test_affirmative_change_survives_other_negated_clauses(text):
    assert intent(text) == "amendment"


@pytest.mark.parametrize("text", [
    "Don't change the oil or remove the honey",
    "Do not change the oil and remove the honey",
    "Ne change pas l'huile ou retire le miel",
])
def test_coordinated_negative_predicates_do_not_become_positive(text):
    assert intent(text) == "unchanged"


@pytest.mark.parametrize("text", [
    "نفس المنتجات والكميات اللي فالملخص الأخير",
    "Show the current basket",
    "The same products and quantities",
    "Le récapitulatif actuel du panier",
    "Je confirme la même commande",
])
def test_current_purchase_references_are_not_historical_amendments(text):
    assert intent(text) == "current_basket"


@pytest.mark.parametrize("text", [
    "The same products as the previous order",
    "La même commande ancienne",
    "نفس الطلبية القديمة",
    "The same products as CMD-000051",
])
def test_explicit_historical_reference_is_not_current_basket(text):
    assert intent(text) == "unspecified"


@pytest.mark.parametrize("text", [
    "ما بغيت نبدل والو",
    "لا، خلي الطلبية كيف ما هي",
    "ما تبدلش الزيت",
    "نفس المنتجات والكميات اللي فالملخص الأخير",
    "كنأكد نفس الطلبية بلا تغيير",
    "Show the current basket",
])
@pytest.mark.parametrize("history", ["", HISTORY.splitlines()[0], HISTORY])
def test_forged_amendment_on_unchanged_basket_never_lists_or_selects_history(text, history):
    arguments = {"order_number": "CMD-000052", "desired_items": [{"product_id": "forged", "quantity": 99}]}
    blocked = guard_tool("amend_order", arguments, text, history)
    assert blocked
    assert "Ballon" not in blocked and "Huile" not in blocked and "CMD-" not in blocked
    assert arguments["order_number"] == "CMD-000052"


def test_no_change_is_not_a_purchase_approval_state():
    assert intent("ما بغيت نبدل والو") not in {"new", "confirmation", "approval"}


def test_only_oil_is_not_misread_as_change_verb():
    assert intent("بغيت غير الزيت") != "amendment"


def test_mixed_change_keeps_existing_target_safety():
    text = "ما تبدلش الزيت ولكن زيد العسل"
    assert guard_tool("submit_order", {}, text, HISTORY)
    assert guard_tool("amend_order", {"order_number": "CMD-000052"}, text, HISTORY)


def test_pending_quantity_change_does_not_require_historical_order_selection():
    assert guard_tool("submit_order", {}, "نقص الزيت لوحدة", HISTORY, pending_basket=True) is None


def test_current_basket_reference_does_not_block_evidence_verified_submission():
    assert guard_tool("submit_order", {}, "نفس المنتجات والكميات فالملخص الأخير", HISTORY) is None


@pytest.mark.parametrize("text,expected", [
    ("new order", "new"),
    ("طلب آخر مستقل", "new"),
    ("zid شرح شوية على الزيت", "discussion"),
    ("zid", "unspecified"),
    ("زيد", "unspecified"),
    ("zid lia wa7d HP", "amendment"),
    ("bdel l'adresse", "amendment"),
    ("7yed HP", "amendment"),
    ("البدلة زوينة", "unspecified"),
    ("exchange policy", "unspecified"),
])
def test_existing_conservative_categories_and_word_boundaries(text, expected):
    assert intent(text) == expected
