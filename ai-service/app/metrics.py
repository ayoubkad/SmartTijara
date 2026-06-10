import time
import asyncio
from prometheus_client import Histogram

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

class InstrumentedPipeline:
    """
    Transparent proxy wrapping aioredis pipelines to measure batch execute latency.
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
    Transparent O(1) proxy wrapping the aioredis client to automatically measure call durations.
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
