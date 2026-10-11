#!/usr/bin/env bash
set -euo pipefail
umask 077
root_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
[[ $# == 1 && -f "$1" ]] || { printf '%s\n' 'Usage: restore-test.sh /protected/path/postgres.dump' >&2; exit 1; }
backup_path="$1"
for tool in docker python3; do command -v "$tool" >/dev/null || { printf 'Required tool missing: %s\n' "$tool" >&2; exit 1; }; done
restore_id="smarttijara-staging-restore-$(python3 -c 'import secrets; print(secrets.token_hex(8))')"
restore_image="${STAGING_RESTORE_POSTGRES_IMAGE:-pgvector/pgvector:pg15}"
restore_error="$(mktemp "${TMPDIR:-/tmp}/smarttijara-restore-error.XXXXXX")"
cleanup() {
    # The random owned container has a disposable anonymous volume; no staging volumes are referenced.
    docker rm -fv "$restore_id" >/dev/null 2>&1 || true
}
trap cleanup EXIT
docker run -d --name "$restore_id" --label smarttijara.restore-test=true --network none \
    -e POSTGRES_USER=restore_test -e POSTGRES_DB=restore_test_staging \
    -e POSTGRES_PASSWORD=disposable-restore-only "$restore_image" >/dev/null
ready=false
for attempt in {1..60}; do
    if docker exec "$restore_id" pg_isready -h 127.0.0.1 -U restore_test -d restore_test_staging >/dev/null 2>&1; then ready=true; break; fi
    sleep 1
done
[[ "$ready" == true ]] || { printf '%s\n' 'Disposable restore database did not become ready.' >&2; exit 1; }
if ! docker exec -i "$restore_id" pg_restore -U restore_test -d restore_test_staging \
    --no-owner --no-acl --exit-on-error < "$backup_path" > /dev/null 2> "$restore_error"; then
    printf 'Restore failed; private diagnostic file: %s\n' "$restore_error" >&2
    exit 1
fi
docker exec "$restore_id" psql -U restore_test -d restore_test_staging -v ON_ERROR_STOP=1 -Atc \
    "SELECT count(*) FROM information_schema.tables WHERE table_schema NOT IN ('pg_catalog','information_schema');" \
    | python3 -c 'import json,sys; from pathlib import Path; count=int(sys.stdin.read().strip()); manifest=Path(sys.argv[1]+".manifest.json"); expected=json.loads(manifest.read_text())["user_tables"] if manifest.exists() else None; print("Disposable restoration verified; user tables:", count); raise SystemExit(0 if count > 0 and (expected is None or count == expected) else 1)' "$backup_path"
printf '%s\n' 'The isolated database will be removed. This proves archive restoration, not production recovery or off-host retention.'
