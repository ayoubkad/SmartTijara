# Docker deployment and smoke tests

Copy `.env.example` to `.env` and supply independently generated values for the
core database/Redis passwords, JWT secret, internal service secret, and Evolution
keys. The gateway and AI processes require an internal service secret of at least
32 bytes, including in development. `openssl rand -hex 32` produces a suitable
URL-safe value for these credentials. Keep `.env` private and outside Git; do not
paste resolved Compose configuration into logs because it contains credentials.
Existing installations must rotate the previously published infrastructure and
internal credentials. Changing a PostgreSQL password variable does not change an
existing database role: update that role separately before restarting clients.

When upgrading an existing checkout, replace any former public internal secret
in `.env` before starting the new images. A gateway restart loop ending with
`SMARTTIJARA_INTERNAL_API_SECRET must be an explicit, non-default secret of at
least 32 bytes` means the configured value was rejected; increasing healthcheck
timeouts cannot fix it. Set one independently generated secret shared by the
gateway and both AI roles. Keep the value out of terminal output and logs.
After updating `.env`, recreate the services so their environments are refreshed:

```sh
docker compose up -d --no-deps --wait api-gateway
docker compose up -d --no-deps --wait fastapi fastapi-worker
```

`docker compose restart` retains the old environment. This internal-secret
rotation does not require deleting volumes or changing PostgreSQL/Redis passwords.

`docker compose config --quiet` validates the deployment without printing
credentials. The default services are PostgreSQL, Redis, the gateway, vector-index
initialization, FastAPI, its background worker, the dashboard, and Evolution:

```sh
docker compose up -d --wait --build
```

The vector initializer waits for gateway readiness so Flyway has created its
tables. The gateway's production Flyway customizer selects a session advisory
lock because existing migrations create indexes concurrently; a transactional
advisory lock would block those indexes. Normal migration transaction behavior
is retained. Spring Boot 3.2 does not bind Flyway's PostgreSQL extension lock
setting, so the customizer configures that extension directly.
The gateway, AI processes, database, Redis, and dashboard retain readiness checks.
Evolution does not need a connected WhatsApp account for gateway startup.

## Optional services

Enable Firecrawl ingestion after configuring every `FIRECRAWL_*` secret listed in
the example. Enable local Langfuse after configuring the `LANGFUSE_*` database,
ClickHouse, MinIO, authentication, salt, and encryption values. The encryption key
must contain exactly 64 hexadecimal characters; generate it separately with
`openssl rand -hex 32`. Keep SDK keys empty when tracing is unused, or configure an
external Langfuse endpoint and its API keys explicitly.

```sh
docker compose --profile crawl up -d --wait --build
docker compose --profile observability up -d --wait --build
docker compose --profile crawl --profile observability up -d --wait --build
```

Compose interpolates variables in disabled profiles. Optional secret variables
therefore have empty placeholders, and one-shot secret checks reject missing
values before dependent infrastructure starts. Core services have no required
dependency on either optional profile. Missing optional credentials do not block
core configuration or startup; enabling their profile fails before upstream
containers can fall back to default credentials.

MinIO's public prebuilt server and client repositories were unavailable to
anonymous pulls during verification on 2026-10-02. The server is built from the
[official upstream release](https://github.com/minio/minio/releases/tag/RELEASE.2025-10-15T17-29-55Z)
at commit `9e49d5e7a648f00e26f2246f4dc28e6b07f8c84a`. Its source archive checksum and
public Go/Alpine base image digests are pinned in `infrastructure/minio/Dockerfile`.
The AGPL license is included in the image. Initial source builds need public
network access and can take longer than a prebuilt-image pull. MinIO's community
repositories are archived; select a supported storage lifecycle separately for a
long-lived production installation.

Bucket initialization uses the maintained
[official AWS CLI v2 image](https://docs.aws.amazon.com/cli/latest/userguide/getting-started-docker.html),
pinned to `2.37.8`. Its S3 endpoint is explicitly the internal MinIO service; it
does not contact AWS or need AWS account credentials. After MinIO reports ready,
the initializer waits for authenticated S3 access with bounded retries, verifies
the bucket, creates it when absent, and verifies access again. Repeated runs and
concurrent initialization succeed only when the bucket is accessible; creation
and permission failures do not get ignored. No credentials appear in commands
or initializer output.

## Production and monitoring

Production uses the base file and production overlay:

```sh
docker compose -f docker-compose.yml -f docker-compose.prod.yml config --quiet
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --wait --build
```

Set `SMARTTIJARA_FRONTEND_URL`, `NEXT_PUBLIC_API_URL`, and
`NEXT_PUBLIC_AI_API_URL` to the actual public HTTPS endpoints before building.
Both browser API URLs are embedded in the Next.js bundle, so changing them
requires rebuilding the dashboard. Use a trusted reverse proxy with the same
hostname for the dashboard and gateway: JavaScript must read the gateway's
host-only, non-HttpOnly CSRF cookie while authentication remains HttpOnly.
Different frontend/API subdomains are not supported by this cookie contract;
CORS configuration alone cannot make their CSRF cookie readable. Prefer one
HTTPS origin and configure trusted origins explicitly if using different ports
on that same hostname. Keep FastAPI private: its existing tenant-ID routes need
an authenticated proxy with tenant authorization before browser access. Set the
browser AI URL to that protected proxy endpoint, never an unauthenticated public
FastAPI port.
The production overlay forces secure cookies and production secret validation.
Development explicitly disables secure cookies for local HTTP only.

The optional GPU model server remains available with `--profile llm` and the
production overlay; it requires NVIDIA support and the existing model directory.
The overlay no longer requires the removed Chroma service. Gemini remains the
existing default provider.

The separate `docker-compose.sre.yml` monitoring stack requires
`GRAFANA_ADMIN_PASSWORD` and connects to the established default project's
network. All published monitoring ports and Langfuse's dashboard bind to loopback.
Expose selected dashboards through an authenticated reverse proxy if needed.
The main web dashboard remains the intended public application port.

## CI smoke test

CI generates disposable random credentials using
`python3 scripts/infra/create_ci_env.py`, which refuses to overwrite an existing
environment file and writes it with mode `0600`. CI never uses real provider
credentials or requests a WhatsApp connection. It validates the core Compose
model and executes the bucket-initialization regression tests, then starts:

```sh
docker compose -p smarttijara-ci -f docker-compose.yml -f docker-compose.ci.yml \
  up -d --wait --wait-timeout 600 --build \
  postgres redis api-gateway vector-index fastapi fastapi-worker web-widget
python3 scripts/infra/smoke_cookie_auth.py
```

The overlay requires Docker Compose 2.24.4 or newer. It removes fixed core
container names. For an isolated local smoke alongside another stack, generate
an environment file in a new path, supply that path using `--env-file` and
`SMARTTIJARA_CI_ENV_FILE`, choose a unique project name, and set `CI_POSTGRES_PORT`,
`CI_REDIS_PORT`, `CI_GATEWAY_PORT`, `CI_AI_PORT`, and `CI_WEB_PORT` to `0` for
random loopback ports. Use `docker compose port` to find them and pass the gateway
URL to the cookie smoke script. Never run the CI environment generator over your
working `.env` or remove another project's data volumes.

The real gateway smoke verifies password registration/login, cookie session
restoration, HttpOnly/SameSite/path properties, CSRF rejection, logout expiry,
and the absence of JWT fields in response JSON. It creates disposable test
accounts only. CI cleans up its own project volumes and environment file.
Langfuse, MinIO, ClickHouse, Firecrawl, Evolution, and the GPU server are excluded
from the core smoke. Test their optional profiles in a dedicated environment
before using them in production.
