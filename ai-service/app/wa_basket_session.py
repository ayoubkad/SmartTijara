"""WhatsApp pending-basket state, mutation orchestration, proposal validation, and session wrappers."""
from __future__ import annotations

from dataclasses import dataclass
import sys
from typing import Any, Optional
import uuid

from app.basket_recovery import basket_clarification, current_shortages, edited_basket, merge_basket_candidate, shortage_reply
from app.channel_capabilities import OrderToolOutcome, order_reply_language
from app.checkout_context import existing_order_reply, order_outcome, validated_order_receipt
from app.conversation_intent import apply_fragment_quantity, intent as conversation_intent
from app.trusted_basket import money_text
from app.wa_purchase_gateway import (
    _has_writable_session,
    _pending_basket_session,
    call_purchase_api,
    close_basket_status,
    current_basket_state,
    current_purchase_context,
    current_session,
    is_basket_current,
    is_basket_uncertain,
    load_whatsapp_purchase,
    quote_whatsapp_purchase,
    render_safe_whatsapp_summary,
    review_whatsapp_purchase,
    shield_submit_order,
)
from app.wa_purchase_matching import (
    has_conflicting_fragment_epochs,
    has_fresh_active_basket,
    matches_consumed_items,
    preserve_approved_negotiated_prices,
    request_message_text,
    resolve_delivery_phone_if_ready,
)
from app.whatsapp_purchase import is_clear_quote_confirmation, quote_items, source_identity

_DELIVERY_FIELDS = ("delivery_name", "delivery_phone", "city", "address")
_DELIVERY_FIELD_ALIASES = {
    "delivery_name": ("customer_name",),
    "delivery_phone": ("phone_number", "customer_phone", "phone"),
}
_CANCEL_BASKET_REPLIES = {
    "fr": "Le panier non confirmé est annulé. Quels produits souhaitez-vous pour votre prochain achat ?",
    "ar": "تلغات السلة اللي ما تأكداتش. شنو بغيتي فالشراء الجاي؟",
    "en": "The unconfirmed basket is cancelled. Which products would you like for your next purchase?",
}
_SHOW_OR_INTENT_ACTIONS = frozenset({"SELECT_ITEMS", "SET_QUANTITY", "REMOVE_ITEM", "REPLACE_ITEM"})
_ITEM_KEY_FIELDS = ("product_id", "product_name", "productId", "productName", "quantity")
_STOCK_REJECTION_CODES = frozenset({"OUT_OF_STOCK", "INSUFFICIENT_STOCK"})


@dataclass(frozen=True)
class BasketMutationContext:
    items: list[dict[str, Any]]
    delivery: dict[str, Any]
    shortages: Any = None
    reason: Optional[str] = None
    status: str = "ACTIVE"


@dataclass(frozen=True)
class StockRejectionContext:
    outcome: Any
    items: list[dict[str, Any]]
    delivery: dict[str, Any]
    current_text: str = ""
    history: Any = None
    custom_prompt: Optional[str] = None
    reply_language: Optional[str] = None


def _is_valid_rejected_product(products: Any, identifier: str) -> bool:
    if not isinstance(products, list) or len(products) != 1:
        return False
    return str(products[0].get("id")) == identifier


def _has_complete_delivery(delivery: dict[str, Any]) -> bool:
    return all(isinstance(delivery.get(field), str) and delivery[field].strip() for field in _DELIVERY_FIELDS)


def _merge_delivery_arguments(existing: dict[str, Any], arguments: dict[str, Any]) -> dict[str, Any]:
    delivery = dict(existing or {})
    for field in _DELIVERY_FIELDS:
        if arguments.get(field) is not None:
            delivery[field] = arguments[field]
    return delivery


def _item_signature_set(items: list[dict[str, Any]]) -> set[tuple[Any, Any, Any]]:
    return {
        (item["product_id"], item["quantity"], money_text(item.get("agreed_unit_price"), candidate=True))
        for item in items
    }


def _missing_agreed_price(entry: Any) -> bool:
    if not isinstance(entry, dict):
        return False
    return entry.get("agreed_unit_price") is None and entry.get("agreedUnitPrice") is None


def _first_str_value(entry: dict[str, Any], primary: str, secondary: str) -> str:
    raw = entry.get(primary)
    if raw is None:
        raw = entry.get(secondary)
    return str(raw or "").strip()


def _enrich_single_selected_item(entry: Any, by_id: dict[str, Any], by_name: dict[str, Any], normalize_name_fn: Any) -> Any:
    if not _missing_agreed_price(entry):
        return entry
    pid = _first_str_value(entry, "product_id", "productId").lower()
    pname = normalize_name_fn(_first_str_value(entry, "product_name", "productName"))
    matched = by_id.get(pid)
    if matched is None and pname:
        matched = by_name.get(pname)
    if matched is not None and matched.get("agreed_unit_price") is not None:
        return {**entry, "agreed_unit_price": matched["agreed_unit_price"]}
    return entry


def _enrich_selected_items_with_agreed_prices(raw: list[Any], state: dict[str, Any], normalize_name_fn: Any) -> list[Any]:
    existing_items = [it for it in state.get("items", []) if isinstance(it, dict)]
    by_id = {str(it["product_id"]).lower(): it for it in existing_items if it.get("product_id")}
    by_name = {normalize_name_fn(str(it["product_name"])): it for it in existing_items if it.get("product_name")}
    return [_enrich_single_selected_item(entry, by_id, by_name, normalize_name_fn) for entry in raw]


def _can_merge_duplicate_item(previous: dict[str, Any], item: dict[str, Any]) -> bool:
    if previous["product_name"] != item["product_name"]:
        return False
    prev_price = money_text(previous.get("agreed_unit_price"), candidate=True)
    next_price = money_text(item.get("agreed_unit_price"), candidate=True)
    if prev_price != next_price:
        return False
    return previous["quantity"] + item["quantity"] <= 99


def _deduplicate_selected_items(items: list[dict[str, Any]]) -> Optional[list[dict[str, Any]]]:
    selected: dict[str, dict[str, Any]] = {}
    for item in items:
        identifier = item["product_id"]
        if identifier not in selected:
            selected[identifier] = dict(item)
            continue
        if not _can_merge_duplicate_item(selected[identifier], item):
            return None
        selected[identifier]["quantity"] += item["quantity"]
    return list(selected.values())


def _normalize_stock_items(items: list[dict[str, Any]]) -> list[dict[str, Any]]:
    return [
        {
            "product_id": item.get("product_id") or item.get("productId"),
            "product_name": item.get("product_name") or item.get("productName"),
            "quantity": item["quantity"],
            "agreed_unit_price": item.get("agreed_unit_price", item.get("agreedUnitPrice")),
        }
        for item in items
    ]


def _should_apply_fragment_quantity(fragments: Any, state: dict[str, Any], raw_items: list[dict[str, Any]]) -> bool:
    if not fragments:
        return False
    return not (state.get("status") == "ACTIVE" and len(raw_items) > 1)


def _should_keep_prior_delivery(changed: bool, delivery_changed: bool, context: dict[str, Any]) -> bool:
    if changed or not delivery_changed:
        return False
    return context.get("status") == "APPROVED"


class WhatsAppBasketSessionHandler:
    """Owns pending-basket session mutations and WhatsApp order proposal coordination."""

    def __init__(self, deps: Any = None):
        self._deps = deps

    def _collab(self, name: str) -> Any:
        if self._deps is not None:
            return getattr(self._deps, name)
        main_mod = sys.modules.get("app.main")
        if main_mod is not None and hasattr(main_mod, name):
            return getattr(main_mod, name)
        raise AttributeError(f"Collaborator {name!r} is unavailable")

    def session(self) -> Any:
        return current_session()

    def basket_state(self) -> Optional[dict[str, Any]]:
        return current_basket_state()

    def purchase_context(self) -> Optional[dict[str, Any]]:
        return current_purchase_context()

    def is_uncertain(self) -> bool:
        return is_basket_uncertain()

    async def is_current(self) -> bool:
        return await is_basket_current()

    async def remember(self, mutation: BasketMutationContext) -> bool:
        session = self.session()
        if session is None or not session.turn.enabled:
            return False
        deduped = _deduplicate_selected_items(mutation.items)
        if deduped is None:
            return False
        session.turn = await session.store.save(
            session.turn, deduped, mutation.delivery, mutation.shortages, reason=mutation.reason, status=mutation.status
        )
        return session.turn.writable

    async def close(self, status: str) -> bool:
        return await close_basket_status(status)

    async def submit_order(self, awaitable: Any) -> Any:
        return await shield_submit_order(awaitable, deps=self._deps)

    async def _compute_stock_shortages(self, req: Any, items: list[dict[str, Any]]) -> tuple[list[dict[str, Any]], list[Any]]:
        normalized_items = _normalize_stock_items(items)
        try:
            products = await self._collab("postgres_db").get_products_by_ids(
                [item["product_id"] for item in normalized_items], req.seller_id, strict=True
            )
            product_names = {str(product["id"]): product["name"] for product in products}
            for item in normalized_items:
                item["product_name"] = product_names.get(item["product_id"], item["product_name"])
            return normalized_items, current_shortages(normalized_items, products, channel=req.channel)
        except Exception:
            return items, []

    async def stock_rejection(self, ctx: StockRejectionContext) -> Any:
        if getattr(ctx.outcome, "rejection_code", None) not in _STOCK_REJECTION_CODES:
            return ctx.outcome
        session = self.session()
        if session is None:
            return ctx.outcome
        items, shortages = await self._compute_stock_shortages(session.req, ctx.items)
        preserved = await self.remember(BasketMutationContext(items, ctx.delivery, shortages=shortages, reason="OUT_OF_STOCK"))
        if not shortages:
            return ctx.outcome
        reply = shortage_reply(
            shortages, preserved=preserved, current_text=ctx.current_text, history=ctx.history,
            custom_prompt=ctx.custom_prompt, reply_language=ctx.reply_language, channel=session.req.channel,
        )
        return OrderToolOutcome(reply, outcome="BUSINESS_REJECTION", rejection_code="OUT_OF_STOCK")

    async def purchase_api(self, action: str, req: Any, **values: Any) -> Optional[dict[str, Any]]:
        return await call_purchase_api(action, req, deps=self._deps, **values)

    async def load_purchase(self, req: Any) -> None:
        await load_whatsapp_purchase(req, deps=self._deps)

    async def review_purchase(self, req: Any, deadline: Optional[float]) -> None:
        await review_whatsapp_purchase(req, deadline, deps=self._deps)

    async def quote_purchase(self, req: Any, items: list[dict[str, Any]], delivery: dict[str, Any]) -> Optional[dict[str, Any]]:
        return await quote_whatsapp_purchase(req, items, delivery, deps=self._deps)

    def safe_summary(self, context: Optional[dict[str, Any]] = None, *, include_basket: bool = False) -> str:
        return render_safe_whatsapp_summary(context, include_basket=include_basket)

    async def _lookup_replacement_product(self, arguments: dict[str, Any], seller_id: str) -> Optional[dict[str, Any]]:
        if arguments.get("action") != "REPLACE_ITEM":
            return None
        try:
            identifier = str(uuid.UUID(str(arguments.get("replacement_product_id"))))
            products = await self._collab("postgres_db").get_products_by_ids([identifier], seller_id, strict=True)
            return products[0] if _is_valid_rejected_product(products, identifier) else None
        except Exception:
            return None

    async def _handle_show_basket(self, req: Any, state: dict[str, Any]) -> str:
        if state.get("status") == "ACTIVE":
            await self.quote_purchase(req, state["items"], state["delivery"])
        return self.safe_summary(include_basket=True)

    async def _handle_cancel_basket(self, action: str, req: Any, verify: Any) -> str:
        if not await verify({"action": action}):
            return self.safe_summary()
        session = self.session()
        context = self.purchase_context()
        if context.get("status") in {"QUOTED", "APPROVED"}:
            cancelled = await self.purchase_api(
                "review", req, purchaseId=context["purchaseId"], fingerprint=context["fingerprint"], decision="CANCEL"
            )
            if cancelled is None:
                return self.safe_summary()
            session.purchase_context = cancelled
        await self.close("CANCELLED")
        return "تلغات السلة. شنو بغيتي تختار دابا؟"

    async def _lookup_valid_target_product(self, raw_id: Any, seller_id: str) -> Optional[str]:
        try:
            identifier = str(uuid.UUID(str(raw_id)))
            products = await self._collab("postgres_db").get_products_by_ids([identifier], seller_id, strict=True)
            return identifier if _is_valid_rejected_product(products, identifier) else None
        except Exception:
            return None

    async def _handle_reject_item(self, ctx: dict[str, Any]) -> str:
        arguments, req, state = ctx["arguments"], ctx["req"], ctx["state"]
        identifier = await self._lookup_valid_target_product(arguments.get("target_product_id"), req.seller_id)
        if identifier is None or not await ctx["verify"](arguments):
            return self.safe_summary()
        if identifier in {item["product_id"] for item in state.get("items", [])}:
            return self.safe_summary()
        session = self.session()
        updated_rejected = list(dict.fromkeys([*ctx["rejected"], identifier]))[-20:]
        session.turn = await session.store.set_selection(
            session.turn, state.get("items", []), ctx["delivery"], rejected_product_ids=updated_rejected
        )
        return "هاد الاقتراح ما تزادش للسلة."

    async def _resolve_select_items(self, arguments: dict[str, Any], req: Any, state: dict[str, Any]) -> Optional[list[dict[str, Any]]]:
        raw = arguments.get("items")
        if not isinstance(raw, list) or not raw:
            return None
        enriched_raw = _enrich_selected_items_with_agreed_prices(raw, state, self._collab("normalize_arabic_item_name"))
        resolution = await self._collab("resolve_and_anchor_order_items")(seller_id=req.seller_id, raw_items=enriched_raw)
        return resolution["items"] if resolution.get("outcome") == "SUCCESS" else None

    async def _can_mutate_wa_basket(self, session: Any, arguments: dict[str, Any]) -> bool:
        if not _has_writable_session(session):
            return False
        if self.purchase_context() is None or arguments.get("ambiguous") is not False:
            return False
        return await self.is_current()

    def _is_show_basket_request(self, action: Any, message_text: str) -> bool:
        if action == "SHOW":
            return True
        if action not in _SHOW_OR_INTENT_ACTIONS:
            return False
        return conversation_intent(message_text) in {"unchanged", "current_basket"}

    async def _resolve_edited_wa_items(self, arguments: dict[str, Any], req: Any, state: dict[str, Any]) -> tuple[Optional[list[dict[str, Any]]], Optional[str]]:
        action = arguments.get("action")
        if action == "SELECT_ITEMS":
            return await self._resolve_select_items(arguments, req, state), None
        if action == "SET_DELIVERY":
            return state.get("items", []), None
        replacement = await self._lookup_replacement_product(arguments, req.seller_id)
        items, outcome = edited_basket(state, arguments, replacement)
        return (items, outcome) if outcome != "UNCLEAR" else (None, None)

    async def _quote_and_reply_wa_basket(self, ctx: dict[str, Any]) -> str:
        req, items, delivery = ctx["req"], ctx["items"], ctx["delivery"]
        session = self.session()
        session.turn = await session.store.set_selection(session.turn, items, delivery, rejected_product_ids=ctx["rejected"])
        context = await self.quote_purchase(req, items, delivery)
        error = getattr(session, "purchase_error", None)
        if context is None and error is not None:
            return await self.stock_rejection(StockRejectionContext(
                error, items, delivery, current_text=ctx["message_text"],
                history=req.history, custom_prompt=req.custom_prompt, reply_language=req.reply_language,
            ))
        if ctx["action"] == "SET_DELIVERY" and context is not None:
            if context.get("status") == "APPROVED" and _has_complete_delivery(delivery):
                return await self.invoke_order_proposal([], req=req, current_text=ctx["message_text"], verify=None)
        return self.safe_summary(context)

    async def _apply_wa_basket_edit(self, ctx: dict[str, Any]) -> str:
        arguments, req, state = ctx["arguments"], ctx["req"], ctx["state"]
        delivery = _merge_delivery_arguments(state.get("delivery", {}), arguments)
        rejected = list(state.get("rejected_product_ids", []))
        action = arguments.get("action")
        if action == "REJECT_ITEM":
            return await self._handle_reject_item({
                "arguments": arguments, "req": req, "state": state, "delivery": delivery, "rejected": rejected, "verify": ctx["verify"],
            })
        items, edit_outcome = await self._resolve_edited_wa_items(arguments, req, state)
        if edit_outcome == "CANCEL":
            return await self.update_wa_basket({"action": "CANCEL", "ambiguous": False}, req, ctx["message_text"], verify=ctx["verify"])
        if not items or not await ctx["verify"]({"items": items, "delivery": delivery, "action": action}):
            return self.safe_summary()
        return await self._quote_and_reply_wa_basket({
            "req": req, "items": items, "delivery": delivery, "rejected": rejected, "action": action, "message_text": ctx["message_text"],
        })

    async def update_wa_basket(self, arguments: dict[str, Any], req: Any, message_text: str, *, verify: Any) -> str:
        session = self.session()
        state = self.basket_state() or {}
        action = arguments.get("action")
        if not await self._can_mutate_wa_basket(session, arguments):
            return self.safe_summary()
        if self._is_show_basket_request(action, message_text):
            return await self._handle_show_basket(req, state)
        if action in {"CANCEL", "NEW_PURCHASE"}:
            return await self._handle_cancel_basket(action, req, verify)
        return await self._apply_wa_basket_edit({
            "arguments": arguments, "req": req, "state": state, "message_text": message_text, "verify": verify,
        })

    def _proposal_summary(self, context: Optional[dict[str, Any]] = None) -> OrderToolOutcome:
        return OrderToolOutcome(self.safe_summary(context), outcome="BUSINESS_REJECTION", rejection_code="CHECKOUT_CONFIRMATION_REQUIRED")

    def _merge_call_delivery_fields(self, args: dict[str, Any], delivery: dict[str, Any]) -> None:
        for field in _DELIVERY_FIELDS:
            aliases = _DELIVERY_FIELD_ALIASES.get(field, ())
            value = next((args[name] for name in (field, *aliases) if args.get(name) is not None), None)
            if value is not None:
                delivery[field] = value

    def _extract_proposal_inputs(self, tool_calls: list[Any], state: dict[str, Any]) -> Optional[tuple[dict[str, Any], list[dict[str, Any]]]]:
        delivery = dict(state.get("delivery", {}))
        raw_items: list[dict[str, Any]] = []
        for call in tool_calls:
            args = call.args
            if not isinstance(args, dict):
                return None
            self._merge_call_delivery_fields(args, delivery)
            candidates = args.get("items")
            if candidates is not None and not isinstance(candidates, list):
                return None
            if candidates:
                raw_items.extend(candidates)
            elif any(key in args for key in _ITEM_KEY_FIELDS):
                raw_items.append(args)
        return delivery, raw_items

    async def _resolve_proposal_items(
        self, req: Any, raw_items: list[dict[str, Any]], state: dict[str, Any], current_text: str
    ) -> tuple[Optional[list[dict[str, Any]]], Optional[OrderToolOutcome]]:
        if not raw_items:
            return state.get("items", []), None
        fragments = getattr(req, "message_fragments", None)
        if _should_apply_fragment_quantity(fragments, state, raw_items):
            try:
                raw_items = apply_fragment_quantity(raw_items, fragments)
            except ValueError:
                return None, self._proposal_summary()
        merged = merge_basket_candidate({"items": raw_items}, state)
        if merged is None:
            return None, self._proposal_summary()
        resolution = await self._collab("resolve_and_anchor_order_items")(seller_id=req.seller_id, raw_items=merged["items"])
        if resolution.get("outcome") != "SUCCESS":
            return None, order_outcome("BUSINESS_REJECTION", resolution.get("outcome"), current_text=current_text, channel="WHATSAPP")
        return resolution["items"], None

    async def _proposal_precheck_failure(
        self, session: Any, context: Optional[dict[str, Any]], req: Any, current_text: str
    ) -> Optional[OrderToolOutcome]:
        if has_conflicting_fragment_epochs(req):
            return order_outcome(
                "BUSINESS_REJECTION",
                "CHECKOUT_STATE_CHANGED",
                current_text=current_text,
                history=req.history,
                custom_prompt=req.custom_prompt,
                reply_language=req.reply_language,
                channel="WHATSAPP",
            )
        if not _has_writable_session(session) or context is None:
            return self._proposal_summary()
        if source_identity(req) is None or not await self.is_current():
            return self._proposal_summary()
        return None

    def _is_fresh_purchase_over_consumed(
        self, tool_calls: list[Any], context: dict[str, Any], current_text: str
    ) -> bool:
        state = self.basket_state() or {}
        if has_fresh_active_basket(state, context.get("purchaseId")):
            return True
        extracted = self._extract_proposal_inputs(tool_calls, {})
        raw_items = extracted[1] if extracted is not None else []
        if not raw_items:
            return False
        if conversation_intent(current_text) == "new":
            return True
        consumed_items = context.get("items") or []
        if not consumed_items:
            return True
        return not matches_consumed_items(raw_items, consumed_items, self._collab("normalize_arabic_item_name"))

    async def _consumed_proposal_outcome(self, context: dict[str, Any], req: Any, current_text: str) -> OrderToolOutcome:
        receipt = validated_order_receipt(context.get("receipt"), 200, req.seller_id, req.conversation_id, existing=True)
        if receipt is None:
            return order_outcome("AMBIGUOUS", current_text=current_text, channel="WHATSAPP")
        await self.close("COMPLETED")
        return OrderToolOutcome(existing_order_reply(receipt, current_text=current_text, channel="WHATSAPP"), outcome="SUCCESS", receipt=receipt)

    async def _approve_pure_confirmation(self, req: Any, context: dict[str, Any]) -> dict[str, Any]:
        if context.get("status") != "QUOTED":
            return context
        identity = source_identity(req)
        approved_ctx = await self.purchase_api(
            "review", req, purchaseId=context["purchaseId"], fingerprint=context["fingerprint"],
            decision="APPROVE", reviewSourceMessageId=identity["sourceMessageId"],
        )
        if approved_ctx is not None:
            self.session().purchase_context = approved_ctx
            return approved_ctx
        return context

    async def _verify_complete_purchase(self, verify: Any, items: list[dict[str, Any]], delivery: dict[str, Any]) -> bool:
        if verify is None:
            return False
        return bool(await verify({"items": items, "delivery": delivery, "action": "COMPLETE_PURCHASE"}))

    async def _verify_proposal_changes(self, ctx: dict[str, Any]) -> tuple[Optional[dict[str, Any]], Optional[OrderToolOutcome]]:
        items, delivery, state = ctx["items"], ctx["delivery"], ctx["state"]
        changed = _item_signature_set(items) != _item_signature_set(state.get("items", []))
        if changed and conversation_intent(ctx["current_text"]) in {"unchanged", "current_basket"}:
            return None, self._proposal_summary()
        delivery_changed = delivery != state.get("delivery", {})
        if not changed and not delivery_changed:
            return delivery, None
        if await self._verify_complete_purchase(ctx["verify"], items, delivery):
            return delivery, None
        if _should_keep_prior_delivery(changed, delivery_changed, ctx["context"]):
            return dict(state.get("delivery", {})), None
        return None, self._proposal_summary()

    async def _submit_approved_proposal(self, req: Any, context: dict[str, Any], delivery: dict[str, Any], current_text: str) -> Any:
        identity = source_identity(req)
        outcome = await self.submit_order(self._collab("submit_order_to_gateway")(
            seller_id=req.seller_id, conversation_id=req.conversation_id, user_id=req.user_id,
            message_id=identity["sourceMessageId"], delivery_name=delivery["delivery_name"],
            delivery_phone=delivery["delivery_phone"], city=delivery["city"], address=delivery["address"],
            items=quote_items(context), channel="WHATSAPP", ai_epoch=identity["aiEpoch"],
            purchase_context=context, current_text=current_text, history=req.history,
            custom_prompt=req.custom_prompt, reply_language=req.reply_language,
        ))
        outcome_status = getattr(outcome, "outcome", None)
        if outcome_status == "SUCCESS":
            await self.close("COMPLETED")
        elif outcome_status == "AMBIGUOUS":
            await self.close("UNKNOWN")
        return outcome

    async def _resolve_proposal_selection(
        self, tool_calls: list[Any], req: Any, state: dict[str, Any], current_text: str
    ) -> tuple[Optional[tuple[list[dict[str, Any]], dict[str, Any], bool]], Optional[OrderToolOutcome]]:
        extracted = self._extract_proposal_inputs(tool_calls, state)
        if extracted is None:
            return None, self._proposal_summary()
        delivery, raw_items = extracted
        items, failure = await self._resolve_proposal_items(req, raw_items, state, current_text)
        if failure is not None or not items:
            return None, failure or self._proposal_summary()
        pure_confirm = bool(state.get("items")) and is_clear_quote_confirmation(current_text)
        if pure_confirm:
            return (state["items"], dict(state.get("delivery", {})), True), None
        preserved = preserve_approved_negotiated_prices(items, state, self.purchase_context(), current_text)
        return (preserved, delivery, False), None

    async def _prepare_proposal_context(
        self, tool_calls: list[Any], req: Any, current_text: str, verify: Any
    ) -> tuple[Optional[tuple[list[dict[str, Any]], dict[str, Any], dict[str, Any]]], Optional[OrderToolOutcome]]:
        state = self.basket_state() or {}
        selected, select_error = await self._resolve_proposal_selection(tool_calls, req, state, current_text)
        if select_error is not None or selected is None:
            return None, select_error
        items, delivery, pure_confirm = selected
        context = self.purchase_context()
        verified_delivery, verify_error = await self._verify_proposal_changes({
            "items": items, "delivery": delivery, "state": state, "context": context, "current_text": current_text, "verify": verify,
        })
        if verify_error is not None or verified_delivery is None:
            return None, verify_error
        if pure_confirm:
            context = await self._approve_pure_confirmation(req, context)
        resolved_phone = resolve_delivery_phone_if_ready(
            verified_delivery, req.user_id, self._collab("resolve_order_delivery_phone")
        )
        if resolved_phone is not None:
            verified_delivery["delivery_phone"] = resolved_phone
        return (items, verified_delivery, context), None

    async def _quote_proposal_context(
        self, req: Any, items: list[dict[str, Any]], delivery: dict[str, Any], current_text: str
    ) -> tuple[Optional[dict[str, Any]], Optional[Any]]:
        session = self.session()
        session.turn = await session.store.set_selection(session.turn, items, delivery)
        context = await self.quote_purchase(req, items, delivery)
        error = getattr(session, "purchase_error", None)
        if context is None and error is not None:
            rejected = await self.stock_rejection(StockRejectionContext(
                error, items, delivery, current_text=current_text,
                history=req.history, custom_prompt=req.custom_prompt, reply_language=req.reply_language,
            ))
            return None, rejected
        if context is None or context["status"] != "APPROVED":
            return None, self._proposal_summary(context)
        if not _has_complete_delivery(delivery):
            return None, OrderToolOutcome(self.safe_summary(context), outcome="BUSINESS_REJECTION", rejection_code="CHECKOUT_DETAILS_REQUIRED")
        return context, None

    async def _submit_prepared_proposal(self, req: Any, prepared: tuple[list[dict[str, Any]], dict[str, Any], dict[str, Any]], current_text: str) -> Any:
        items, delivery, _ = prepared
        quoted_context, quote_error = await self._quote_proposal_context(req, items, delivery, current_text)
        if quote_error is not None or quoted_context is None:
            return quote_error
        if not await self.is_current():
            return self._proposal_summary()
        outcome = await self._submit_approved_proposal(req, quoted_context, delivery, current_text)
        return await self.stock_rejection(StockRejectionContext(
            outcome, items, delivery, current_text=current_text,
            history=req.history, custom_prompt=req.custom_prompt, reply_language=req.reply_language,
        ))

    async def invoke_order_proposal(self, tool_calls: list[Any], *, req: Any, current_text: str, verify: Any) -> Any:
        session = self.session()
        context = self.purchase_context()
        precheck_error = await self._proposal_precheck_failure(session, context, req, current_text)
        if precheck_error is not None:
            return precheck_error
        if context["status"] == "CONSUMED":
            if not self._is_fresh_purchase_over_consumed(tool_calls, context, current_text):
                return await self._consumed_proposal_outcome(context, req, current_text)
        prepared, prep_error = await self._prepare_proposal_context(tool_calls, req, current_text, verify)
        if prep_error is not None or prepared is None:
            return prep_error
        return await self._submit_prepared_proposal(req, prepared, current_text)

    def _can_resume_consumed(self, context: dict[str, Any], state: dict[str, Any]) -> bool:
        if context.get("status") != "CONSUMED":
            return False
        if state.get("status") not in {"UNKNOWN", "ACTIVE"}:
            return False
        return state.get("purchase_id") == context.get("purchaseId")

    def _can_resume_approved(self, context: dict[str, Any], state: dict[str, Any]) -> bool:
        if context.get("status") != "APPROVED" or state.get("status") != "ACTIVE":
            return False
        return _has_complete_delivery(state.get("delivery", {}))

    async def _resume_consumed_purchase(self, context: dict[str, Any], state: dict[str, Any], req: Any) -> Optional[dict[str, Any]]:
        if not self._can_resume_consumed(context, state):
            return None
        if state.get("status") == "ACTIVE" and conversation_intent(request_message_text(req)) == "new":
            await self.close("EMPTY")
            return None
        receipt = validated_order_receipt(context.get("receipt"), 200, req.seller_id, req.conversation_id, existing=True)
        if receipt is None:
            return None
        await self.close("COMPLETED")
        return {"agent_reply": existing_order_reply(receipt, channel="WHATSAPP"), "media_url": None, "media_type": None, "order_receipt": receipt}

    async def _resume_approved_purchase(self, context: dict[str, Any], state: dict[str, Any], req: Any) -> Optional[dict[str, Any]]:
        if not self._can_resume_approved(context, state):
            return None
        result = await self.invoke_order_proposal([], req=req, current_text="", verify=None)
        receipt_extra = {"order_receipt": result.receipt} if getattr(result, "outcome", None) == "SUCCESS" else {}
        return {"agent_reply": str(result), "media_url": None, "media_type": None, **receipt_extra}

    async def resume_purchase(self, req: Any) -> Optional[dict[str, Any]]:
        context = self.purchase_context()
        if context is None:
            return None
        state = self.basket_state() or {}
        consumed = await self._resume_consumed_purchase(context, state, req)
        if consumed is not None:
            return consumed
        return await self._resume_approved_purchase(context, state, req)

    async def edit_pending_basket(self, arguments: dict[str, Any], req: Any, message_text: str) -> tuple[Optional[dict[str, Any]], Optional[str]]:
        state = self.basket_state()
        replacement = await self._lookup_replacement_product(arguments, req.seller_id)
        items, action = edited_basket(state, arguments, replacement)
        if not await self.is_current() or action == "UNCLEAR":
            return None, basket_clarification(state, current_text=message_text, history=req.history, custom_prompt=req.custom_prompt, reply_language=req.reply_language)
        if action in {"CANCEL", "NEW_PURCHASE"}:
            if not await self.close("CANCELLED"):
                return None, str(order_outcome("BUSINESS_REJECTION", "CHECKOUT_STATE_CHANGED", current_text=message_text, history=req.history, custom_prompt=req.custom_prompt, reply_language=req.reply_language))
            language = order_reply_language(message_text, req.history, req.custom_prompt, req.reply_language)
            return None, _CANCEL_BASKET_REPLIES[language]
        if not await self.remember(BasketMutationContext(items, state["delivery"])):
            return None, basket_clarification(state, current_text=message_text, history=req.history, custom_prompt=req.custom_prompt, reply_language=req.reply_language)
        return {"status": "ACTIVE", "items": items, "delivery": state["delivery"]}, None


wa_basket_handler = WhatsAppBasketSessionHandler()


def _basket_state():
    return wa_basket_handler.basket_state()


def _wa_purchase_context():
    return wa_basket_handler.purchase_context()


async def _wa_purchase_api(action, req, **values):
    return await wa_basket_handler.purchase_api(action, req, **values)


async def _load_wa_purchase(req):
    return await wa_basket_handler.load_purchase(req)


async def _review_wa_purchase(req, deadline):
    return await wa_basket_handler.review_purchase(req, deadline)


async def _quote_wa_purchase(req, items, delivery):
    return await wa_basket_handler.quote_purchase(req, items, delivery)


def _wa_safe_summary(context=None, *, include_basket=False):
    return wa_basket_handler.safe_summary(context, include_basket=include_basket)


def _basket_uncertain():
    return wa_basket_handler.is_uncertain()


async def _basket_current():
    return await wa_basket_handler.is_current()


async def _remember_basket(request: Any, *positional: Any, **kwargs: Any) -> bool:
    if isinstance(request, BasketMutationContext):
        return await wa_basket_handler.remember(request)
    delivery = positional[0] if positional else kwargs.pop("delivery")
    return await wa_basket_handler.remember(BasketMutationContext(items=request, delivery=delivery, **kwargs))


async def _close_basket(status):
    return await wa_basket_handler.close(status)


async def _submit_basket_order(awaitable):
    return await wa_basket_handler.submit_order(awaitable)


async def _basket_stock_rejection(request: Any, *positional: Any, **kwargs: Any) -> Any:
    if isinstance(request, StockRejectionContext):
        return await wa_basket_handler.stock_rejection(request)
    items = positional[0] if len(positional) > 0 else kwargs.pop("items")
    delivery = positional[1] if len(positional) > 1 else kwargs.pop("delivery")
    return await wa_basket_handler.stock_rejection(StockRejectionContext(outcome=request, items=items, delivery=delivery, **kwargs))


async def _update_wa_basket(arguments, req, message_text, *, verify):
    return await wa_basket_handler.update_wa_basket(arguments, req, message_text, verify=verify)


async def _invoke_wa_order_proposal(tool_calls, *, req, current_text, verify):
    return await wa_basket_handler.invoke_order_proposal(tool_calls, req=req, current_text=current_text, verify=verify)


async def _resume_wa_purchase(req):
    return await wa_basket_handler.resume_purchase(req)


async def _edit_pending_basket(arguments, req, message_text):
    return await wa_basket_handler.edit_pending_basket(arguments, req, message_text)
