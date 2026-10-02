#!/usr/bin/env python3
"""Exercise the real cookie/CSRF contract against a disposable core stack."""
import http.cookiejar
import json
import secrets
import sys
import urllib.error
import urllib.request


def main() -> None:
    base_url = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
    cookies = http.cookiejar.CookieJar()
    client = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies))
    password = secrets.token_urlsafe(32)
    email = f"smoke-{secrets.token_hex(8)}@example.invalid"

    def request(path, method="GET", body=None, csrf=False):
        headers = {"Content-Type": "application/json"}
        if csrf:
            headers["X-XSRF-TOKEN"] = next(c.value for c in cookies if c.name == "XSRF-TOKEN")
        payload = json.dumps(body).encode() if body is not None else None
        try:
            response = client.open(urllib.request.Request(base_url + path, data=payload,
                                                         headers=headers, method=method), timeout=10)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            data = response.read()
            return response.status, json.loads(data) if data else None, response.headers

    registration = {"email": email, "name": "CI Smoke", "password": password}
    assert request("/api/auth/register", "POST", registration)[0] == 403, "Registration needs CSRF"
    assert request("/health")[0] == 200, "CSRF warmup failed"
    status, registered, headers = request("/api/auth/register", "POST", registration, csrf=True)
    assert status == 201, f"Registration returned {status}"
    assert "token" not in registered, "Registration JSON must not expose JWT"
    jwt_cookie = next(c for c in cookies if c.name == "jwt")
    assert jwt_cookie.has_nonstandard_attr("HttpOnly") and jwt_cookie.path == "/", "JWT cookie contract"
    jwt_header = next(h for h in headers.get_all("Set-Cookie", []) if h.startswith("jwt="))
    assert "SameSite=Lax" in jwt_header, "JWT SameSite policy"
    status, session, _ = request("/api/auth/session")
    assert status == 200 and session["sellerId"] == registered["sellerId"], "Cookie session restore"
    assert "token" not in session, "Session JSON must not expose JWT"
    assert request("/api/auth/logout", "POST")[0] == 403, "Logout needs CSRF"
    assert request("/api/auth/logout", "POST", csrf=True)[0] == 204, "Logout failed"
    assert not any(c.name == "jwt" for c in cookies), "Logout must expire JWT cookie"
    assert request("/api/auth/session")[0] == 401, "Logged out session remains unauthorized"
    assert request("/health")[0] == 200, "Login CSRF warmup failed"
    status, logged_in, _ = request("/api/auth/login", "POST", {"email": email, "password": password}, csrf=True)
    assert status == 200 and logged_in["sellerId"] == registered["sellerId"], "Password login failed"
    assert "token" not in logged_in, "Login JSON must not expose JWT"
    assert request("/api/auth/session")[0] == 200, "Password login cookie session"
    assert request("/api/auth/logout", "POST", csrf=True)[0] == 204, "Final logout failed"
    print("PASS real password register/login, HttpOnly cookie session, CSRF enforcement, logout; no JWT JSON")


if __name__ == "__main__":
    main()
