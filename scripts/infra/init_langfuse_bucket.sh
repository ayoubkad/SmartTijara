#!/bin/sh
set -eu

: "${AWS_ACCESS_KEY_ID:?MinIO access key must be configured}"
: "${AWS_SECRET_ACCESS_KEY:?MinIO secret key must be configured}"
: "${MINIO_ENDPOINT:?MinIO endpoint must be configured}"
: "${LANGFUSE_BUCKET:?Langfuse bucket must be configured}"

# S3 signing and path-style requests are supported by both AWS CLI v2 and MinIO.
aws configure set default.s3.addressing_style path
s3api() {
  aws --endpoint-url "$MINIO_ENDPOINT" --cli-connect-timeout 2 \
    --cli-read-timeout 5 s3api "$@"
}

attempt=0
until s3api list-buckets >/dev/null 2>&1; do
  attempt=$((attempt + 1))
  if [ "$attempt" -ge "${MINIO_INIT_MAX_ATTEMPTS:-60}" ]; then
    echo "MinIO did not become ready for authenticated S3 requests" >&2
    exit 1
  fi
  sleep "${MINIO_INIT_RETRY_SECONDS:-2}"
done

if ! s3api head-bucket --bucket "$LANGFUSE_BUCKET" >/dev/null 2>&1; then
  # A second initializer may create the bucket concurrently. A final successful
  # head request proves ownership/access rather than masking a creation failure.
  if ! s3api create-bucket --bucket "$LANGFUSE_BUCKET" >/dev/null 2>&1; then
    s3api head-bucket --bucket "$LANGFUSE_BUCKET" >/dev/null 2>&1 || {
      echo "Could not create or access the Langfuse bucket" >&2
      exit 1
    }
  fi
fi
s3api head-bucket --bucket "$LANGFUSE_BUCKET" >/dev/null 2>&1
echo "Langfuse bucket is ready"
