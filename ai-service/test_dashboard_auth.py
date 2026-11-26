import asyncio
import hashlib
import time
import unittest
import uuid

import jwt
from fastapi import FastAPI
from starlette.testclient import TestClient

from app.dashboard_auth import DashboardAuthMiddleware


class MemoryAuthSessions:
    """Stand-in for the Redis keys written by the gateway revocation filter."""

    def __init__(self, values=None, broken=False):
        self.values = {} if values is None else dict(values)
        self.broken = broken

    async def get(self, key):
        if self.broken:
            raise ConnectionError("redis unavailable")
        return self.values.get(key)


class DashboardAuthTests(unittest.TestCase):
    KEY = "synthetic-staging-key-" + "a" * 48
    SELLER = str(uuid.uuid4())
    ISSUER = "smarttijara-staging"

    def token(self, **changes):
        claims = {"seller_id": self.SELLER, "iss": self.ISSUER, "exp": int(time.time()) + 60}
        claims.update(changes)
        return jwt.encode(claims, self.KEY, algorithm="HS256")

    def client(self, enabled=True, session_store="default"):
        app = FastAPI()
        for path in DashboardAuthMiddleware.PATHS:
            app.add_api_route(path, lambda: {"ok": True}, methods=["GET"])
        app.add_api_route("/ready", lambda: {"ok": True})
        if session_store == "default":
            session_store = MemoryAuthSessions()
        options = {"enabled": enabled, "secret": self.KEY, "issuer": self.ISSUER}
        if session_store is not None:
            options["session_store"] = session_store
        app.add_middleware(DashboardAuthMiddleware, **options)
        return TestClient(app)

    def test_revoked_jti_cookie_cannot_reread_dashboard(self):
        jti = "11111111-1111-1111-1111-111111111111"
        store = MemoryAuthSessions({"smarttijara:auth:revoked-jti:" + jti: "1"})
        token = self.token(jti=jti)
        with self.client(session_store=store) as client:
            client.cookies.set("jwt", token)
            response = client.get("/api/v1/settings/whatsapp-status?merchant_id=" + self.SELLER)
            self.assertEqual(response.status_code, 401)
            self.assertEqual(response.headers["Cache-Control"], "no-store")

    def test_superseded_token_version_cannot_reread_dashboard(self):
        seller = "a75fb482-5acc-4c21-9086-e093666814d1"
        store = MemoryAuthSessions({"smarttijara:auth:token-version:" + seller: "2"})
        stale = self.token(seller_id=seller.upper(), token_version=1)
        fresh = self.token(seller_id=seller, token_version=2)
        with self.client(session_store=store) as client:
            stale_response = client.get(
                "/api/v1/dashboard/overview?merchant_id=" + seller,
                headers={"Authorization": "Bearer " + stale})
            fresh_response = client.get(
                "/api/v1/dashboard/overview?merchant_id=" + seller,
                headers={"Authorization": "Bearer " + fresh})
            self.assertEqual(stale_response.status_code, 401)
            self.assertEqual(fresh_response.status_code, 200)
        legacy = self.token(seller_id=seller)
        string_claim = self.token(seller_id=seller, token_version="1")
        with self.client(session_store=store) as client:
            self.assertEqual(client.get(
                "/api/v1/dashboard/overview?merchant_id=" + seller,
                headers={"Authorization": "Bearer " + legacy}).status_code, 401)
            self.assertEqual(client.get(
                "/api/v1/dashboard/overview?merchant_id=" + seller,
                headers={"Authorization": "Bearer " + string_claim}).status_code, 401)

    def test_token_without_jti_is_revoked_by_its_digest(self):
        token = self.token()
        digest = hashlib.sha256(token.encode("utf-8")).hexdigest()
        store = MemoryAuthSessions({"smarttijara:auth:revoked-jti:" + digest: "1"})
        kept = self.token(jti="22222222-2222-2222-2222-222222222222")
        with self.client(session_store=store) as client:
            revoked = client.get(
                "/api/v1/settings/whatsapp-events?merchant_id=" + self.SELLER,
                headers={"Authorization": "Bearer " + token})
            other = client.get(
                "/api/v1/settings/whatsapp-events?merchant_id=" + self.SELLER,
                headers={"Authorization": "Bearer " + kept})
            self.assertEqual(revoked.status_code, 401)
            self.assertEqual(other.status_code, 200)

    def test_revocation_store_outage_rejects_dashboard_read(self):
        with self.client(session_store=MemoryAuthSessions(broken=True)) as client:
            response = client.get(
                "/api/v1/dashboard/overview?merchant_id=" + self.SELLER,
                headers={"Authorization": "Bearer " + self.token(jti="33333333-3333-3333-3333-333333333333")})
            self.assertEqual(response.status_code, 401)
            self.assertEqual(response.headers["Cache-Control"], "no-store")

    def test_application_uses_shared_redis_for_session_revocation(self):
        from app.main import app, dashboard_redis
        wired = [
            middleware.kwargs.get("session_store")
            for middleware in app.user_middleware
            if middleware.cls is DashboardAuthMiddleware
        ]
        self.assertEqual(wired, [dashboard_redis])

    def test_enabled_auth_without_revocation_store_rejects(self):
        with self.client(session_store=None) as client:
            response = client.get(
                "/api/v1/dashboard/overview?merchant_id=" + self.SELLER,
                headers={"Authorization": "Bearer " + self.token()})
            self.assertEqual(response.status_code, 401)

    def test_bearer_and_httponly_cookie_work_for_all_dashboard_reads(self):
        for path in DashboardAuthMiddleware.PATHS:
            with self.subTest(path=path), self.client() as client:
                url = path + "?merchant_id=" + self.SELLER
                self.assertEqual(client.get(url, headers={"Authorization": "Bearer " + self.token()}).status_code, 200)
                client.cookies.set("jwt", self.token())
                self.assertEqual(client.get(url).status_code, 200)

    def test_invalid_expired_wrong_issuer_or_missing_claim_is_rejected(self):
        tokens = ["", "malformed", self.token(exp=int(time.time()) - 5), self.token(iss="production"),
                  jwt.encode({"iss": self.ISSUER, "seller_id": self.SELLER}, self.KEY, algorithm="HS256"),
                  jwt.encode({"iss": self.ISSUER, "seller_id": self.SELLER, "exp": int(time.time()) + 60},
                             "different-synthetic-key" + "b" * 48, algorithm="HS256")]
        with self.client() as client:
            for token in tokens:
                with self.subTest(token_kind=tokens.index(token)):
                    result = client.get("/api/v1/dashboard/overview?merchant_id=" + self.SELLER,
                                        headers={"Authorization": "Bearer " + token})
                    self.assertEqual(result.status_code, 401)
                    self.assertEqual(result.headers["Cache-Control"], "no-store")

    def test_tenant_mismatch_and_ambiguous_query_are_rejected(self):
        with self.client() as client:
            for query in ["merchant_id=" + str(uuid.uuid4()), "merchant_id=invalid", "",
                          "merchant_id=" + self.SELLER + "&merchant_id=" + self.SELLER]:
                self.assertEqual(client.get("/api/v1/settings/whatsapp-events?" + query,
                                 headers={"Authorization": "Bearer " + self.token()}).status_code, 403)

    def test_cookie_does_not_override_invalid_explicit_authorization(self):
        with self.client() as client:
            client.cookies.set("jwt", self.token())
            self.assertEqual(client.get("/api/v1/dashboard/overview?merchant_id=" + self.SELLER,
                             headers={"Authorization": "Bearer invalid"}).status_code, 401)

    def test_health_and_local_opt_out_remain_available(self):
        with self.client() as client:
            self.assertEqual(client.get("/ready").status_code, 200)
        with self.client(enabled=False) as client:
            self.assertEqual(client.get("/api/v1/dashboard/overview?merchant_id=" + self.SELLER).status_code, 200)
        with self.assertRaises(RuntimeError):
            DashboardAuthMiddleware(None, enabled=True, secret="", issuer=self.ISSUER)

    def test_sse_chunks_forward_before_stream_completion(self):
        async def run():
            sent = []
            release = asyncio.Event()

            async def upstream(scope, receive, send):
                await send({"type": "http.response.start", "status": 200, "headers": []})
                await send({"type": "http.response.body", "body": b"event: ready\n\n", "more_body": True})
                await release.wait()
                await send({"type": "http.response.body", "body": b"event: heartbeat\n\n", "more_body": False})

            middleware = DashboardAuthMiddleware(
                upstream, enabled=True, secret=self.KEY, issuer=self.ISSUER,
                session_store=MemoryAuthSessions())
            scope = {"type": "http", "method": "GET", "path": "/api/v1/settings/whatsapp-events",
                     "query_string": ("merchant_id=" + self.SELLER).encode(),
                     "headers": [(b"cookie", ("jwt=" + self.token()).encode())]}

            async def send(message):
                sent.append(message)

            task = asyncio.create_task(middleware(scope, None, send))
            await asyncio.sleep(0)
            self.assertFalse(task.done())
            self.assertEqual(sent[-1]["body"], b"event: ready\n\n")
            release.set()
            await task
            self.assertEqual(len(sent), 3)

        asyncio.run(run())


if __name__ == "__main__":
    unittest.main()
