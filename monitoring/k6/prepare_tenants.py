import urllib.request
import http.cookiejar
import json
import subprocess
import os
import uuid
import time

def run():
    target_host = "http://localhost:8080"

    # Set up cookie handler to store and send back session/CSRF cookies
    cookie_jar = http.cookiejar.CookieJar()
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookie_jar))
    urllib.request.install_opener(opener)

    # 1. Fetch CSRF token from /health
    health_url = f"{target_host}/health"
    csrf_token = None
    print("Fetching CSRF token from /health...")
    try:
        with urllib.request.urlopen(health_url) as res:
            res.read() # Consume response
            for cookie in cookie_jar:
                if cookie.name == "XSRF-TOKEN":
                    csrf_token = cookie.value
                    break
    except Exception as e:
        print(f"Failed to fetch CSRF token: {e}")
        return

    # 2. Register 20 sellers
    register_url = f"{target_host}/api/auth/register"
    tokens = []

    print("Registering 20 healthy sellers...")
    for i in range(1, 21):
        unique_id = str(uuid.uuid4())[:8]
        payload = {
            "email": f"healthy-tenant-{i}-{unique_id}@test.com",
            "name": f"Healthy Tenant {i}",
            "password": "password123",
            "personalPhone": f"065895{unique_id[-4:]}"
        }

        headers = {
            "Content-Type": "application/json",
            "X-XSRF-TOKEN": csrf_token or ""
        }
        req = urllib.request.Request(register_url, data=json.dumps(payload).encode(), headers=headers, method="POST")

        try:
            with urllib.request.urlopen(req) as res:
                resp_body = res.read().decode()
                resp_data = json.loads(resp_body)
                set_cookies = res.headers.get_all("Set-Cookie") or []
                jwt_header = next((value for value in set_cookies if value.lower().startswith("jwt=")), None)
                token = jwt_header.split(";", 1)[0].split("=", 1)[1] if jwt_header else ""
                if not jwt_header or "httponly" not in jwt_header.lower() or not token or token in resp_body:
                    raise RuntimeError("Registration must issue the JWT only as an HttpOnly cookie")
                seller_id = resp_data.get("sellerId")
                tokens.append({"sellerId": seller_id, "token": token})
            time.sleep(0.35)
        except Exception as e:
            print(f"Failed to register healthy seller {i}: {e}")
            if hasattr(e, 'read'):
                print(e.read().decode())
            return

    print(f"Successfully registered {len(tokens)} sellers.")

    # 3. Upgrade all registered sellers to PRO plan in postgres database
    for tenant in tokens:
        seller_id = tenant["sellerId"]
        print(f"Upgrading seller {seller_id} to PRO plan in database...")
        db_update = subprocess.run([
            "docker", "exec", "smarttijara_postgres",
            "psql", "-U", "smarttijara_user", "-d", "smarttijara_db",
            "-c", f"UPDATE sellers SET plan = 'PRO' WHERE id = '{seller_id}';"
        ], capture_output=True, text=True)

        # Invalidate / set Redis cache key to PRO
        subprocess.run([
            "docker", "exec", "smarttijara_redis",
            "redis-cli", "-a", "SecretRedis_2026",
            "DEL", f"plan:{seller_id}"
        ], capture_output=True, text=True)

    # 4. Save to tokens.json
    output_path = "/Users/ayoubkaddioui/IdeaProjects/SmartTijara/monitoring/k6/tokens.json"
    with open(output_path, "w") as f:
        json.dump({"tokens": tokens}, f, indent=2)

    print(f"Saved credentials to {output_path}")

if __name__ == "__main__":
    run()
