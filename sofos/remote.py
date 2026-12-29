"""Modo red: usar Sofos desde otro aparato (p. ej. la app de Android) en el mismo Wi-Fi.

Sólo se activa con `sofos --red`. Entonces el servidor escucha en toda la red local, pero
cualquier petición que no venga de esta Mac debe traer el token secreto (cookie `sofos_token`,
cabecera `X-Sofos-Token` o, una sola vez, `?t=` en la URL, que deja la cookie puesta).
El token se genera una vez y vive en ~/.sofos/remote-token; la APK lo lleva incorporado.
"""

import os
import secrets
import socket
import subprocess
from http.cookies import SimpleCookie
from urllib.parse import parse_qsl, urlencode

from sofos.config import DATA_DIR

TOKEN_FILE = DATA_DIR / "remote-token"
APK_FILE = DATA_DIR / "android" / "sofos.apk"
COOKIE = "sofos_token"
SERVICE_TYPE = "_sofos._tcp"
LOCAL_CLIENTS = {"127.0.0.1", "::1"}


def enabled() -> bool:
    return os.environ.get("SOFOS_REMOTE") == "1"


def token() -> str:
    """Token secreto del modo red (se crea la primera vez, sólo legible por ti)."""
    if TOKEN_FILE.exists():
        value = TOKEN_FILE.read_text().strip()
        if value:
            return value
    TOKEN_FILE.parent.mkdir(parents=True, exist_ok=True)
    value = secrets.token_urlsafe(32)
    TOKEN_FILE.write_text(value)
    TOKEN_FILE.chmod(0o600)
    return value


def lan_ip() -> str | None:
    """IP de esta Mac en la red local (la que usaría para salir a internet)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))  # UDP: no envía nada, sólo elige la interfaz
        return s.getsockname()[0]
    except OSError:
        return None
    finally:
        s.close()


# El shell espera en `read` a que se cierre su entrada, cosa que pasa siempre que Sofos termina
# (Ctrl+C, cerrar la terminal, kill -9…), y entonces apaga el anuncio: nunca queda huérfano.
_WATCH = """trap '' INT HUP; "$@" & read _; kill $!"""


def _run_while_alive(command: list[str]) -> subprocess.Popen:
    """Corre `command` en segundo plano sólo mientras este proceso siga vivo."""
    return subprocess.Popen(
        ["/bin/sh", "-c", _WATCH, "sofos", *command],
        stdin=subprocess.PIPE,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )


def advertise(port: int) -> subprocess.Popen:
    """Anuncia Sofos por Bonjour para que la app de Android encuentre la Mac sola."""
    global _advert  # sin esta referencia se cerraría la entrada y el anuncio terminaría
    _advert = _run_while_alive(["dns-sd", "-R", "Sofos", SERVICE_TYPE, "local", str(port)])
    return _advert


class TokenMiddleware:
    """Middleware ASGI: deja pasar a esta Mac; al resto le exige el token."""

    def __init__(self, app, secret: str):
        self.app = app
        self.secret = secret

    def _ok(self, value: str | None) -> bool:
        return bool(value) and secrets.compare_digest(value.encode(), self.secret.encode())

    async def __call__(self, scope, receive, send):
        if scope["type"] not in ("http", "websocket"):
            return await self.app(scope, receive, send)
        client = (scope.get("client") or ("", 0))[0]
        if client in LOCAL_CLIENTS:
            return await self.app(scope, receive, send)

        headers = {k.decode("latin-1").lower(): v.decode("latin-1") for k, v in scope.get("headers", [])}
        cookie = SimpleCookie()
        try:
            cookie.load(headers.get("cookie", ""))
        except Exception:
            pass
        if self._ok(headers.get("x-sofos-token")) or (COOKIE in cookie and self._ok(cookie[COOKIE].value)):
            return await self.app(scope, receive, send)

        query = parse_qsl(scope.get("query_string", b"").decode("latin-1"), keep_blank_values=True)
        given = next((v for k, v in query if k == "t"), None)
        if scope["type"] == "http" and self._ok(given):
            # Enlace con ?t=: dejar la cookie y redirigir a la misma URL sin el token.
            rest = urlencode([(k, v) for k, v in query if k != "t"])
            location = scope["path"] + (f"?{rest}" if rest else "")
            set_cookie = f"{COOKIE}={self.secret}; Path=/; Max-Age=315360000; HttpOnly; SameSite=Lax"
            await send({
                "type": "http.response.start",
                "status": 303,
                "headers": [(b"location", location.encode()), (b"set-cookie", set_cookie.encode())],
            })
            return await send({"type": "http.response.body", "body": b""})

        if scope["type"] == "websocket":
            return await send({"type": "websocket.close", "code": 1008})
        body = (
            "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'>"
            "<body style='font:16px system-ui;padding:24px'><h2>Sofos</h2>"
            "<p>Este aparato no tiene acceso. Usa la app Sofos para Android o el enlace "
            "que muestra la Mac al iniciar <code>sofos --red</code>.</p>"
        ).encode()
        await send({
            "type": "http.response.start",
            "status": 401,
            "headers": [(b"content-type", b"text/html; charset=utf-8")],
        })
        await send({"type": "http.response.body", "body": body})
