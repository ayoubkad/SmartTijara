import time
import asyncio
from prometheus_client import Histogram, Counter, Gauge

# Histogram for tracking AI inference call durations to Gemini
AI_INFERENCE_DURATION = Histogram(
    "smarttijara_ai_inference_duration_seconds",
    "Time spent in AI inference (Gemini API client call)",
    buckets=(0.1, 0.5, 1.0, 2.5, 5.0, 10.0, 20.0, 30.0, 60.0)
)

# Histogram for tracking Redis latency of operations
REDIS_LATENCY = Histogram(
    "smarttijara_redis_latency_seconds",
    "Latency of Redis operations",
    labelnames=["command"],
    buckets=(0.001, 0.005, 0.01, 0.05, 0.1, 0.5, 1.0, 2.0)
)

# Counter for tracking Redis connection/timeout errors
REDIS_ERRORS = Counter(
    "smarttijara_redis_errors_total",
    "Total count of Redis connection or timeout errors",
    labelnames=["command", "error_type"]
)

AI_INFERENCE_IN_FLIGHT = Gauge(
    "smarttijara_ai_inference_in_flight",
    "AI inference calls currently holding a provider concurrency slot",
    labelnames=["provider"]
)

AI_INFERENCE_CONCURRENCY_WAIT = Histogram(
    "smarttijara_ai_inference_concurrency_wait_seconds",
    "Time spent waiting for an AI provider concurrency slot",
    labelnames=["provider"],
    buckets=(0.001, 0.01, 0.05, 0.1, 0.5, 1.0, 2.5, 5.0, 10.0, 30.0, 60.0)
)

CHAT_DEBOUNCE_TASKS = Gauge(
    "smarttijara_chat_debounce_tasks",
    "Number of active chat debounce tasks"
)

REDIS_STREAM_PENDING = Gauge(
    "smarttijara_redis_stream_pending",
    "Redis Stream pending message count by stream and consumer group",
    labelnames=["stream", "group"]
)

REDIS_STREAM_LAG = Gauge(
    "smarttijara_redis_stream_lag",
    "Redis Stream lag by stream and consumer group",
    labelnames=["stream", "group"]
)

CHAT_DEAD_LETTER_LENGTH = Gauge(
    "smarttijara_chat_dead_letter_length",
    "Total count of dead letters in chat:dead stream"
)

# AI Generation outcome, provider rate limit, retry, and fallback counters
AI_GENERATION_SUCCESS_TOTAL = Counter(
    "smarttijara_ai_generation_success_total",
    "Total count of successful normal AI generations",
    labelnames=["channel", "failure_category"]
)

AI_GENERATION_DEGRADED_TOTAL = Counter(
    "smarttijara_ai_generation_degraded_total",
    "Total count of degraded AI generations using safe fallback",
    labelnames=["channel", "failure_category"]
)

AI_GENERATION_FAILED_TOTAL = Counter(
    "smarttijara_ai_generation_failed_total",
    "Total count of failed AI generations",
    labelnames=["channel", "failure_category"]
)

AI_PROVIDER_429_TOTAL = Counter(
    "smarttijara_ai_provider_429_total",
    "Total count of provider HTTP 429 rate limit errors",
    labelnames=["channel", "failure_category"]
)

AI_RETRY_TOTAL = Counter(
    "smarttijara_ai_retry_total",
    "Total count of AI model invocation retries",
    labelnames=["channel", "failure_category"]
)

AI_FALLBACK_CREATED_TOTAL = Counter(
    "smarttijara_ai_fallback_created_total",
    "Total count of fallback responses created",
    labelnames=["channel", "failure_category"]
)

# Sent/failed transport counters are emitted by the gateway's AiReplyMetrics
# after provider acceptance, never inferred here from an internal HTTP 200.

class InstrumentedPipeline:
    """
    Transparent proxy wrapping aioredis pipelines to measure batch execute latency and errors.
    """
    def __init__(self, pipe):
        self._pipe = pipe

    def __getattr__(self, name):
        attr = getattr(self._pipe, name)
        if name == "execute":
            async def wrapper(*args, **kwargs):
                start = time.time()
                try:
                    return await attr(*args, **kwargs)
                except Exception as e:
                    error_type = type(e).__name__
                    REDIS_ERRORS.labels(command="pipeline_execute", error_type=error_type).inc()
                    raise
                finally:
                    REDIS_LATENCY.labels(command="pipeline_execute").observe(time.time() - start)
            return wrapper
        return attr

    async def __aenter__(self):
        await self._pipe.__aenter__()
        return self

    async def __aexit__(self, exc_type, exc_val, exc_tb):
        await self._pipe.__aexit__(exc_type, exc_val, exc_tb)

class InstrumentedRedis:
    """
    Transparent O(1) proxy wrapping the aioredis client to automatically measure call durations and errors.
    """
    def __init__(self, client):
        self._client = client

    def __getattr__(self, name):
        attr = getattr(self._client, name)
        if callable(attr) and not name.startswith("_"):
            if asyncio.iscoroutinefunction(attr):
                async def wrapper(*args, **kwargs):
                    start = time.time()
                    try:
                        return await attr(*args, **kwargs)
                    except Exception as e:
                        error_type = type(e).__name__
                        REDIS_ERRORS.labels(command=name, error_type=error_type).inc()
                        raise
                    finally:
                        REDIS_LATENCY.labels(command=name).observe(time.time() - start)
                return wrapper
            elif name == "pipeline":
                def wrapper(*args, **kwargs):
                    pipe = attr(*args, **kwargs)
                    return InstrumentedPipeline(pipe)
                return wrapper
        return attr

    async def __aenter__(self):
        await self._client.__aenter__()
        return self

    async def __aexit__(self, exc_type, exc_val, exc_tb):
        await self._client.__aexit__(exc_type, exc_val, exc_tb)
