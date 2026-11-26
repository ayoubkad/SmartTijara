import asyncio
import redis.asyncio as aioredis

async def main():
    r = aioredis.from_url("redis://localhost:6379")
    try:
        res = await r.set("test_key", "val", nx=True, px=60000)
        print("SET Result:", res)
    finally:
        await r.delete("test_key")
        await r.close()

asyncio.run(main())
