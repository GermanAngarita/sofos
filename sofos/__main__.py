import argparse
import os
import threading
import webbrowser

import uvicorn

from sofos import remote
from sofos.config import HOST, PORT
from sofos.photos import clear_view_cache


def main() -> None:
    parser = argparse.ArgumentParser(prog="sofos")
    parser.add_argument(
        "--red", action="store_true",
        help="permitir usar Sofos desde otro aparato del mismo Wi-Fi (p. ej. la app de Android)",
    )
    parser.add_argument(
        "--sin-navegador", action="store_true", help="no abrir el navegador al iniciar (arranque automático)",
    )
    args = parser.parse_args()

    clear_view_cache()
    url = f"http://127.0.0.1:{PORT}"
    host = HOST
    if args.red:
        # Toda la red local, pero sólo con el token (ver sofos/remote.py).
        os.environ["SOFOS_REMOTE"] = "1"
        host = "0.0.0.0"
        token = remote.token()
        remote.advertise(PORT)
    print(f"Sofos corriendo en {url}  (Ctrl+C para salir)")
    if args.red:
        ip = remote.lan_ip() or "IP-DE-ESTA-MAC"
        print("Modo red activo: la app Sofos para Android encuentra esta Mac sola en el mismo Wi-Fi.")
        print(f"  Desde otro navegador: http://{ip}:{PORT}/?t={token}")
        if remote.APK_FILE.exists():
            print(f"  Descargar la APK:     http://{ip}:{PORT}/sofos.apk?t={token}")
    if not args.sin_navegador:
        threading.Timer(1.0, webbrowser.open, args=(url,)).start()
    # Sin --red sólo escucha en 127.0.0.1: nadie más en la red puede ver tus fotos/mensajes.
    uvicorn.run("sofos.server:app", host=host, port=PORT, log_level="warning")


if __name__ == "__main__":
    main()
