#!/bin/bash

# ensure_vector_index.sh
# Robust HNSW index repair for pgvector search.
# Handles race conditions, ensures CI/CD failure on errors, and waits for locks.
set -euo pipefail

# 1. Environment Setup
export PGHOST=${PGHOST:-"localhost"}
export PGPORT=${PGPORT:-"5432"}
export PGUSER=${PGUSER:-"testuser"}
export PGPASSWORD=${PGPASSWORD:?PGPASSWORD must be configured}
export PGDATABASE=${PGDATABASE:-"testdb"}

INDEX_NAME="idx_product_embeddings_hnsw"
TABLE_NAME="product_embeddings"
# Strict command for most operations
PSQL_CMD="psql -t -v ON_ERROR_STOP=1"

echo "🐘 Database: $PGUSER@$PGHOST:$PGPORT/$PGDATABASE"

# 2. Readiness Check
READY_ATTEMPTS=0
until pg_isready -h "$PGHOST" -p "$PGPORT"; do
  READY_ATTEMPTS=$((READY_ATTEMPTS + 1))
  if [ "$READY_ATTEMPTS" -ge 60 ]; then
    echo "PostgreSQL did not become ready" >&2
    exit 1
  fi
  echo "⏳ Waiting for PostgreSQL..."
  sleep 2
done

# 3. Status Check
IS_VALID=$($PSQL_CMD -c "
    SELECT i.indisvalid 
    FROM pg_class c 
    JOIN pg_index i ON c.oid = i.indexrelid 
    WHERE c.relname = '$INDEX_NAME';
" | xargs)

# 4. Repair if INVALID
if [ "$IS_VALID" = "f" ]; then
    echo "⚠️ Index $INDEX_NAME is INVALID. Dropping..."
    # Drop concurrently might take time, we allow this specific command to not stop on error 
    # to handle cases where it was already being dropped.
    psql -c "DROP INDEX CONCURRENTLY IF EXISTS $INDEX_NAME;"
    
    # CRITICAL: Wait until index is TRULY gone from pg_class
    echo "⏳ Waiting for cleanup to finalize..."
    RETRY_COUNT=0
    while $PSQL_CMD -c "SELECT 1 FROM pg_class WHERE relname='$INDEX_NAME'" | grep -q 1; do
        if [ $RETRY_COUNT -gt 30 ]; then
            echo "❌ Timeout waiting for index drop. Manual intervention required."
            exit 1
        fi
        sleep 2
        RETRY_COUNT=$((RETRY_COUNT + 1))
    done
    echo "🧹 Cleanup verified."
    IS_VALID="" # Mark as needing creation
fi

# 5. Build/Analyze Logic
if [ "$IS_VALID" = "t" ]; then
    echo "✅ Index is VALID. Updating statistics..."
    $PSQL_CMD -c "ANALYZE $TABLE_NAME;"
else
    echo "🚀 Building index $INDEX_NAME concurrently..."
    # We use ON_ERROR_STOP=1 to ensure the script (and CI/CD) fails if index build fails
    if $PSQL_CMD -c "
        CREATE INDEX CONCURRENTLY IF NOT EXISTS $INDEX_NAME 
        ON $TABLE_NAME 
        USING hnsw (embedding vector_cosine_ops) 
        WITH (m = 16, ef_construction = 64);
    "; then
        echo "✅ Index built successfully. Running ANALYZE..."
        $PSQL_CMD -c "ANALYZE $TABLE_NAME;"
    else
        echo "❌ FATAL: Failed to build index $INDEX_NAME."
        exit 1
    fi
fi

echo "🏁 Final Status:"
$PSQL_CMD -c "SELECT relname, indisvalid FROM pg_class c JOIN pg_index i ON c.oid = i.indexrelid WHERE c.relname = '$INDEX_NAME';"
