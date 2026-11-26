"""Execute the real Python order adapter against one disposable loopback gateway.

AST-load the unchanged public wrapper without importing application startup,
embedding models, workers or telemetry. All order adapter modules are real.
"""
import ast
import asyncio
import json
from pathlib import Path
import re
import socket
import sys
from types import SimpleNamespace
from typing import Any, Dict, List, Optional
from urllib.parse import urlsplit

import httpx


async def run(spec):
    root = Path(spec["root"])
    sys.path.insert(0, str(root / "ai-service"))
    endpoint = urlsplit(spec["baseUrl"])
    assert endpoint.scheme == "http" and endpoint.hostname == "127.0.0.1"
    allowed = (endpoint.hostname, endpoint.port)
    real_connect = socket.socket.connect
    real_connect_ex = socket.socket.connect_ex
    real_getaddrinfo = socket.getaddrinfo

    def check_address(sock, address):
        if sock.family in (socket.AF_INET, socket.AF_INET6) and tuple(address[:2]) != allowed:
            raise AssertionError("Unexpected network destination")

    def connect(sock, address):
        check_address(sock, address)
        return real_connect(sock, address)

    def connect_ex(sock, address):
        check_address(sock, address)
        return real_connect_ex(sock, address)

    def getaddrinfo(host, port, *args, **kwargs):
        host = host.decode() if isinstance(host, bytes) else host
        if (host, int(port)) != allowed:
            raise AssertionError("Unexpected DNS destination")
        return real_getaddrinfo(host, port, *args, **kwargs)

    socket.socket.connect = connect
    socket.socket.connect_ex = connect_ex
    socket.getaddrinfo = getaddrinfo
    wires, traces = [], []
    from app.customer_messages import sanitize_customer_message

    async def anchor(seller_id, raw_items):
        """Intercept only Python catalogue IO; Java still verifies its real rows."""
        products = {product["id"]: product for product in spec.get("products", [])}
        items = []
        for raw in raw_items:
            product = products.get(raw.get("product_id"))
            if product is None:
                raise AssertionError("Unconfigured synthetic product")
            items.append(dict(raw, product_id=product["id"], product_name=product["name"]))
        return {"outcome": "SUCCESS", "items": items}

    async with httpx.AsyncClient(trust_env=False) as client:
        async def post(url, **kwargs):
            response = await client.post(url, headers={
                "X-SmartTijara-Internal-Secret": spec["internalSecret"]}, **kwargs)
            wires.append({"status": response.status_code, "payload": kwargs["json"],
                          "body": response.json() if response.content else None})
            return response

        source = root / "ai-service/app/main.py"
        tree = ast.parse(source.read_text())
        main_defs = [
            node for node in tree.body
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))
            and node.name in {"normalize_arabic_item_name", "submit_order_to_gateway"}
        ]
        assert len(main_defs) == 2

        from app.conversation_context import normalize_moroccan_phone_py
        from app.order_gateway_client import GatewayOrderSubmission, submit_gateway_order
        from app.checkout_orchestration import prepare_checkout_to_gateway

        async def _basket_current():
            return True

        async def _remember_basket(*_args, **_kwargs):
            return None

        async def _basket_stock_rejection(result, *_args, **_kwargs):
            return result

        namespace = dict(
            Any=Any, Dict=Dict, List=List, Optional=Optional, re=re, httpx=httpx,
            ChatRequest=SimpleNamespace,
            GatewayOrderSubmission=GatewayOrderSubmission,
            submit_gateway_order=submit_gateway_order,
            normalize_moroccan_phone_py=normalize_moroccan_phone_py,
            resolve_and_anchor_order_items=anchor,
            sanitize_customer_message=sanitize_customer_message,
            http_post=post,
            get_gateway_internal_base_url=lambda: spec["baseUrl"],
            _trace_pipeline=lambda event, **values: traces.append({"event": event, **values}),
            _basket_current=_basket_current,
            _basket_state=lambda: None,
            _remember_basket=_remember_basket,
            _basket_stock_rejection=_basket_stock_rejection,
        )
        exec(compile(ast.Module(body=main_defs, type_ignores=[]), str(source), "exec"), namespace)
        sys.modules["app.main"] = SimpleNamespace(**namespace)
        outcomes = []
        for arguments in spec.get("submissions", []):
            outcome = await namespace["submit_order_to_gateway"](**arguments)
            outcomes.append({"outcome": outcome.outcome, "reason": outcome.rejection_code,
                             "receipt": outcome.receipt, "reply": str(outcome)})
        preparations = []
        for preparation in spec.get("preparations", []):
            request = SimpleNamespace(**preparation["request"])
            answer = await prepare_checkout_to_gateway(
                request, preparation["arguments"], preparation["text"])
            preparations.append(answer)
        return {"outcomes": outcomes, "preparations": preparations, "wires": wires, "traces": traces}


if __name__ == "__main__":
    print(json.dumps(asyncio.run(run(json.load(sys.stdin))), ensure_ascii=False))
