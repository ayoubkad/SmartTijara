"""JWT/tenant boundary for the three public dashboard reads, without SSE buffering."""
import hashlib
import logging
import uuid

import jwt
from starlette.requests import Request
from starlette.responses import JSONResponse

log = logging.getLogger(__name__)

# Same Redis keys as api-gateway JwtUtils. Caddy sends these three GETs
# straight to FastAPI, so this process has to apply the revocation itself.
REVOKED_JTI_KEY_PREFIX = "smarttijara:auth:revoked-jti:"
TOKEN_VERSION_KEY_PREFIX = "smarttijara:auth:token-version:"


def _parse_long(raw) -> int:
    if isinstance(raw, bytes):
        raw = raw.decode("utf-8", "replace")
    if isinstance(raw, bool) or raw is None:
        return 0
    if isinstance(raw, int):
        return raw
    if not isinstance(raw, str) or not raw.strip():
        return 0
    try:
        return int(raw.strip())
    except ValueError:
        return 0


def _token_version(claims) -> int:
    return _parse_long(claims.get("token_version"))


def _revocation_id(claims, raw_token: str) -> str:
    jti = claims.get("jti")
    if isinstance(jti, str) and jti.strip():
        return jti.strip()
    return hashlib.sha256(raw_token.encode("utf-8")).hexdigest()


async def dashboard_session_revoked(session_store, claims, raw_token, seller_id) -> bool:
    if session_store is None:
        return True
    try:
        marker = await session_store.get(REVOKED_JTI_KEY_PREFIX + _revocation_id(claims, raw_token))
        if marker == "1" or marker == b"1":
            return True
        required = _parse_long(await session_store.get(TOKEN_VERSION_KEY_PREFIX + str(seller_id)))
        return required > 0 and _token_version(claims) < required
    except Exception:
        log.warning("Dashboard session revocation check failed")
        return True


def _unauthorized():
    return JSONResponse({"detail": "Authentication required."}, status_code=401,
                        headers={"Cache-Control": "no-store", "WWW-Authenticate": "Bearer"})


class DashboardAuthMiddleware:
    PATHS = frozenset({
        "/api/v1/dashboard/overview",
        "/api/v1/settings/whatsapp-status",
        "/api/v1/settings/whatsapp-events",
    })

    def __init__(self, app, *, enabled: bool, secret: str, issuer: str, session_store=None):
        if enabled and (len(secret.encode("utf-8")) < 32 or not issuer):
            raise RuntimeError("Dashboard authentication requires a JWT key and issuer.")
        self.app = app
        self.enabled = enabled
        self.secret = secret
        self.issuer = issuer
        self.session_store = session_store

    async def __call__(self, scope, receive, send):
        if not self.enabled or scope["type"] != "http" or scope.get("path") not in self.PATHS:
            return await self.app(scope, receive, send)
        # These routes expose reads only. Preserve route method rejection.
        if scope.get("method") != "GET":
            return await self.app(scope, receive, send)
        request = Request(scope)
        authorization = request.headers.get("authorization")
        if authorization is not None:
            scheme, _, token = authorization.partition(" ")
            token = token.strip() if scheme.lower() == "bearer" else ""
        else:
            # The same-origin browser EventSource sends Java's HttpOnly cookie.
            token = request.cookies.get("jwt", "")
        try:
            claims = jwt.decode(token, self.secret, algorithms=["HS256"], issuer=self.issuer,
                                options={"require": ["exp", "iss", "seller_id"]})
            seller_id = uuid.UUID(claims["seller_id"])
        except (jwt.InvalidTokenError, ValueError, TypeError, AttributeError):
            return await _unauthorized()(scope, receive, send)
        if await dashboard_session_revoked(self.session_store, claims, token, seller_id):
            return await _unauthorized()(scope, receive, send)
        try:
            merchants = request.query_params.getlist("merchant_id")
            authorized = len(merchants) == 1 and uuid.UUID(merchants[0]) == seller_id
        except (ValueError, TypeError, AttributeError):
            authorized = False
        if not authorized:
            response = JSONResponse({"detail": "Merchant access denied."}, status_code=403,
                                    headers={"Cache-Control": "no-store"})
            return await response(scope, receive, send)
        # Direct ASGI forwarding preserves progressive body chunks and disconnects.
        return await self.app(scope, receive, send)
