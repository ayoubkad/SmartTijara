#!/usr/bin/env python3
"""Validate staging privately: never render Compose's resolved secret values."""
from __future__ import annotations

import argparse
import base64
import ipaddress
import json
import os
from pathlib import Path
import re
import shlex
import stat
import subprocess
import sys

PROJECT = "smarttijara-staging"
IMAGE_KEYS = ("STAGING_API_IMAGE", "STAGING_AI_IMAGE", "STAGING_WEB_IMAGE")
APP_SERVICES = ("api-gateway", "fastapi", "fastapi-worker", "web-widget")


class ValidationError(Exception):
    pass


def read_guard_values(path: Path) -> dict[str, str]:
    if not path.is_file():
        raise ValidationError("Staging environment file is missing.")
    if stat.S_IMODE(path.stat().st_mode) & 0o077:
        raise ValidationError("Staging environment file must have permissions 600 or stricter.")
    result = {}
    for line in path.read_text().splitlines():
        match = re.match(r"^(STAGING_ENVIRONMENT|POSTGRES_DB|STAGING_HOSTNAME|STAGING_ALLOWED_CIDRS|STAGING_MONITORING|ACME_EMAIL|STAGING_API_IMAGE|STAGING_AI_IMAGE|STAGING_WEB_IMAGE)=(.*)$", line)
        if match:
            try:
                parts = shlex.split(match[2], comments=True)
            except ValueError:
                raise ValidationError("Invalid quoting in staging guard configuration.") from None
            result[match[1]] = " ".join(parts)
    if result.get("STAGING_ENVIRONMENT") != "staging":
        raise ValidationError("STAGING_ENVIRONMENT must be staging; other environments are refused.")
    if not re.fullmatch(r"[a-z][a-z0-9_]*_staging", result.get("POSTGRES_DB", "")):
        raise ValidationError("POSTGRES_DB must be a lowercase name ending in _staging.")
    hostname = result.get("STAGING_HOSTNAME", "")
    if not re.fullmatch(r"(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,63}", hostname):
        raise ValidationError("STAGING_HOSTNAME must be an explicit DNS hostname.")
    if hostname.endswith((".trycloudflare.com", ".invalid", ".localhost")):
        raise ValidationError("Temporary tunnels and nonpublic placeholder hostnames are refused.")
    if "staging" not in hostname:
        raise ValidationError("STAGING_HOSTNAME must identify staging explicitly.")
    if not re.fullmatch(r"[^\s@]+@[^\s@]+\.[^\s@]+", result.get("ACME_EMAIL", "")):
        raise ValidationError("ACME_EMAIL is required for HTTPS certificate operations.")
    cidrs = result.get("STAGING_ALLOWED_CIDRS", "").split()
    if not cidrs:
        raise ValidationError("Operator/VPN CIDRs are required to restrict staging access.")
    try:
        networks = [ipaddress.ip_network(cidr, strict=True) for cidr in cidrs]
    except ValueError:
        raise ValidationError("An operator/VPN CIDR is invalid.") from None
    if any(network.prefixlen < (16 if network.version == 4 else 48) for network in networks):
        raise ValidationError("Broad operator/VPN CIDRs are refused; use narrowly scoped egress addresses.")
    if result.get("STAGING_MONITORING", "false") not in {"true", "false"}:
        raise ValidationError("STAGING_MONITORING must be true or false.")
    return result


def valid_image(value: str) -> bool:
    return bool(re.fullmatch(r"[a-z0-9][a-z0-9./_:-]*(?::[0-9a-f]{40}|@sha256:[0-9a-f]{64})", value))


def audit_config(config: dict, guards: dict[str, str]) -> None:
    if config.get("name") != PROJECT:
        raise ValidationError("Compose project must be smarttijara-staging.")
    services = config.get("services", {})
    required = {"postgres", "redis", "api-gateway", "fastapi", "fastapi-worker", "web-widget", "evolution", "vector-index", "caddy"}
    if not required.issubset(services):
        raise ValidationError("A required staging service is missing.")
    if services["postgres"].get("environment", {}).get("POSTGRES_DB") != guards["POSTGRES_DB"]:
        raise ValidationError("Resolved PostgreSQL database disagrees with the staging environment file.")
    for service in APP_SERVICES:
        if not valid_image(services[service].get("image", "")):
            raise ValidationError("Application images must use full immutable SHA tags or digest references.")
    if services["fastapi"]["image"] != services["fastapi-worker"]["image"]:
        raise ValidationError("API and worker must run the same AI image.")
    gateway = services["api-gateway"].get("environment", {})
    postgres = services["postgres"].get("environment", {})
    redis = services["redis"].get("environment", {})
    secrets = [postgres.get("POSTGRES_PASSWORD", ""), redis.get("REDIS_PASSWORD", "")]
    secret_keys = ("SMARTTIJARA_SECURITY_JWT_SECRET", "SMARTTIJARA_INTERNAL_API_SECRET", "EVOLUTION_API_KEY", "EVOLUTION_WEBHOOK_SECRET")
    secrets += [gateway.get(key, "") for key in secret_keys]
    if any(not isinstance(value, str) or len(value) < 32 for value in secrets) or len(set(secrets)) != len(secrets):
        raise ValidationError("Staging database, Redis, JWT, internal and Evolution secrets must be independent and at least 32 characters.")
    if any(not re.fullmatch(r"[0-9a-fA-F]{32,}", value) for value in secrets[:2]):
        raise ValidationError("Database and Redis passwords must be hexadecimal to remain safe in connection URIs.")
    if len(services["fastapi"].get("environment", {}).get("GEMINI_API_KEY", "")) < 16:
        raise ValidationError("A separate staging AI provider credential is required.")
    if str(gateway.get("IG_ENABLED", "false")).lower() == "true":
        if not re.fullmatch(r"[0-9]+", gateway.get("IG_APP_ID", "")) or not re.fullmatch(r"v[0-9]+\.[0-9]+", gateway.get("IG_GRAPH_API_VERSION", "")):
            raise ValidationError("Enabled Instagram requires a test app ID and explicit API version.")
        if any(len(gateway.get(key, "")) < 32 for key in ("IG_APP_SECRET", "IG_WEBHOOK_VERIFY_TOKEN")):
            raise ValidationError("Enabled Instagram requires independent app secret and webhook verification token.")
        try:
            encryption_key = base64.b64decode(gateway.get("IG_ENCRYPTION_KEY", ""), validate=True)
        except (ValueError, TypeError):
            encryption_key = b""
        if len(encryption_key) != 32:
            raise ValidationError("Instagram encryption key must encode exactly 32 independent bytes in Base64.")
    if guards.get("STAGING_MONITORING") == "true":
        grafana_password = services.get("grafana", {}).get("environment", {}).get("GF_SECURITY_ADMIN_PASSWORD", "")
        if len(grafana_password) < 20 or grafana_password.lower() in {"admin", "changeme", "password"}:
            raise ValidationError("Enabled monitoring requires an independent strong Grafana password.")
    for name, service in services.items():
        if service.get("container_name"):
            raise ValidationError("Global container names are refused in staging.")
        if service.get("network_mode") == "host" or service.get("privileged"):
            raise ValidationError("Host networking and privileged containers are refused in staging.")
        for port in service.get("ports", []):
            if name != "caddy" and port.get("host_ip") not in {"127.0.0.1", "::1"}:
                raise ValidationError("Only Caddy may publish ports beyond loopback.")
            if name in {"postgres", "redis", "fastapi", "fastapi-worker", "api-gateway", "evolution"}:
                raise ValidationError("Internal application/data service host ports are refused.")
        for mount in service.get("volumes", []):
            if mount.get("type") == "bind" and Path(mount.get("source", "")).name == ".env":
                raise ValidationError("Local .env mounts are refused in staging.")
    for volume in config.get("volumes", {}).values():
        if volume.get("external") or not volume.get("name", "").startswith(PROJECT + "_"):
            raise ValidationError("Volumes must be owned by the isolated staging project.")
    for network in config.get("networks", {}).values():
        if network.get("external") or not network.get("name", "").startswith(PROJECT + "_"):
            raise ValidationError("Networks must be owned by the isolated staging project.")


def compose_environment() -> dict[str, str]:
    # Shell variables cannot silently override database, domain or secret values.
    keys = ("PATH", "HOME", "DOCKER_CONFIG", "DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_TLS_VERIFY", "DOCKER_CERT_PATH", "SSH_AUTH_SOCK")
    return {key: os.environ[key] for key in keys if key in os.environ}


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--env-file", type=Path, required=True)
    parser.add_argument("--compose-file", type=Path, required=True)
    parser.add_argument("--image-file", type=Path)
    args = parser.parse_args()
    try:
        guards = read_guard_values(args.env_file)
        command = ["docker", "compose", "--project-name", PROJECT, "--env-file", str(args.env_file)]
        if guards.get("STAGING_MONITORING") == "true":
            command += ["--profile", "monitoring"]
        if args.image_file:
            if not args.image_file.is_file():
                raise ValidationError("Image manifest is missing.")
            lines = args.image_file.read_text().splitlines()
            if len(lines) != 3 or any(not re.fullmatch(key + r"=.+", line) for key, line in zip(IMAGE_KEYS, lines)):
                raise ValidationError("Image manifests may override only the three staging application image references.")
            command += ["--env-file", str(args.image_file)]
        command += ["-f", str(args.compose_file), "config", "--format", "json"]
        result = subprocess.run(command, env=compose_environment(), capture_output=True, text=True)
        if result.returncode:
            raise ValidationError("Compose validation failed; check required variables and the installed Compose version. Resolved output is withheld to protect secrets.")
        audit_config(json.loads(result.stdout), guards)
    except (ValidationError, OSError, json.JSONDecodeError) as error:
        message = str(error) if isinstance(error, ValidationError) else "Unable to read or validate staging configuration."
        print(message, file=sys.stderr)
        return 1
    print("Staging isolation, immutable images and Compose configuration verified.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
