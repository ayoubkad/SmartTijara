#!/usr/bin/env python3
"""Write disposable CI credentials without printing them or using real providers."""
import os
from pathlib import Path
import secrets
import sys


def main() -> None:
    path = Path(sys.argv[1] if len(sys.argv) > 1 else ".env")
    if path.exists():
        raise SystemExit(f"Refusing to overwrite existing environment file: {path}")
    values = {
        "POSTGRES_USER": "ciuser",
        "POSTGRES_PASSWORD": secrets.token_hex(32),
        "POSTGRES_DB": "cidb",
        "POSTGRES_HOST": "postgres",
        "POSTGRES_PORT": "5432",
        "REDIS_HOST": "redis",
        "REDIS_PORT": "6379",
        "REDIS_PASSWORD": secrets.token_hex(32),
        "GEMINI_API_KEY": secrets.token_hex(32),
        "EVOLUTION_API_KEY": secrets.token_hex(32),
        "EVOLUTION_WEBHOOK_SECRET": secrets.token_hex(32),
        "SMARTTIJARA_SECURITY_JWT_SECRET": secrets.token_hex(48),
        "SMARTTIJARA_SECURITY_JWT_ISSUER": "smarttijara",
        "SMARTTIJARA_INTERNAL_API_SECRET": secrets.token_hex(32),
        "SMARTTIJARA_AUTH_COOKIE_SECURE": "false",
        "SMARTTIJARA_FRONTEND_URL": "http://localhost:3000",
        "SPRING_PROFILES_ACTIVE": "test",
        "ENVIRONMENT": "test",
        "AI_SERVICE_URL": "http://fastapi:8001",
        "EVOLUTION_API_URL": "http://evolution:8080",
        "SMARTTIJARA_EVOLUTION_AUTO_WEBHOOK": "false",
        "SMARTTIJARA_GATEWAY_WEBHOOK_URL": "http://api-gateway:8080",
        "CLOUDINARY_CLOUD_NAME": "ci",
        "CLOUDINARY_API_KEY": secrets.token_hex(16),
        "CLOUDINARY_API_SECRET": secrets.token_hex(32),
        "NEXT_PUBLIC_API_URL": "http://localhost:8080",
        "NEXT_PUBLIC_AI_API_URL": "http://localhost:8001",
        "OTEL_TRACES_EXPORTER": "none",
        "OTEL_METRICS_EXPORTER": "none",
        "OTEL_LOGS_EXPORTER": "none",
    }
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w") as stream:
        stream.write("".join(f"{key}={value}\n" for key, value in values.items()))
    print("Created disposable CI environment with generated secrets")


if __name__ == "__main__":
    main()
