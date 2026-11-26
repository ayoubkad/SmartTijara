"""Hybrid browse policy and reply envelope for multi-asset product media."""
import uuid

from app.model_response import validate_reply_envelope
from app.product_media_policy import hybrid_media_directive, uses_gateway_media_fanout


PRODUCTS = [
    {"id": "11111111-1111-1111-1111-111111111111", "name": "Rouge", "cover_image_url": "https://res.cloudinary.com/demo/a.jpg",
     "images": [{"url": "https://res.cloudinary.com/demo/a.jpg", "is_cover": True, "position": 0},
                {"url": "https://res.cloudinary.com/demo/b.jpg", "is_cover": False, "position": 1}],
     "video": {"url": "https://res.cloudinary.com/demo/a.mp4", "duration_seconds": 12}},
    {"id": "22222222-2222-2222-2222-222222222222", "name": "Bleu", "cover_image_url": "https://res.cloudinary.com/demo/c.jpg",
     "images": [{"url": "https://res.cloudinary.com/demo/c.jpg", "is_cover": True, "position": 0}], "video": None},
]


def test_browse_list_requests_cover_only():
    directive = hybrid_media_directive("montre-moi vos photos", None, PRODUCTS)
    assert directive["media_mode"] == "COVER"
    assert directive["browse_product_ids"] == [PRODUCTS[0]["id"], PRODUCTS[1]["id"]]
    assert uses_gateway_media_fanout(directive) is True


def test_single_product_inspection_requests_gallery_with_video():
    directive = hybrid_media_directive("وريني فيديو", PRODUCTS[0]["id"], PRODUCTS)
    assert directive["media_mode"] == "GALLERY"
    assert directive["focused_product_id"] == PRODUCTS[0]["id"]
    assert directive["media_has_video"] is True
    assert uses_gateway_media_fanout(directive) is True


def test_single_cover_without_extra_assets_stays_on_the_legacy_image_path():
    only = {"id": PRODUCTS[1]["id"], "name": "Bleu", "cover_image_url": "https://res.cloudinary.com/demo/c.jpg"}
    directive = hybrid_media_directive("montre-moi une photo", only["id"], [only])
    assert directive["media_mode"] == "GALLERY"
    assert uses_gateway_media_fanout(directive) is False


def test_quantity_followup_does_not_attach_media():
    directive = hybrid_media_directive("bghite 2", PRODUCTS[0]["id"], PRODUCTS)
    assert directive["media_mode"] == "NONE"
    assert uses_gateway_media_fanout(directive) is False


def test_envelope_accepts_media_mode_and_rejects_a_fourth_browse_id():
    text = '{"reply_text":"choix","media_mode":"COVER","browse_product_ids":["%s","%s"]}' % (PRODUCTS[0]["id"], PRODUCTS[1]["id"])
    assert validate_reply_envelope(text) is None
    too_many = '{"reply_text":"choix","media_mode":"COVER","browse_product_ids":["%s","%s","%s","%s"]}' % (
        PRODUCTS[0]["id"], PRODUCTS[1]["id"], str(uuid.uuid4()), str(uuid.uuid4()))
    assert validate_reply_envelope(too_many) == "INVALID_REPLY_FIELDS"
    assert validate_reply_envelope('{"reply_text":"choix","media_mode":"CLIP"}') == "INVALID_REPLY_FIELDS"
