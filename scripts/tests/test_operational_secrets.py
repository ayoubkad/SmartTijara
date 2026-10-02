"""Mocked credential checks; these tests never contact a stack or create tenants."""
import http.cookiejar
import importlib.util
import io
import json
import os
from pathlib import Path
import stat
import tempfile
import unittest
from unittest.mock import AsyncMock, MagicMock, patch


ROOT = Path(__file__).resolve().parents[2]


def load_module(name, path):
    spec = importlib.util.spec_from_file_location(name, ROOT / path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


replay = load_module("replay_dlq", "ai-service/scripts/replay_dlq.py")
prepare = load_module("prepare_tenants", "monitoring/k6/prepare_tenants.py")


class ReplayCredentialsTests(unittest.IsolatedAsyncioTestCase):
    async def test_missing_postgres_secret_fails_before_connection_fallback(self):
        with patch.dict(os.environ, {}, clear=True), patch.object(replay.asyncpg, "create_pool", AsyncMock()) as connect:
            with self.assertRaisesRegex(replay.ConfigurationError, "POSTGRES_PASSWORD must be configured"):
                await replay.get_db_pool()
            connect.assert_not_called()

    async def test_connection_diagnostics_do_not_disclose_postgres_secret(self):
        secret = "private-test-db-credential"
        with patch.dict(os.environ, {"POSTGRES_PASSWORD": secret}, clear=True), patch.object(
                replay.asyncpg, "create_pool", AsyncMock(side_effect=RuntimeError(secret))):
            with self.assertLogs("replay_dlq", "WARNING") as captured:
                self.assertIsNone(await replay.get_db_pool())
            self.assertNotIn(secret, " ".join(captured.output))

    async def test_unauthenticated_redis_configuration_is_rejected(self):
        with patch.dict(os.environ, {}, clear=True), patch.object(replay.aioredis, "from_url") as connect:
            with self.assertRaisesRegex(replay.ConfigurationError, "authenticated REDIS_URL must be configured"):
                await replay.get_redis_client()
            connect.assert_not_called()

    async def test_explicit_redis_password_is_passed_separately(self):
        with patch.dict(os.environ, {"REDIS_PASSWORD": "test-redis-password"}, clear=True), patch.object(
                replay.aioredis, "from_url") as connect:
            await replay.get_redis_client()
            connect.assert_called_once_with("redis://localhost:6379", password="test-redis-password", decode_responses=True)

    async def test_authenticated_redis_url_is_accepted(self):
        with patch.dict(os.environ, {"REDIS_URL": "rediss://:test-password@redis.example:6379"}, clear=True), patch.object(
                replay.aioredis, "from_url") as connect:
            await replay.get_redis_client()
            self.assertEqual(connect.call_count, 1)


class PrepareTenantsCredentialsTests(unittest.TestCase):
    def test_missing_credentials_fail_before_http_or_docker(self):
        with patch.dict(os.environ, {}, clear=True), patch.object(prepare, "register_tenant") as register:
            with self.assertRaisesRegex(prepare.ConfigurationError, "POSTGRES_USER must be configured"):
                prepare.run()
            register.assert_not_called()

    def test_fixture_schema_is_preserved_and_permissions_are_private(self):
        tokens = [{"sellerId": "00000000-0000-0000-0000-000000000001", "token": "test-token"}]
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "tokens.json"
            output.write_text("old fixture")
            output.chmod(0o644)
            prepare.save_fixture(output, tokens)
            self.assertEqual(json.loads(output.read_text()), {"tokens": tokens})
            self.assertEqual(stat.S_IMODE(output.stat().st_mode), 0o600)

    def test_registration_reads_http_only_cookie_instead_of_response_json_token(self):
        seller_id = "00000000-0000-0000-0000-000000000001"
        def cookie(name, value, http_only=False):
            return http.cookiejar.Cookie(0, name, value, None, False, "localhost", False, False,
                "/", True, False, None, True, None, None, {"HttpOnly": None} if http_only else {}, False)

        def build_opener(processor):
            opener = MagicMock()
            def open_request(request, timeout):
                if isinstance(request, str):
                    processor.cookiejar.set_cookie(cookie("XSRF-TOKEN", "test-csrf"))
                    return io.BytesIO(b"healthy")
                self.assertEqual(request.get_header("X-xsrf-token"), "test-csrf")
                processor.cookiejar.set_cookie(cookie("jwt", "cookie-issued-test-token", True))
                return io.BytesIO(json.dumps({"sellerId": seller_id, "token": "must-not-use-json-token"}).encode())
            opener.open.side_effect = open_request
            return opener

        with patch.object(prepare.urllib.request, "build_opener", side_effect=build_opener):
            self.assertEqual(prepare.register_tenant("http://localhost:8080", 1),
                             {"sellerId": seller_id, "token": "cookie-issued-test-token"})

    def test_docker_commands_receive_passwords_via_stdin_without_leaking_argv(self):
        config = {"postgres_container": "test-postgres", "postgres_user": "test-user", "postgres_db": "test-db",
                  "postgres_password": "private-test-postgres-password", "redis_container": "test-redis",
                  "redis_password": "private-test-redis-password"}
        with patch.object(prepare.subprocess, "run", return_value=MagicMock(returncode=0, stdout="0")) as run:
            prepare.upgrade_tenant(config, "00000000-0000-0000-0000-000000000001")
            self.assertEqual(run.call_count, 2)
            for call in run.call_args_list:
                arguments = " ".join(call.args[0])
                self.assertNotIn(config["postgres_password"], arguments)
                self.assertNotIn(config["redis_password"], arguments)
            self.assertEqual(run.call_args_list[0].kwargs["input"], config["postgres_password"] + "\n")
            self.assertEqual(run.call_args_list[1].kwargs["input"], config["redis_password"] + "\n")
            self.assertEqual(run.call_args_list[1].args[0][-1],
                             "smarttijara:ratelimit:plan:00000000-0000-0000-0000-000000000001")

    def test_redis_authentication_failure_is_not_treated_as_success(self):
        config = {"postgres_container": "test-postgres", "postgres_user": "test-user", "postgres_db": "test-db",
                  "postgres_password": "test-password", "redis_container": "test-redis", "redis_password": "test-password"}
        responses = [MagicMock(returncode=0, stdout="0"), MagicMock(returncode=0, stdout="NOAUTH Authentication required.")]
        with patch.object(prepare.subprocess, "run", side_effect=responses):
            with self.assertRaisesRegex(RuntimeError, "Redis tenant-cache invalidation failed"):
                prepare.upgrade_tenant(config, "00000000-0000-0000-0000-000000000001")


if __name__ == "__main__":
    unittest.main()
