"""Short-lived owned shopping candidates, never checkout or order authority."""
from __future__ import annotations

import hashlib
import json
import math
import re
import time
import uuid
from dataclasses import dataclass, replace
from decimal import Decimal

from app.trusted_basket import money_text, validate_gateway_quote


PENDING_BASKET_TTL_SECONDS = 1800
_STATUSES = {"EMPTY", "ACTIVE", "PREPARED", "CANCELLED", "COMPLETED", "UNKNOWN"}
_DELIVERY_LIMITS = {"delivery_name": 150, "delivery_phone": 30, "city": 100, "address": 1000}
_LEGACY_FIELDS = {"schema", "owner", "revision", "status", "updated_at", "source_timestamp",
                  "source_digests", "items", "delivery", "shortages", "reason"}
_FIELDS = _LEGACY_FIELDS | {"purchase_id", "commercial_revision", "rejected_product_ids", "quote"}
_UNSET = object()
_CAS = """
local current = redis.call('get', KEYS[1])
if (ARGV[1] == 'MISSING' and current) or (ARGV[1] == 'PRESENT' and current ~= ARGV[2]) then
    return 0
end
redis.call('setex', KEYS[1], ARGV[4], ARGV[3])
return 1
"""


def _field(value, name, default=None):
    return value.get(name, default) if isinstance(value, dict) else getattr(value, name, default)


def _uuid(value):
    try:
        return str(uuid.UUID(str(value)))
    except (ValueError, TypeError, AttributeError):
        return None


def _number(value):
    try:
        return type(value) in {int, float} and math.isfinite(value)
    except OverflowError:
        return False


def _text(value, maximum):
    return (isinstance(value, str) and bool(value.strip())
            and len(value.encode("utf-16-le", errors="surrogatepass")) // 2 <= maximum)


def _items(values):
    if not isinstance(values, list) or len(values) > 20:
        return None
    result, identifiers = [], set()
    for value in values:
        if not isinstance(value, dict):
            return None
        identifier = _uuid(value.get("product_id") or value.get("productId"))
        name = value.get("product_name") or value.get("productName")
        quantity = value.get("quantity")
        if (identifier is None or identifier in identifiers or not _text(name, 255)
                or type(quantity) is not int or not 1 <= quantity <= 99):
            return None
        item = {"product_id": identifier, "product_name": name, "quantity": quantity}
        candidate_price = value.get("agreed_unit_price", value.get("agreedUnitPrice"))
        if candidate_price is not None:
            amount = money_text(candidate_price, candidate=True)
            if amount is None:
                return None
            item["agreed_unit_price"] = amount
        identifiers.add(identifier)
        result.append(item)
    return result


def _delivery(values):
    if not isinstance(values, dict):
        return None
    result = {}
    for name, maximum in _DELIVERY_LIMITS.items():
        value = values.get(name)
        if value is not None:
            if not _text(value, maximum):
                return None
            result[name] = value
    return result


def _shortages(values, items):
    if not isinstance(values, list) or len(values) > 20:
        return None
    selected = {item["product_id"]: item for item in items}
    result, identifiers = [], set()
    for value in values:
        if not isinstance(value, dict):
            return None
        identifier = _uuid(value.get("product_id"))
        available = value.get("available_quantity")
        requested = value.get("requested_quantity")
        if (identifier not in selected or identifier in identifiers
                or type(available) is not int or not 0 <= available <= 2147483647
                or type(requested) is not int or requested != selected[identifier]["quantity"]):
            return None
        item = selected[identifier]
        result.append({"product_id": identifier, "product_name": item["product_name"],
                       "requested_quantity": requested, "available_quantity": available})
        identifiers.add(identifier)
    return result


def _reason(value):
    return value is None or isinstance(value, str) and re.fullmatch(r"[A-Z][A-Z0-9_]{0,79}", value) is not None


def _rejected(values):
    if not isinstance(values, list) or len(values) > 20:
        return None
    identifiers = [_uuid(value) for value in values]
    if any(identifier is None for identifier in identifiers) or len(set(identifiers)) != len(identifiers):
        return None
    return sorted(identifiers)


def _commercial_items(items):
    return sorted((item["product_id"], item["quantity"],
                   format(Decimal(str(item["agreed_unit_price"])).normalize(), "f")
                   if "agreed_unit_price" in item else None) for item in items)


def _commercial_quote(quote):
    if quote is None:
        return None
    return (quote["currency"], quote["subtotal"], quote["discount"], quote["total"], quote["additionalCharges"],
            sorted((item["productId"], item["quantity"], item["catalogUnitPrice"], item["unitPrice"])
                   for item in quote["items"]))


def _extend_legacy(state):
    if state["schema"] == 2:
        return state
    return dict(state, schema=2, purchase_id=str(uuid.uuid4()),
                commercial_revision=1 if state["items"] else 0, rejected_product_ids=[], quote=None)


def _encode(state):
    return json.dumps(state, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate basket key")
        result[key] = value
    return result


@dataclass(frozen=True)
class PendingBasketTurn:
    state: dict | None = None
    writable: bool = False
    key: str | None = None
    token: str | None = None
    reason: str | None = None

    @property
    def active(self):
        return isinstance(self.state, dict) and self.state.get("status") == "ACTIVE"

    @property
    def revision(self):
        return self.state["revision"] if isinstance(self.state, dict) else 0

    @property
    def enabled(self):
        return self.key is not None


class PendingBasketStore:
    def __init__(self, client, *, clock=time.time, ttl=PENDING_BASKET_TTL_SECONDS):
        if type(ttl) is not int or not 1 <= ttl <= PENDING_BASKET_TTL_SECONDS:
            raise ValueError("Invalid basket expiry")
        self.client, self.clock, self.ttl = client, clock, ttl

    def _identity(self, req):
        seller, conversation = _uuid(_field(req, "seller_id")), _uuid(_field(req, "conversation_id"))
        channel, user = _field(req, "channel"), _field(req, "user_id")
        if not seller or not conversation or channel not in {"INSTAGRAM", "WHATSAPP"} or not _text(user, 512):
            return None
        pattern = r"[0-9]{1,80}" if channel == "INSTAGRAM" else r"[0-9]{7,16}"
        if not re.fullmatch(pattern, user):
            return None
        owner = {"seller_id": seller, "conversation_id": conversation, "channel": channel,
                 "participant_hash": hashlib.sha256(user.encode()).hexdigest()}
        if channel == "INSTAGRAM":
            integration = _uuid(_field(req, "integration_id"))
            if integration is None:
                return None
            owner["integration_id"] = integration
        else:
            epoch = _field(req, "ai_epoch")
            fragments = _field(req, "message_fragments")
            if fragments:
                epochs = [_field(fragment, "ai_epoch") for fragment in fragments]
                if any(type(value) is not int or value < 0 for value in epochs) or len(set(epochs)) != 1:
                    return None
                if epoch is not None and epoch != epochs[0]:
                    return None
                epoch = epochs[0]
            if type(epoch) is not int or epoch < 0:
                return None
            owner["ai_epoch"] = epoch
        return owner

    def _sources(self, req, now):
        fragments = _field(req, "message_fragments")
        if fragments is None:
            fragments = [{"message_id": _field(req, "message_id"), "timestamp": _field(req, "source_timestamp")}]
        if not isinstance(fragments, list) or not 1 <= len(fragments) <= 50:
            return None
        digests, timestamps = [], []
        for fragment in fragments:
            identifier, timestamp = _field(fragment, "message_id"), _field(fragment, "timestamp")
            if (not _text(identifier, 512) or not _number(timestamp)
                    or not now - self.ttl <= timestamp <= now + 5):
                return None
            for field in ("seller_id", "conversation_id", "channel"):
                supplied = _field(fragment, field)
                expected = _field(req, field)
                if supplied is not None and str(supplied) != str(expected):
                    return None
            sender = _field(fragment, "sender_phone")
            if _field(req, "channel") == "WHATSAPP" and sender is not None and sender != _field(req, "user_id"):
                return None
            try:
                digests.append(hashlib.sha256(identifier.encode()).hexdigest())
            except UnicodeError:
                return None
            timestamps.append(timestamp)
        if len(set(digests)) != len(digests) or timestamps != sorted(timestamps):
            return None
        return digests, min(timestamps), max(timestamps)

    def _decode(self, raw, owner, now):
        if not isinstance(raw, str):
            return None
        try:
            if len(raw.encode()) > 65536:
                return None
            value = json.loads(raw, object_pairs_hook=_unique_object)
        except (ValueError, TypeError, UnicodeError):
            return None
        if (not isinstance(value, dict) or type(value.get("schema")) is not int
                or value["schema"] not in {1, 2}
                or set(value) != (_LEGACY_FIELDS if value["schema"] == 1 else _FIELDS) or value["owner"] != owner
                or type(value["revision"]) is not int or not 1 <= value["revision"] <= 2147483647
                or not isinstance(value["status"], str) or value["status"] not in _STATUSES or not _reason(value["reason"])
                or not _number(value["updated_at"]) or not now - self.ttl <= value["updated_at"] <= now + 5
                or not _number(value["source_timestamp"])
                or not 0 <= value["source_timestamp"] <= value["updated_at"] + 5):
            return None
        digests = value["source_digests"]
        if (not isinstance(digests, list) or not 1 <= len(digests) <= 200
                or any(not isinstance(digest, str) or re.fullmatch(r"[a-f0-9]{64}", digest) is None for digest in digests)
                or len(set(digests)) != len(digests)):
            return None
        items, delivery = _items(value["items"]), _delivery(value["delivery"])
        if items is None or delivery is None or delivery != value["delivery"]:
            return None
        # Read the previous numeric candidate format during rollout, retaining
        # every owner/shape check. These candidates never authorize a price.
        legacy_items = [dict(item, agreed_unit_price=money_text(item["agreed_unit_price"], candidate=True))
                        if "agreed_unit_price" in item else item for item in value["items"]]
        if items != legacy_items:
            return None
        value["items"] = items
        shortages = _shortages(value["shortages"], items)
        if shortages is None or shortages != value["shortages"]:
            return None
        if value["status"] in {"ACTIVE", "PREPARED"} and not items:
            return None
        if value["status"] in {"EMPTY", "CANCELLED", "COMPLETED"} and (items or delivery or shortages):
            return None
        if value["schema"] == 2:
            rejected = _rejected(value["rejected_product_ids"])
            if (not isinstance(value["purchase_id"], str) or _uuid(value["purchase_id"]) != value["purchase_id"]
                    or type(value["commercial_revision"]) is not int or not 0 <= value["commercial_revision"] <= 2147483647
                    or rejected is None or rejected != value["rejected_product_ids"]
                    or set(rejected).intersection(item["product_id"] for item in items)):
                return None
            quote = value["quote"]
            if quote is not None and validate_gateway_quote(quote, items, value["purchase_id"]) != quote:
                return None
            if value["status"] in {"EMPTY", "CANCELLED", "COMPLETED"} and quote is not None:
                return None
            if value["status"] in {"CANCELLED", "COMPLETED"} and rejected:
                return None
        return value

    async def _write(self, turn, state):
        try:
            raw = _encode(state)
            valid = self._decode(raw, state["owner"], self.clock())
        except (ValueError, TypeError, UnicodeError, KeyError):
            valid = None
        if valid is None:
            return replace(turn, writable=False, reason="STATE_INVALID")
        try:
            changed = await self.client.eval(_CAS, 1, turn.key, "MISSING" if turn.token is None else "PRESENT",
                                             turn.token or "", raw, str(self.ttl))
        except Exception:
            return replace(turn, writable=False, reason="CACHE_UNAVAILABLE")
        if changed != 1:
            return replace(turn, writable=False, reason="CAS_CONFLICT")
        return replace(turn, state=state, token=raw, writable=True, reason=None)

    async def claim_turn(self, req):
        now = self.clock()
        owner = self._identity(req)
        sources = self._sources(req, now) if owner is not None and _number(now) else None
        if owner is None or sources is None:
            return PendingBasketTurn(reason="SOURCE_UNAVAILABLE")
        key = "pending_basket:v1:" + hashlib.sha256(_encode(owner).encode()).hexdigest()
        try:
            raw = await self.client.get(key)
        except Exception:
            return PendingBasketTurn(reason="CACHE_UNAVAILABLE")
        state = self._decode(raw, owner, now) if raw is not None else None
        turn = PendingBasketTurn(state=state, key=key, token=raw)
        if raw is not None and state is None:
            return replace(turn, reason="STATE_INVALID")
        digests, earliest, latest = sources
        if state is not None:
            if set(digests).intersection(state["source_digests"]):
                return replace(turn, reason="REPLAY_SOURCE")
            if earliest <= state["source_timestamp"]:
                return replace(turn, reason="STALE_SOURCE")
            next_state = dict(_extend_legacy(state), revision=state["revision"] + 1, updated_at=now,
                              source_timestamp=latest, source_digests=(state["source_digests"] + digests)[-200:])
            if state["status"] in {"CANCELLED", "COMPLETED"}:
                next_state.update(status="EMPTY", reason=None, purchase_id=str(uuid.uuid4()),
                                  commercial_revision=0, rejected_product_ids=[], quote=None)
        else:
            next_state = {"schema": 2, "owner": owner, "revision": 1, "status": "EMPTY", "updated_at": now,
                          "source_timestamp": latest, "source_digests": digests, "items": [], "delivery": {},
                          "shortages": [], "reason": None, "purchase_id": str(uuid.uuid4()),
                          "commercial_revision": 0, "rejected_product_ids": [], "quote": None}
        return await self._write(turn, next_state)

    async def current(self, turn):
        if not turn.writable or not turn.enabled or turn.token is None:
            return False
        try:
            return await self.client.get(turn.key) == turn.token
        except Exception:
            return False

    async def save(self, turn, items, delivery, shortages=None, *, reason=None, status="ACTIVE",
                   quote=_UNSET, rejected_product_ids=_UNSET):
        if not turn.writable or turn.state is None:
            return replace(turn, writable=False)
        if turn.state["status"] in {"CANCELLED", "COMPLETED"} or turn.state["status"] == "UNKNOWN" and status != "UNKNOWN":
            return replace(turn, writable=False, reason="STATE_INVALID")
        selected, coordinates = _items(items), _delivery(delivery)
        unavailable = _shortages([] if shortages is None else shortages, selected) if selected is not None else None
        if (not isinstance(status, str) or status not in {"ACTIVE", "PREPARED", "UNKNOWN"} or not selected or coordinates is None
                or unavailable is None or not _reason(reason)):
            return replace(turn, writable=False, reason="STATE_INVALID")
        previous = _extend_legacy(turn.state)
        rejected = (previous["rejected_product_ids"] if rejected_product_ids is _UNSET
                    else _rejected(rejected_product_ids))
        if rejected is None or set(rejected).intersection(item["product_id"] for item in selected):
            return replace(turn, writable=False, reason="STATE_INVALID")
        changed = _commercial_items(selected) != _commercial_items(previous["items"])
        effective_quote = None if changed else previous["quote"]
        if quote is not _UNSET:
            effective_quote = validate_gateway_quote(quote, selected, previous["purchase_id"]) if quote is not None else None
            if quote is not None and effective_quote is None:
                return replace(turn, writable=False, reason="STATE_INVALID")
        changed = changed or _commercial_quote(effective_quote) != _commercial_quote(previous["quote"])
        state = dict(previous, revision=turn.revision + 1, updated_at=self.clock(), status=status,
                     items=selected, delivery=coordinates, shortages=unavailable, reason=reason,
                     rejected_product_ids=rejected, quote=effective_quote,
                     commercial_revision=previous["commercial_revision"] + int(changed))
        return await self._write(turn, state)

    async def set_selection(self, turn, items, delivery=None, *, rejected_product_ids=None, quote=_UNSET):
        if not turn.writable or turn.state is None or turn.state["status"] not in {"EMPTY", "ACTIVE"}:
            return replace(turn, writable=False, reason="STATE_INVALID")
        previous = _extend_legacy(turn.state)
        selected = _items(items)
        rejected = _rejected(previous["rejected_product_ids"] if rejected_product_ids is None else rejected_product_ids)
        coordinates = _delivery(previous["delivery"] if delivery is None else delivery)
        if selected is None or rejected is None or coordinates is None:
            return replace(turn, writable=False, reason="STATE_INVALID")
        rejected = [identifier for identifier in rejected if identifier not in {item["product_id"] for item in selected}]
        if selected:
            return await self.save(turn, selected, coordinates, quote=quote, rejected_product_ids=rejected)
        if previous["status"] != "EMPTY" or coordinates or quote is not _UNSET and quote is not None:
            return replace(turn, writable=False, reason="STATE_INVALID")
        state = dict(previous, revision=turn.revision + 1, updated_at=self.clock(), rejected_product_ids=rejected)
        return await self._write(turn, state)

    async def bind_quote(self, turn, quote):
        if not turn.writable or turn.state is None or turn.state["status"] != "ACTIVE":
            return replace(turn, writable=False, reason="STATE_INVALID")
        previous = _extend_legacy(turn.state)
        valid = validate_gateway_quote(quote, previous["items"])
        if valid is None or previous["quote"] is not None and valid["purchaseId"] != previous["purchase_id"]:
            return replace(turn, writable=False, reason="STATE_INVALID")
        changed = _commercial_quote(valid) != _commercial_quote(previous["quote"])
        state = dict(previous, revision=turn.revision + 1, updated_at=self.clock(), quote=valid,
                     purchase_id=valid["purchaseId"], commercial_revision=previous["commercial_revision"] + int(changed))
        return await self._write(turn, state)

    async def close(self, turn, status):
        if not isinstance(status, str) or status not in {"EMPTY", "CANCELLED", "COMPLETED", "UNKNOWN"}:
            return replace(turn, writable=False, reason="STATE_INVALID")
        if not turn.writable or turn.state is None:
            return replace(turn, writable=False)
        if status == "EMPTY" and turn.state["status"] not in {"ACTIVE", "CANCELLED", "COMPLETED"}:
            return replace(turn, writable=False, reason="STATE_INVALID")
        state = dict(_extend_legacy(turn.state), revision=turn.revision + 1, updated_at=self.clock(), status=status, reason=None)
        if status != "UNKNOWN":
            state.update(items=[], delivery={}, shortages=[], rejected_product_ids=[], quote=None)
        if status == "EMPTY":
            state.update(purchase_id=str(uuid.uuid4()), commercial_revision=0)
        return await self._write(turn, state)
