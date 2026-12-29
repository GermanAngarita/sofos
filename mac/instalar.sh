#!/bin/bash
# Deja esta Mac como la que permanece encendida con Sofos: instala, recupera los accesos de la
# otra Mac y arranca `sofos --red` solo al iniciar sesión (y lo reabre si se cae).
#
#   mac/instalar.sh ~/Downloads/sofos-accesos.tar.gz   # con los accesos de la otra Mac
#   mac/instalar.sh                                    # usa los que ya haya aquí
#   mac/instalar.sh --quitar                           # quita el arranque automático
set -euo pipefail
umask 077
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DATA="${SOFOS_DATA_DIR:-$HOME/.sofos}"
PORT="${SOFOS_PORT:-8765}"
LABEL="${SOFOS_LABEL:-local.sofos}"
AGENTS="${SOFOS_AGENTS_DIR:-$HOME/Library/LaunchAgents}"
PLIST="$AGENTS/$LABEL.plist"
DOMAIN="gui/$(id -u)"

stop_agent() {
  launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || return 0
  for _ in $(seq 1 50); do
    launchctl print "$DOMAIN/$LABEL" >/dev/null 2>&1 || return 0
    sleep 0.2
  done
}

if [ "${1:-}" = "--quitar" ]; then
  stop_agent
  rm -f "$PLIST"
  echo "✓ Sofos ya no arranca solo. Tus accesos siguen en $DATA"
  exit 0
fi
PACKAGE="${1:-}"
[ -z "$PACKAGE" ] || [ -f "$PACKAGE" ] || { echo "No encuentro $PACKAGE"; exit 1; }

# macOS no deja que lo que arranca solo lea estas carpetas.
case "$ROOT/" in
  "$HOME/Documents/"*|"$HOME/Desktop/"*|"$HOME/Downloads/"*)
    echo "Mueve la carpeta de Sofos fuera de Documentos, Escritorio o Descargas (p. ej. a $HOME/sofos):"
    echo "macOS bloquea esas carpetas a los programas que arrancan solos."
    exit 1 ;;
esac

echo "→ Instalando Sofos"
if [ ! -x "$ROOT/.venv/bin/python" ]; then
  PY=""
  for p in python3.14 python3.13 python3.12 python3.11 python3 \
           /opt/homebrew/bin/python3 /usr/local/bin/python3; do
    if command -v "$p" >/dev/null && "$p" -c 'import sys; sys.exit(sys.version_info < (3, 11))' 2>/dev/null; then
      PY="$p"; break
    fi
  done
  [ -n "$PY" ] || { echo "Falta Python 3.11 o más nuevo: https://www.python.org/downloads/"; exit 1; }
  "$PY" -m venv "$ROOT/.venv"
fi
"$ROOT/.venv/bin/python" -m pip install -q --disable-pip-version-check -e "$ROOT"

mkdir -p "$DATA/android" "$AGENTS"
if [ -n "$PACKAGE" ]; then
  echo "→ Recuperando accesos"
  TMP="$(mktemp -d)"
  trap 'rm -rf "$TMP"' EXIT
  tar -xzf "$PACKAGE" -C "$TMP"
  [ -s "$TMP/remote-token" ] || { echo "El paquete no trae el token."; exit 1; }
  for f in remote-token android/sofos.keystore android/sofos.apk; do
    [ -f "$TMP/$f" ] || continue
    if [ -f "$DATA/$f" ] && ! cmp -s "$TMP/$f" "$DATA/$f"; then
      mv "$DATA/$f" "$DATA/$f.anterior-$(date +%Y%m%d-%H%M%S)"  # lo que había aquí no se pierde
    fi
    cp "$TMP/$f" "$DATA/$f"
    chmod 600 "$DATA/$f"
  done
fi

echo "→ Arranque automático"
stop_agent
if lsof -nP -iTCP:"$PORT" -sTCP:LISTEN >/dev/null 2>&1; then
  echo "Ya hay algo usando el puerto $PORT (¿otro Sofos abierto?). Ciérralo y vuelve a correr esto."
  exit 1
fi
LOG="$DATA/sofos.log"
: > "$LOG"
ROOT="$ROOT" DATA="$DATA" PORT="$PORT" LABEL="$LABEL" LOG="$LOG" PLIST="$PLIST" \
SOFOS_DOWNLOADS_DIR="${SOFOS_DOWNLOADS_DIR:-$ROOT/descargas}" "$ROOT/.venv/bin/python" - <<'PYEOF'
import os, plistlib
e = os.environ
with open(e["PLIST"], "wb") as f:
    plistlib.dump({
        "Label": e["LABEL"],
        # caffeinate: la Mac no se duerme mientras Sofos esté abierto (enchufada a la corriente).
        "ProgramArguments": ["/usr/bin/caffeinate", "-is", f"{e['ROOT']}/.venv/bin/sofos",
                             "--red", "--sin-navegador"],
        "WorkingDirectory": e["ROOT"],
        "EnvironmentVariables": {
            "SOFOS_DATA_DIR": e["DATA"], "SOFOS_PORT": e["PORT"],
            "SOFOS_DOWNLOADS_DIR": e["SOFOS_DOWNLOADS_DIR"],
            "PATH": "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin",
        },
        "RunAtLoad": True,
        "KeepAlive": True,
        "ThrottleInterval": 10,
        "StandardErrorPath": e["LOG"],
    }, f)
PYEOF
launchctl bootstrap "$DOMAIN" "$PLIST"

for _ in $(seq 1 60); do
  if curl -sf "http://127.0.0.1:$PORT/api/remote" | grep -q '"enabled":true'; then
    echo "✓ Sofos está corriendo y arrancará solo al iniciar sesión: http://127.0.0.1:$PORT"
    [ -z "$PACKAGE" ] || echo "  Ya puedes borrar $PACKAGE (da acceso a Sofos)."
    exit 0
  fi
  sleep 0.5
done
echo "Sofos no respondió. Últimas líneas de $LOG:"
tail -20 "$LOG"
exit 1
