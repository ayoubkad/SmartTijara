"""Prepare disposable load-test tenants and a private, ignored k6 token fixture.

Export POSTGRES_USER, POSTGRES_DB, POSTGRES_PASSWORD and REDIS_PASSWORD first.
TARGET_HOST and the container names may point to an isolated test stack.
This non-browser helper reads the HttpOnly login cookie; browsers never read JWTs.
"""
import http.cookiejar
import json
import os
from pathlib import Path
import secrets
import subprocess
import tempfile
import time
import urllib.request
import uuid


class ConfigurationError(ValueError):
    pass


def required_setting(name):
    value = os.getenv(name)
    if not value or "\n" in value or "\r" in value:
        raise ConfigurationError(f"{name} must be configured without line breaks")
    return value


def load_config():
    return {
        "target_host": os.getenv("TARGET_HOST", "http://localhost:8080").rstrip("/"),
        "postgres_user": required_setting("POSTGRES_USER"),
        "postgres_db": required_setting("POSTGRES_DB"),
        "postgres_password": required_setting("POSTGRES_PASSWORD"),
        "redis_password": required_setting("REDIS_PASSWORD"),
        "postgres_container": os.getenv("POSTGRES_CONTAINER", "smarttijara_postgres"),
        "redis_container": os.getenv("REDIS_CONTAINER", "smarttijara_redis"),
        "plan_key_prefix": os.getenv("SMARTTIJARA_RATELIMIT_PLAN_KEY_PREFIX", "smarttijara:ratelimit:plan"),
        "output_path": Path(os.getenv("K6_TOKENS_FILE", str(Path(__file__).with_name("tokens.json")))),
    }


def register_tenant(target_host, index):
    # A fresh jar prevents a previous seller's session from becoming a fixture.
    cookie_jar = http.cookiejar.CookieJar()
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookie_jar))
    with opener.open(f"{target_host}/health", timeout=10) as response:
        response.read()
    csrf = next((cookie.value for cookie in cookie_jar if cookie.name == "XSRF-TOKEN"), None)
    if not csrf:
        raise RuntimeError("Gateway did not issue the required CSRF cookie")

    payload = {
        "email": f"healthy-tenant-{index}-{uuid.uuid4().hex[:8]}@test.com",
        "name": f"Healthy Tenant {index}",
        "password": secrets.token_urlsafe(24),
        "personalPhone": f"+2126{secrets.randbelow(100000000):08d}",
    }
    request = urllib.request.Request(
        f"{target_host}/api/auth/register", data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json", "X-XSRF-TOKEN": csrf}, method="POST")
    with opener.open(request, timeout=20) as response:
        body = json.load(response)

    token_cookie = next((cookie for cookie in cookie_jar if cookie.name == "jwt"), None)
    if token_cookie is None or not token_cookie.value or not token_cookie.has_nonstandard_attr("HttpOnly"):
        raise RuntimeError("Gateway did not issue the required HttpOnly authentication cookie")
    # Validate the returned identifier before using it in the SQL statement.
    seller_id = str(uuid.UUID(body["sellerId"]))
    return {"sellerId": seller_id, "token": token_cookie.value}


def upgrade_tenant(config, seller_id):
    postgres = subprocess.run([
        "docker", "exec", "-i", config["postgres_container"], "sh", "-c",
        'IFS= read -r PGPASSWORD; export PGPASSWORD; exec psql -v ON_ERROR_STOP=1 -U "$1" -d "$2" -c "$3"',
        "sh", config["postgres_user"], config["postgres_db"],
        f"UPDATE sellers SET plan = 'PRO' WHERE id = '{seller_id}';",
    ], input=config["postgres_password"] + "\n", capture_output=True, text=True)
    if postgres.returncode:
        raise RuntimeError("PostgreSQL tenant upgrade failed")
    redis = subprocess.run([
        "docker", "exec", "-i", config["redis_container"], "sh", "-c",
        'IFS= read -r REDISCLI_AUTH; export REDISCLI_AUTH; exec redis-cli "$@"',
        "sh", "DEL", f"{config.get('plan_key_prefix', 'smarttijara:ratelimit:plan')}:{seller_id}",
    ], input=config["redis_password"] + "\n", capture_output=True, text=True)
    # redis-cli may report an authentication error while exiting successfully.
    if (redis.returncode or redis.stdout.strip().startswith(("NOAUTH", "WRONGPASS", "ERR"))
            or "AUTH failed" in redis.stderr):
        raise RuntimeError("Redis tenant-cache invalidation failed")


def save_fixture(output_path, tokens):
    # mkstemp creates mode 0600; replacing also repairs older permissive fixtures.
    descriptor, temporary_path = tempfile.mkstemp(prefix=".tokens-", dir=output_path.parent)
    try:
        os.fchmod(descriptor, 0o600)
        with os.fdopen(descriptor, "w") as stream:
            json.dump({"tokens": tokens}, stream, indent=2)
        os.replace(temporary_path, output_path)
    finally:
        if os.path.exists(temporary_path):
            os.unlink(temporary_path)


def run():
    config = load_config()  # Validate before creating any sellers.
    tokens = []
    print("Registering 20 disposable load-test sellers...")
    for index in range(1, 21):
        tenant = register_tenant(config["target_host"], index)
        upgrade_tenant(config, tenant["sellerId"])
        tokens.append(tenant)
        time.sleep(0.35)
    save_fixture(config["output_path"], tokens)
    print(f"Saved {len(tokens)} tenant credentials to {config['output_path']}")


if __name__ == "__main__":
    try:
        run()
    except ConfigurationError as error:
        raise SystemExit(str(error)) from None
    except Exception as error:
        # HTTP responses and subprocess diagnostics may contain private details.
        raise SystemExit(f"Tenant preparation failed ({type(error).__name__}); check the isolated stack configuration") from None
