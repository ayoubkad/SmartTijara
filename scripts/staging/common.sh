#!/usr/bin/env bash
set -euo pipefail
umask 077

STAGING_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
STAGING_COMPOSE_FILE="$STAGING_ROOT/docker-compose.staging.yml"
STAGING_ENV_FILE="${STAGING_ENV_FILE:-$STAGING_ROOT/.env.staging}"
[[ "$STAGING_ENV_FILE" == /* ]] || STAGING_ENV_FILE="$PWD/$STAGING_ENV_FILE"
STAGING_STATE_DIR="${STAGING_STATE_DIR:-$STAGING_ROOT/.staging-state}"
STAGING_BACKUP_DIR="${STAGING_BACKUP_DIR:-$STAGING_STATE_DIR/backups}"
STAGING_IMAGE_FILE="${STAGING_IMAGE_FILE:-}"
STAGING_PROJECT=smarttijara-staging

die() { printf '%s\n' "$*" >&2; exit 1; }
require_tools() {
    local tool
    for tool in docker python3; do command -v "$tool" >/dev/null || die "Required tool is missing: $tool"; done
}
compose() {
    local -a clean_env=(env -i "PATH=$PATH" "HOME=$HOME")
    local key
    for key in DOCKER_CONFIG DOCKER_HOST DOCKER_CONTEXT DOCKER_TLS_VERIFY DOCKER_CERT_PATH SSH_AUTH_SOCK; do
        if [[ -n "${!key:-}" ]]; then clean_env+=("$key=${!key}"); fi
    done
    local -a command=(docker compose --project-name "$STAGING_PROJECT" --env-file "$STAGING_ENV_FILE")
    local monitoring
    monitoring="$(python3 - "$STAGING_ROOT" "$STAGING_ENV_FILE" <<'PY'
from pathlib import Path
import sys
sys.path.insert(0, str(Path(sys.argv[1]) / 'scripts/staging'))
from validate import read_guard_values
print(read_guard_values(Path(sys.argv[2])).get('STAGING_MONITORING', 'false'))
PY
)"
    if [[ "$monitoring" == true ]]; then command+=(--profile monitoring); fi
    if [[ -n "$STAGING_IMAGE_FILE" ]]; then command+=(--env-file "$STAGING_IMAGE_FILE"); fi
    "${clean_env[@]}" "${command[@]}" -f "$STAGING_COMPOSE_FILE" "$@"
}
validate() {
    require_tools
    local -a args=(--env-file "$STAGING_ENV_FILE" --compose-file "$STAGING_COMPOSE_FILE")
    if [[ -n "$STAGING_IMAGE_FILE" ]]; then args+=(--image-file "$STAGING_IMAGE_FILE"); fi
    python3 "$STAGING_ROOT/scripts/staging/validate.py" "${args[@]}"
}
prepare_state() {
    mkdir -p "$STAGING_STATE_DIR" "$STAGING_BACKUP_DIR"
    chmod 700 "$STAGING_STATE_DIR" "$STAGING_BACKUP_DIR"
}
use_current_images() {
    if [[ -z "$STAGING_IMAGE_FILE" && -f "$STAGING_STATE_DIR/current.images.env" ]]; then
        STAGING_IMAGE_FILE="$STAGING_STATE_DIR/current.images.env"
    fi
}
write_images() {
    local destination="$1"
    shift
    python3 - "$destination" "$@" <<'PY'
from pathlib import Path
import sys
import re
values = sys.argv[2:]
if len(values) != 3 or not all(re.fullmatch(r'[a-z0-9][a-z0-9./_:-]*(?::[0-9a-f]{40}|@sha256:[0-9a-f]{64})', value) for value in values):
    raise SystemExit('Supply exactly three immutable application image references.')
path = Path(sys.argv[1])
path.write_text(''.join(f'{key}={value}\n' for key, value in zip(('STAGING_API_IMAGE','STAGING_AI_IMAGE','STAGING_WEB_IMAGE'), values)))
path.chmod(0o600)
PY
}
lock_deployment() {
    mkdir "$STAGING_STATE_DIR/deploy.lock" 2>/dev/null || die "Another staging operation holds deploy.lock; inspect before removing a stale lock."
    printf '%s\n' "$$" > "$STAGING_STATE_DIR/deploy.lock/pid"
    trap 'rmdir_lock' EXIT
}
rmdir_lock() {
    # Only this operation's lock, never a database volume, is removed.
    if [[ -f "$STAGING_STATE_DIR/deploy.lock/pid" ]] && [[ "$(cat "$STAGING_STATE_DIR/deploy.lock/pid")" == "$$" ]]; then
        unlink "$STAGING_STATE_DIR/deploy.lock/pid"
        rmdir "$STAGING_STATE_DIR/deploy.lock"
    fi
}
smoke() {
    compose exec -T api-gateway curl -fsS --max-time 10 --output /dev/null http://localhost:8080/actuator/health/readiness
    local service
    for service in fastapi fastapi-worker; do
        compose exec -T "$service" python -c 'import urllib.request; urllib.request.urlopen("http://localhost:8001/ready", timeout=10).close()'
    done
    compose exec -T web-widget node -e 'fetch("http://127.0.0.1:3000").then(r=>{if(!r.ok)process.exit(1)}).catch(()=>process.exit(1))'
    compose exec -T evolution node -e 'fetch("http://127.0.0.1:8080").then(r=>{if(!r.ok)process.exit(1)}).catch(()=>process.exit(1))'
    compose exec -T redis sh -c 'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli ping' | python3 -c 'import sys; raise SystemExit(0 if sys.stdin.read().strip()=="PONG" else 1)'
    compose exec -T postgres sh -c 'exec psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -Atc "SELECT count(*) FROM flyway_schema_history WHERE success = false"' | python3 -c 'import sys; raise SystemExit(0 if sys.stdin.read().strip()=="0" else 1)'
    compose exec -T caddy caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile >/dev/null 2>&1
    compose exec -T caddy wget -q -O /dev/null http://127.0.0.1:8088/healthz
    printf '%s\n' 'Internal readiness, PostgreSQL migrations, Redis and proxy configuration passed.'
}
