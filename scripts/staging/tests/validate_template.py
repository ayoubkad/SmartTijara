"""Render the actual staging stack with private synthetic values, never secrets."""
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[3]


def fixture_values():
    values = {}
    for line in (ROOT / ".env.staging.example").read_text().splitlines():
        key, separator, value = line.partition("=")
        if separator:
            values[key] = value
    values.update(STAGING_HOSTNAME="staging.example.com", ACME_EMAIL="validation@example.com",
                  STAGING_ALLOWED_CIDRS="192.0.2.10/32")
    for key in ("POSTGRES_PASSWORD", "REDIS_PASSWORD", "SMARTTIJARA_SECURITY_JWT_SECRET",
                "SMARTTIJARA_INTERNAL_API_SECRET", "EVOLUTION_API_KEY", "EVOLUTION_WEBHOOK_SECRET", "GEMINI_API_KEY"):
        values[key] = secrets.token_hex(32)
    for key, image in (("STAGING_API_IMAGE", "api"), ("STAGING_AI_IMAGE", "ai"), ("STAGING_WEB_IMAGE", "web")):
        values[key] = "ghcr.io/synthetic/smarttijara/" + image + ":" + "a" * 40
    return values


def main():
    with tempfile.TemporaryDirectory(prefix="smarttijara-staging-config-") as directory:
        env = Path(directory) / "staging.env"
        for monitoring in (False, True):
            values = fixture_values()
            values["STAGING_MONITORING"] = str(monitoring).lower()
            values["STAGING_GRAFANA_PASSWORD"] = secrets.token_hex(24)
            env.write_text("".join(f"{key}={value}\n" for key, value in values.items()))
            env.chmod(0o600)
            subprocess.run([sys.executable, str(ROOT / "scripts/staging/validate.py"), "--env-file", str(env),
                            "--compose-file", str(ROOT / "docker-compose.staging.yml")], check=True)


if __name__ == "__main__":
    main()
