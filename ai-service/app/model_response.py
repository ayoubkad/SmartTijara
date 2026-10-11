"""Read model tool calls without changing their objects, arguments or order."""
from collections.abc import Iterable
from typing import Any


def function_calls_from_parts(parts: Iterable[Any]) -> list[Any]:
    """Keep the existing SDK attribute/dictionary fallback and truthiness rules."""
    calls: list[Any] = []
    for part in parts:
        if part is None:
            continue
        call = getattr(part, "function_call", None)
        if call is None and isinstance(part, dict):
            call = part.get("function_call")
        if call:
            calls.append(call)
    return calls
