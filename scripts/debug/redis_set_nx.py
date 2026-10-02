import asyncio
import os
import uuid
import redis.asyncio as aioredis

async def main():
    r = aioredis.from_url(os.environ["REDIS_URL"])
    key = f"smarttijara:debug:set-nx:{uuid.uuid4()}"
    try:
        res = await r.set(key, "val", nx=True, px=60000)
        print("SET Result:", res)
    finally:
        await r.delete(key)
        await r.aclose()

asyncio.run(main())
