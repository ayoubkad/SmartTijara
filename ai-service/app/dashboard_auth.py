"""JWT/tenant boundary for the three public dashboard reads, without SSE buffering."""
import uuid

import jwt
from starlette.requests import Request
from starlette.responses import JSONResponse


class DashboardAuthMiddleware:
    PATHS = frozenset({
        "/api/v1/dashboard/overview",
        "/api/v1/settings/whatsapp-status",
        "/api/v1/settings/whatsapp-events",
    })

    def __init__(self, app, *, enabled: bool, secret: str, issuer: str):
        if enabled and (len(secret.encode("utf-8")) < 32 or not issuer):
            raise RuntimeError("Dashboard authentication requires a JWT key and issuer.")
        self.app = app
        self.enabled = enabled
        self.secret = secret
        self.issuer = issuer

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
            response = JSONResponse({"detail": "Authentication required."}, status_code=401,
                                    headers={"Cache-Control": "no-store", "WWW-Authenticate": "Bearer"})
            return await response(scope, receive, send)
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
