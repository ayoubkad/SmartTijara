# syntax=docker/dockerfile:1
# ---------- Étape 1 : Build ----------
FROM python:3.15-slim AS builder

WORKDIR /build

RUN apt-get update && apt-get install -y --no-install-recommends \
    build-essential gcc g++ python3-dev libgomp1 \
    && rm -rf /var/lib/apt/lists/*

RUN pip install --no-cache-dir --upgrade pip setuptools wheel packaging

# PyTorch CPU uniquement - PAS de suffixe +cpu sur cet index
RUN pip install --user --no-cache-dir \
    torch torchvision torchaudio \
    --index-url https://download.pytorch.org/whl/cpu

COPY requirements.txt .
RUN pip install --user --no-cache-dir -r requirements.txt

# Pré-téléchargement du modèle pour éviter les délais au démarrage
ARG EMBEDDING_MODEL_REVISION=d128750597153bb5987e10b1c3493a34e5a4502a
ARG EMBEDDING_MODEL_DOWNLOAD_TIMEOUT_SECONDS=3600
COPY scripts/cache_embedding_model.py /build/cache_embedding_model.py
# Keep complete AND partial downloads if a build times out. API/worker builds
# share this cache, and the lock prevents duplicate concurrent downloads.
# A cache mount is not an image layer: explicitly export the pinned snapshot.
RUN --mount=type=cache,id=smarttijara-e5-cache,target=/root/.cache/huggingface,sharing=locked \
    HF_HUB_DISABLE_XET=1 HF_HUB_ETAG_TIMEOUT=10 HF_HUB_DOWNLOAD_TIMEOUT=60 \
    PYTHONUNBUFFERED=1 timeout --kill-after=30s "$EMBEDDING_MODEL_DOWNLOAD_TIMEOUT_SECONDS" \
    python /build/cache_embedding_model.py --revision "$EMBEDDING_MODEL_REVISION" --output /opt/huggingface \
    && HF_HOME=/opt/huggingface HF_HUB_OFFLINE=1 \
    timeout --kill-after=30s 300 python -u -c "from sentence_transformers import SentenceTransformer; model=SentenceTransformer('intfloat/multilingual-e5-base', revision='$EMBEDDING_MODEL_REVISION', device='cpu', local_files_only=True); assert model.encode(['query: build verification']).shape == (1, 768); print('Pinned embedding model verified offline.')"

# ---------- Étape 2 : Runtime ----------
FROM python:3.15-slim
ARG EMBEDDING_MODEL_REVISION=d128750597153bb5987e10b1c3493a34e5a4502a

WORKDIR /app

RUN apt-get update && apt-get install -y --no-install-recommends \
    libgomp1 libstdc++6 \
    && rm -rf /var/lib/apt/lists/*

RUN useradd -m -u 1000 appuser && chown -R appuser:appuser /app

COPY --from=builder --chown=appuser:appuser /root/.local /home/appuser/.local
COPY --from=builder --chown=appuser:appuser /opt/huggingface /home/appuser/.cache/huggingface

ENV PATH=/home/appuser/.local/bin:$PATH \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    ONNXRUNTIME_DISABLE_CPUINFO_WARNING=1 \
    PYTHONPATH=/app \
    HF_HOME=/home/appuser/.cache/huggingface \
    EMBEDDING_MODEL_REVISION=$EMBEDDING_MODEL_REVISION \
    HF_HUB_OFFLINE=1

USER appuser

COPY --chown=appuser:appuser app ./app
COPY --chown=appuser:appuser scripts ./scripts

EXPOSE 8001

HEALTHCHECK --interval=30s --timeout=10s --start-period=5s --retries=3 \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://localhost:8001/ready')" || exit 1

CMD ["sh", "-c", "uvicorn app.main:app --host 0.0.0.0 --port 8001 --workers ${UVICORN_WORKERS:-1}"]
