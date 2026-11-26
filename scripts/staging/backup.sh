#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
use_current_images
validate
prepare_state

backup_name="postgres-$(date -u +%Y%m%dT%H%M%SZ)-$$.dump"
backup_path="$STAGING_BACKUP_DIR/$backup_name"
# stderr may include private relation/constraint details; it stays private.
if ! compose exec -T postgres sh -c 'exec pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom --no-owner --no-acl' > "$backup_path.partial" 2> "$STAGING_BACKUP_DIR/$backup_name.error"; then
    die 'Database backup failed; inspect the protected backup error file on the staging host.'
fi
[[ -s "$backup_path.partial" ]] || die 'Database backup is empty.'
mv "$backup_path.partial" "$backup_path"
chmod 600 "$backup_path"
compose exec -T postgres sh -c 'exec psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -Atc "SELECT json_build_object('\''user_tables'\'', count(*)) FROM information_schema.tables WHERE table_schema NOT IN ('\''pg_catalog'\'','\''information_schema'\'')"' > "$backup_path.manifest.json"
chmod 600 "$backup_path.manifest.json"
printf 'Backup created: %s\n' "$backup_path"
printf '%s\n' 'Copy this protected file to encrypted off-host storage and verify a disposable restore before relying on it.'
