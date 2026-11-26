"""Official retry metadata is parsed without logging private provider data."""
from datetime import datetime, timezone
from email.utils import format_datetime
import logging
import re

import httpx
import pytest
from google import genai
from google.genai import errors, types

from app.ai_fallback import provider_retry_delay


NOW = 1_780_000_000.0
PRIVATE = "PRIVATE_PROVIDER_BODY_SENTINEL"
RETRY_INFO = "type.googleapis.com/google.rpc.RetryInfo"


def failure(header=None, details=None, nested=True):
    error = {"code": 429, "status": "RESOURCE_EXHAUSTED", "message": PRIVATE}
    if details is not None:
        error["details"] = details
    response = httpx.Response(429, headers={} if header is None else {"Retry-After": header},
                              request=httpx.Request("POST", "https://synthetic.invalid"))
    return errors.ClientError(429, {"error": error} if nested else error, response)


def info(value, kind=RETRY_INFO):
    return {"@type": kind, "retryDelay": value, "ignoredPrivateField": PRIVATE}


def checked_delay(error):
    delay, source = provider_retry_delay(error, now=NOW)
    # An internal source label cannot become a header, message, or arbitrary body value.
    assert isinstance(source, str) and re.fullmatch(r"[A-Za-z_]{1,40}", source)
    assert PRIVATE not in source
    return delay


@pytest.mark.parametrize("seconds", [0, 1, 12, 3600])
def test_retry_after_integer_seconds(seconds, caplog):
    caplog.set_level(logging.DEBUG)
    assert checked_delay(failure(str(seconds))) == seconds
    assert PRIVATE not in caplog.text


@pytest.mark.parametrize("offset", [2, 30, 7200])
def test_retry_after_http_date(offset):
    date = format_datetime(datetime.fromtimestamp(NOW + offset, timezone.utc), usegmt=True)
    assert checked_delay(failure(date)) == offset


@pytest.mark.parametrize("value,expected", [("0s", 0), ("1s", 1), ("1.250s", 1.25),
                                            ("0.000000001s", 0.000000001)])
@pytest.mark.parametrize("nested", [True, False])
def test_typed_retry_info_duration_from_both_sdk_error_shapes(value, expected, nested):
    assert checked_delay(failure(details=[info(value)], nested=nested)) == pytest.approx(expected)


@pytest.mark.parametrize("header,metadata,expected", [("12", "3.500s", 12),
                                                     ("3", "12.500s", 12.5)])
def test_conflicting_official_hints_honor_the_larger_minimum(header, metadata, expected):
    assert checked_delay(failure(header, [info(metadata)])) == expected


@pytest.mark.parametrize("header", ["-1", "NaN", "inf", "1.5", PRIVATE, "", "3;" + PRIVATE])
def test_invalid_retry_after_does_not_become_an_official_delay(header):
    assert checked_delay(failure(header)) is None


@pytest.mark.parametrize("value", ["-1s", "NaNs", "infs", "1e3s", "1", "0.0000000001s", "1s" + PRIVATE,
                                   True, None, {}, ["1s"]])
def test_malformed_retry_info_is_ignored(value):
    assert checked_delay(failure(details=[info(value)])) is None


def test_unrelated_private_error_details_are_not_used_as_a_retry_hint(caplog):
    caplog.set_level(logging.DEBUG)
    assert checked_delay(failure(details=[info("3s", "type.googleapis.com/google.rpc.DebugInfo"),
                                         {"message": PRIVATE, "retryDelay": "1s"}])) is None
    assert PRIVATE not in caplog.text


def test_large_official_delay_is_not_silently_shortened():
    # The caller must skip a retry that cannot fit its deadline; retrying sooner
    # than a provider minimum is not an acceptable way to meet a local budget.
    assert checked_delay(failure("3600", [info("7200s")])) == 7200


def test_missing_response_and_details_returns_no_hint():
    assert checked_delay(RuntimeError(PRIVATE)) is None


@pytest.mark.asyncio
async def test_actual_pinned_sdk_exposes_metadata_and_attempts_once_without_network(caplog):
    caplog.set_level(logging.WARNING)
    calls = 0

    async def transport(request):
        nonlocal calls
        calls += 1
        return httpx.Response(429, headers={"Retry-After": "12"}, json={"error": {
            "code": 429, "status": "RESOURCE_EXHAUSTED", "message": PRIVATE,
            "details": [info("3.500s")],
        }}, request=request)

    async with httpx.AsyncClient(transport=httpx.MockTransport(transport)) as http:
        client = genai.Client(api_key="synthetic-non-secret", http_options=types.HttpOptions(
            httpx_async_client=http, retry_options=types.HttpRetryOptions(attempts=1), timeout=20000))
        try:
            with pytest.raises(errors.APIError) as raised:
                await client.aio.models.generate_content(model="gemini-2.5-flash", contents="SYNTHETIC")
            assert raised.value.code == 429
            assert isinstance(raised.value.response, httpx.Response)
            assert checked_delay(raised.value) == 12
            assert calls == 1
            assert not client._api_client._use_aiohttp()
            assert client._api_client._http_options.retry_options.attempts == 1
            assert PRIVATE not in caplog.text
        finally:
            await client.aio.aclose()
            client.close()
