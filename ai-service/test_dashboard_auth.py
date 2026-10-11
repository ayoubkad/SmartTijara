import asyncio
import time
import unittest
import uuid

import jwt
from fastapi import FastAPI
from starlette.testclient import TestClient

from app.dashboard_auth import DashboardAuthMiddleware


class DashboardAuthTests(unittest.TestCase):
    KEY = "synthetic-staging-key-" + "a" * 48
    SELLER = str(uuid.uuid4())
    ISSUER = "smarttijara-staging"

    def token(self, **changes):
        claims = {"seller_id": self.SELLER, "iss": self.ISSUER, "exp": int(time.time()) + 60}
        claims.update(changes)
        return jwt.encode(claims, self.KEY, algorithm="HS256")

    def client(self, enabled=True):
        app = FastAPI()
        for path in DashboardAuthMiddleware.PATHS:
            app.add_api_route(path, lambda: {"ok": True}, methods=["GET"])
        app.add_api_route("/ready", lambda: {"ok": True})
        app.add_middleware(DashboardAuthMiddleware, enabled=enabled, secret=self.KEY, issuer=self.ISSUER)
        return TestClient(app)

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

            middleware = DashboardAuthMiddleware(upstream, enabled=True, secret=self.KEY, issuer=self.ISSUER)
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
