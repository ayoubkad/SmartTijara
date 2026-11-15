"""Short-lived owned shopping candidates, never checkout or order authority."""
from __future__ import annotations

from dataclasses import dataclass, replace
import hashlib
import re
import time
from typing import Any, Optional
import uuid

from app.pending_basket_codec import (
    BasketSaveState,
    BasketSelectionUpdate,
    PENDING_BASKET_TTL_SECONDS,
    _CLOSE_STATUSES,
    _UNSET,
    _commercial_items,
    _commercial_quote,
    _encode,
    _extend_legacy,
    _field,
    _number,
    _text,
    _uuid,
    decode_basket_payload,
    prepare_selection_fields,
    resolve_save_quote,
    validate_save_payload,
)
from app.trusted_basket import validate_gateway_quote

_CAS = """
local current = redis.call('get', KEYS[1])
if (ARGV[1] == 'MISSING' and current) or (ARGV[1] == 'PRESENT' and current ~= ARGV[2]) then
    return 0
end
redis.call('setex', KEYS[1], ARGV[4], ARGV[3])
return 1
"""


def _uniform_fragment_epoch(fragments: list, explicit_epoch: Any) -> Optional[int]:
    epochs = [_field(fragment, "ai_epoch") for fragment in fragments]
    if any(type(value) is not int or value < 0 for value in epochs):
        return None
    if len(set(epochs)) != 1:
        return None
    if explicit_epoch is not None and explicit_epoch != epochs[0]:
        return None
    return epochs[0]


def _whatsapp_fragment_epoch(req) -> Optional[int]:
    epoch = _field(req, "ai_epoch")
    fragments = _field(req, "message_fragments")
    if fragments:
        epoch = _uniform_fragment_epoch(fragments, epoch)
    if type(epoch) is not int or epoch < 0:
        return None
    return epoch


def _valid_fragment_ownership(fragment: Any, req: Any) -> bool:
    for field in ("seller_id", "conversation_id", "channel"):
        supplied = _field(fragment, field)
        expected = _field(req, field)
        if supplied is not None and str(supplied) != str(expected):
            return False
    sender = _field(fragment, "sender_phone")
    if _field(req, "channel") != "WHATSAPP":
        return True
    return sender is None or sender == _field(req, "user_id")


def _fragment_digest(fragment: Any, req: Any, now: float, ttl: int) -> Optional[tuple[str, float]]:
    identifier, timestamp = _field(fragment, "message_id"), _field(fragment, "timestamp")
    if not _text(identifier, 512) or not _number(timestamp):
        return None
    if not now - ttl <= timestamp <= now + 5:
        return None
    if not _valid_fragment_ownership(fragment, req):
        return None
    try:
        return hashlib.sha256(identifier.encode()).hexdigest(), timestamp
    except UnicodeError:
        return None


def _new_empty_basket_state(owner: dict, digests: list, latest: float, now: float) -> dict:
    return {
        "schema": 2,
        "owner": owner,
        "revision": 1,
        "status": "EMPTY",
        "updated_at": now,
        "source_timestamp": latest,
        "source_digests": digests,
        "items": [],
        "delivery": {},
        "shortages": [],
        "reason": None,
        "purchase_id": str(uuid.uuid4()),
        "commercial_revision": 0,
        "rejected_product_ids": [],
        "quote": None,
    }


def _next_claimed_state(state: Optional[dict], owner: dict, sources: tuple, now: float) -> tuple[Optional[dict], Optional[str]]:
    digests, earliest, latest = sources
    if state is None:
        return _new_empty_basket_state(owner, digests, latest, now), None
    if set(digests).intersection(state["source_digests"]):
        return None, "REPLAY_SOURCE"
    if earliest <= state["source_timestamp"]:
        return None, "STALE_SOURCE"
    next_state = dict(
        _extend_legacy(state),
        revision=state["revision"] + 1,
        updated_at=now,
        source_timestamp=latest,
        source_digests=(state["source_digests"] + digests)[-200:],
    )
    if state["status"] in {"CANCELLED", "COMPLETED"}:
        next_state.update(status="EMPTY", reason=None, purchase_id=str(uuid.uuid4()), commercial_revision=0, rejected_product_ids=[], quote=None)
    return next_state, None


def _save_state_allows_write(turn: "PendingBasketTurn", status: Any) -> bool:
    if turn.state is None:
        return False
    current_status = turn.state["status"]
    if current_status in {"CANCELLED", "COMPLETED"}:
        return False
    return not (current_status == "UNKNOWN" and status != "UNKNOWN")


def _coerce_dataclass_arg(args: tuple, kwargs: dict, cls: Any) -> Any:
    if not kwargs and len(args) == 1:
        if isinstance(args[0], cls):
            return args[0]
    return cls(*args, **kwargs)


def _empty_selection_allowed(previous: dict, coordinates: dict, quote: Any) -> bool:
    if previous["status"] != "EMPTY" or coordinates:
        return False
    return quote is _UNSET or quote is None


def _can_close_to_status(turn: "PendingBasketTurn", status: Any) -> tuple[bool, Optional[str]]:
    if not isinstance(status, str) or status not in _CLOSE_STATUSES:
        return False, "STATE_INVALID"
    if not turn.writable or turn.state is None:
        return False, None
    if status == "EMPTY" and turn.state["status"] not in {"ACTIVE", "CANCELLED", "COMPLETED"}:
        return False, "STATE_INVALID"
    return True, None


def _build_closed_state(turn: "PendingBasketTurn", status: str, now: float) -> dict:
    state = dict(_extend_legacy(turn.state), revision=turn.revision + 1, updated_at=now, status=status, reason=None)
    if status != "UNKNOWN":
        state.update(items=[], delivery={}, shortages=[], rejected_product_ids=[], quote=None)
    if status == "EMPTY":
        state.update(purchase_id=str(uuid.uuid4()), commercial_revision=0)
    return state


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
        if not seller or not conversation:
            return None
        if channel not in {"INSTAGRAM", "WHATSAPP"} or not _text(user, 512):
            return None
        pattern = r"[0-9]{1,80}" if channel == "INSTAGRAM" else r"[0-9]{7,16}"
        if not re.fullmatch(pattern, user):
            return None
        owner = {"seller_id": seller, "conversation_id": conversation, "channel": channel, "participant_hash": hashlib.sha256(user.encode()).hexdigest()}
        return self._attach_channel_identity(req, owner, channel)

    @staticmethod
    def _attach_channel_identity(req: Any, owner: dict, channel: str) -> Optional[dict]:
        if channel == "INSTAGRAM":
            integration = _uuid(_field(req, "integration_id"))
            if integration is None:
                return None
            owner["integration_id"] = integration
            return owner
        epoch = _whatsapp_fragment_epoch(req)
        if epoch is None:
            return None
        owner["ai_epoch"] = epoch
        return owner

    @staticmethod
    def _collect_source_fragments(fragments: list, req: Any, now: float, ttl: int) -> Optional[tuple[list, float, float]]:
        digests, timestamps = [], []
        for fragment in fragments:
            parsed = _fragment_digest(fragment, req, now, ttl)
            if parsed is None:
                return None
            digests.append(parsed[0])
            timestamps.append(parsed[1])
        if len(set(digests)) != len(digests) or timestamps != sorted(timestamps):
            return None
        return digests, min(timestamps), max(timestamps)

    def _sources(self, req, now):
        fragments = _field(req, "message_fragments")
        if fragments is None:
            fragments = [{"message_id": _field(req, "message_id"), "timestamp": _field(req, "source_timestamp")}]
        if not isinstance(fragments, list) or not 1 <= len(fragments) <= 50:
            return None
        return self._collect_source_fragments(fragments, req, now, self.ttl)

    def _decode(self, raw, owner, now):
        return decode_basket_payload(raw, owner, now, self.ttl)

    def _encode_validated_state(self, state: dict) -> Optional[str]:
        try:
            raw = _encode(state)
            return raw if self._decode(raw, state["owner"], self.clock()) is not None else None
        except (ValueError, TypeError, UnicodeError, KeyError):
            return None

    async def _write(self, turn, state):
        raw = self._encode_validated_state(state)
        if raw is None:
            return replace(turn, writable=False, reason="STATE_INVALID")
        try:
            presence = "MISSING" if turn.token is None else "PRESENT"
            changed = await self.client.eval(_CAS, 1, turn.key, presence, turn.token or "", raw, str(self.ttl))
        except Exception:
            return replace(turn, writable=False, reason="CACHE_UNAVAILABLE")
        if changed != 1:
            return replace(turn, writable=False, reason="CAS_CONFLICT")
        return replace(turn, state=state, token=raw, writable=True, reason=None)

    async def _read_turn_snapshot(self, key: str, owner: dict, now: float) -> tuple[PendingBasketTurn, Optional[dict]]:
        try:
            raw = await self.client.get(key)
        except Exception:
            return PendingBasketTurn(reason="CACHE_UNAVAILABLE"), None
        state = self._decode(raw, owner, now) if raw is not None else None
        turn = PendingBasketTurn(state=state, key=key, token=raw)
        if raw is not None and state is None:
            return replace(turn, reason="STATE_INVALID"), None
        return turn, state

    async def claim_turn(self, req):
        now = self.clock()
        owner = self._identity(req)
        sources = self._sources(req, now) if owner is not None and _number(now) else None
        if owner is None or sources is None:
            return PendingBasketTurn(reason="SOURCE_UNAVAILABLE")
        key = "pending_basket:v1:" + hashlib.sha256(_encode(owner).encode()).hexdigest()
        turn, state = await self._read_turn_snapshot(key, owner, now)
        if turn.reason is not None:
            return turn
        next_state, error_reason = _next_claimed_state(state, owner, sources, now)
        if error_reason is not None:
            return replace(turn, reason=error_reason)
        return await self._write(turn, next_state)

    async def current(self, turn):
        if not turn.writable or not turn.enabled:
            return False
        if turn.token is None:
            return False
        try:
            return await self.client.get(turn.key) == turn.token
        except Exception:
            return False

    async def save(self, turn, *args, **kwargs):
        return await self._save_update(turn, _coerce_dataclass_arg(args, kwargs, BasketSaveState))

    @staticmethod
    def _build_next_save_state(
        turn: PendingBasketTurn,
        previous: dict,
        validated: tuple[list, dict, list, list],
        save_ctx: tuple[BasketSaveState, Any, bool, float],
    ) -> dict:
        selected, coordinates, unavailable, rejected = validated
        update, effective_quote, changed, now = save_ctx
        return dict(
            previous,
            revision=turn.revision + 1,
            updated_at=now,
            status=update.status,
            items=selected,
            delivery=coordinates,
            shortages=unavailable,
            reason=update.reason,
            rejected_product_ids=rejected,
            quote=effective_quote,
            commercial_revision=previous["commercial_revision"] + int(changed),
        )

    async def _save_update(self, turn: PendingBasketTurn, update: BasketSaveState):
        if not turn.writable or turn.state is None:
            return replace(turn, writable=False)
        if not _save_state_allows_write(turn, update.status):
            return replace(turn, writable=False, reason="STATE_INVALID")
        previous = _extend_legacy(turn.state)
        validated = validate_save_payload(update, previous)
        if validated is None:
            return replace(turn, writable=False, reason="STATE_INVALID")
        selected = validated[0]
        items_changed = _commercial_items(selected) != _commercial_items(previous["items"])
        effective_quote, quote_ok = resolve_save_quote(previous, selected, update.quote, items_changed)
        if not quote_ok:
            return replace(turn, writable=False, reason="STATE_INVALID")
        changed = items_changed or _commercial_quote(effective_quote) != _commercial_quote(previous["quote"])
        state = self._build_next_save_state(turn, previous, validated, (update, effective_quote, changed, self.clock()))
        return await self._write(turn, state)

    async def set_selection(self, turn, *args, **kwargs):
        return await self._set_selection_update(turn, _coerce_dataclass_arg(args, kwargs, BasketSelectionUpdate))

    @staticmethod
    def _selection_turn_editable(turn: PendingBasketTurn) -> bool:
        if not turn.writable or turn.state is None:
            return False
        return turn.state["status"] in {"EMPTY", "ACTIVE"}

    async def _set_selection_update(self, turn: PendingBasketTurn, update: BasketSelectionUpdate):
        if not self._selection_turn_editable(turn):
            return replace(turn, writable=False, reason="STATE_INVALID")
        previous = _extend_legacy(turn.state)
        fields = prepare_selection_fields(previous, update)
        if fields is None:
            return replace(turn, writable=False, reason="STATE_INVALID")
        selected, rejected, coordinates = fields
        if selected:
            return await self._save_update(turn, BasketSaveState(selected, coordinates, quote=update.quote, rejected_product_ids=rejected))
        if not _empty_selection_allowed(previous, coordinates, update.quote):
            return replace(turn, writable=False, reason="STATE_INVALID")
        state = dict(previous, revision=turn.revision + 1, updated_at=self.clock(), rejected_product_ids=rejected)
        return await self._write(turn, state)

    @staticmethod
    def _validate_quote_binding(turn: PendingBasketTurn, quote: Any) -> Optional[tuple[dict, dict]]:
        if not turn.writable or turn.state is None:
            return None
        if turn.state["status"] != "ACTIVE":
            return None
        previous = _extend_legacy(turn.state)
        valid = validate_gateway_quote(quote, previous["items"])
        if valid is None:
            return None
        if previous["quote"] is not None and valid["purchaseId"] != previous["purchase_id"]:
            return None
        return previous, valid

    async def bind_quote(self, turn, quote):
        validated = self._validate_quote_binding(turn, quote)
        if validated is None:
            return replace(turn, writable=False, reason="STATE_INVALID")
        previous, valid = validated
        changed = _commercial_quote(valid) != _commercial_quote(previous["quote"])
        state = dict(
            previous,
            revision=turn.revision + 1,
            updated_at=self.clock(),
            quote=valid,
            purchase_id=valid["purchaseId"],
            commercial_revision=previous["commercial_revision"] + int(changed),
        )
        return await self._write(turn, state)

    async def close(self, turn, status):
        allowed, error_reason = _can_close_to_status(turn, status)
        if not allowed:
            return replace(turn, writable=False, reason=error_reason)
        return await self._write(turn, _build_closed_state(turn, status, self.clock()))
