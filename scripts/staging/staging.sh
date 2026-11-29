#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
command_name="${1:-help}"
[[ $# == 0 ]] || shift

case "$command_name" in
    validate)
        use_current_images
        validate
        ;;
    build)
        validate
        # A SHA tag must describe the actual committed source.
        [[ -z "$(git -C "$STAGING_ROOT" -c core.fsmonitor=false status --porcelain --untracked-files=normal)" ]] || die 'Commit the intended release first; building immutable release tags from a dirty checkout is refused.'
        build_commit="$(git -C "$STAGING_ROOT" rev-parse HEAD)"
        compose config --format json | python3 -c 'import json,sys; services=json.load(sys.stdin)["services"]; sha=sys.argv[1]; refs=[services[name]["image"] for name in ("api-gateway","fastapi","web-widget")]; raise SystemExit(0 if all("@" not in image and image.rsplit(":",1)[-1]==sha for image in refs) else "Release build requires every application image tag to equal the current Git commit; digest references are deploy-only.")' "$build_commit"
        compose build --pull api-gateway fastapi web-widget
        ;;
    deploy)
        prepare_state
        lock_deployment
        if [[ $# == 3 ]]; then
            write_images "$STAGING_STATE_DIR/candidate.images.env" "$@"
            STAGING_IMAGE_FILE="$STAGING_STATE_DIR/candidate.images.env"
        elif [[ $# != 0 ]]; then
            die 'Usage: staging.sh deploy [API_IMAGE AI_IMAGE WEB_IMAGE]'
        fi
        validate
        compose pull --quiet
        # Start data services only; their persistent volumes are never recreated.
        # --remove-orphans drops a container whose service left this file
        # (the former fastapi-worker) before the single AI process starts.
        compose up -d --remove-orphans --wait --wait-timeout 180 postgres redis
        STAGING_IMAGE_FILE="$STAGING_IMAGE_FILE" STAGING_STATE_DIR="$STAGING_STATE_DIR" STAGING_ENV_FILE="$STAGING_ENV_FILE" STAGING_BACKUP_DIR="$STAGING_BACKUP_DIR" "$STAGING_ROOT/scripts/staging/backup.sh"
        if [[ -f "$STAGING_STATE_DIR/current.images.env" ]]; then
            cp "$STAGING_STATE_DIR/current.images.env" "$STAGING_STATE_DIR/previous.images.env"
        fi
        # Failures require explicit operator recovery: no silent database/image rollback.
        if ! compose up -d --remove-orphans --wait --wait-timeout 300; then
            printf '%s\n' 'Staging rollout failed. Use status, inspect private host logs, and explicitly select a compatible rollback.' >&2
            exit 1
        fi
        smoke
        if [[ -n "$STAGING_IMAGE_FILE" ]]; then
            cp "$STAGING_IMAGE_FILE" "$STAGING_STATE_DIR/current.images.env"
        else
            compose config --format json | python3 -c 'import json,sys; d=json.load(sys.stdin)["services"]; print("STAGING_API_IMAGE="+d["api-gateway"]["image"]); print("STAGING_AI_IMAGE="+d["fastapi"]["image"]); print("STAGING_WEB_IMAGE="+d["web-widget"]["image"])' > "$STAGING_STATE_DIR/current.images.env"
        fi
        printf '%s\n' 'Staging deployment passed internal smoke checks. Public HTTPS, browser SSE and real provider delivery still require explicit verification.'
        ;;
    smoke)
        use_current_images
        validate
        smoke
        ;;
    status)
        use_current_images
        validate
        compose ps --format json | python3 -c 'import json,sys; text=sys.stdin.read(); rows=json.loads(text) if text.lstrip().startswith("[") else [json.loads(line) for line in text.splitlines() if line.strip()]; [print(json.dumps({k:r.get(k) for k in ("Service","State","Health","Image")},sort_keys=True)) for r in rows]'
        ;;
    rollback)
        prepare_state
        lock_deployment
        [[ "${1:-}" == "--schema-compatible" ]] || die 'Review migrations first, then use: staging.sh rollback --schema-compatible [API_IMAGE AI_IMAGE WEB_IMAGE]'
        shift
        if [[ $# == 3 ]]; then
            write_images "$STAGING_STATE_DIR/rollback.images.env" "$@"
            STAGING_IMAGE_FILE="$STAGING_STATE_DIR/rollback.images.env"
        elif [[ $# == 0 && -f "$STAGING_STATE_DIR/previous.images.env" ]]; then
            STAGING_IMAGE_FILE="$STAGING_STATE_DIR/previous.images.env"
        else
            die 'Select three known-good image references or retain a previous deployment manifest.'
        fi
        validate
        compose pull --quiet api-gateway fastapi web-widget
        compose up -d --remove-orphans --no-deps --wait --wait-timeout 300 api-gateway fastapi web-widget
        smoke
        cp "$STAGING_IMAGE_FILE" "$STAGING_STATE_DIR/current.images.env"
        printf '%s\n' 'Application images rolled back. Database schema and persistent data were not rolled back.'
        ;;
    *)
        printf '%s\n' 'Usage: staging.sh {validate|build|deploy|smoke|status|rollback}'
        printf '%s\n' 'Set STAGING_ENV_FILE to a mode600 staging environment file. Production environments are refused.'
        ;;
esac
