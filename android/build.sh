#!/bin/bash
# Genera la APK de Sofos para Android (sin Gradle: sólo el SDK de Android y un JDK).
# La APK lleva incorporado el token de acceso de esta Mac y su IP actual como respaldo,
# así que no hay que escribir nada en el celular. Si el celular está conectado con
# «Depuración USB», la instala directamente.
#
#   android/build.sh            # genera e instala (si hay un Android conectado)
#   android/build.sh --no-install
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
PY="$HERE/../.venv/bin/python"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
BT="$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)"
PLATFORM="$(ls -d "$SDK"/platforms/android-* 2>/dev/null | sort -V | tail -1)/android.jar"
ADB="$SDK/platform-tools/adb"
[ -x "$BT/aapt2" ] || { echo "No encuentro el SDK de Android en $SDK (instala Android Studio o define ANDROID_HOME)"; exit 1; }
[ -f "$PLATFORM" ] || { echo "Falta una plataforma de Android en $SDK/platforms"; exit 1; }

eval "$("$PY" - <<'PYEOF'
from sofos import remote
from sofos.config import PORT
import shlex
print(f"TOKEN={shlex.quote(remote.token())}")
host = f"{remote.lan_ip() or '127.0.0.1'}:{PORT}"
print(f"HOST={shlex.quote(host)}")
print(f"OUT={shlex.quote(str(remote.APK_FILE))}")
PYEOF
)"
OUTDIR="$(dirname "$OUT")"
BUILD="$OUTDIR/build"
KEYSTORE="$OUTDIR/sofos.keystore"
rm -rf "$BUILD" && mkdir -p "$BUILD"/{gen,classes,dex}

# Configuración incorporada (fuera del repositorio: lleva el token).
mkdir -p "$BUILD/gen/com/sofos/app"
cat > "$BUILD/gen/com/sofos/app/Config.java" <<JAVA
package com.sofos.app;
final class Config {
    static final String TOKEN = "$TOKEN";
    static final String HOST = "$HOST";
}
JAVA

echo "→ Recursos"
"$BT/aapt2" compile --dir "$HERE/res" -o "$BUILD/res.zip"
"$BT/aapt2" link -I "$PLATFORM" --manifest "$HERE/AndroidManifest.xml" -o "$BUILD/base.apk" \
  --java "$BUILD/gen" --min-sdk-version 29 --target-sdk-version 34 \
  --version-code "$(( $(date +%s) / 60 ))" --version-name "1.0" "$BUILD/res.zip"

echo "→ Código"
javac -nowarn --release 11 -classpath "$PLATFORM" -d "$BUILD/classes" \
  $(find "$HERE/src" "$BUILD/gen" -name '*.java')
"$BT/d8" --release --min-api 29 --lib "$PLATFORM" --output "$BUILD/dex" $(find "$BUILD/classes" -name '*.class')
(cd "$BUILD/dex" && zip -q -u "$BUILD/base.apk" classes.dex)

echo "→ Firma"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass sofos-local -keypass sofos-local -alias sofos \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Sofos" >/dev/null 2>&1
fi
"$BT/zipalign" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:sofos-local --ks-key-alias sofos \
  --out "$OUT" "$BUILD/aligned.apk"
rm -f "$OUT.idsig"
echo "✓ APK lista: $OUT"

DEVICES=""
if [ "${1:-}" != "--no-install" ] && [ -x "$ADB" ]; then
  LIST="$("$ADB" devices 2>/dev/null || true)"
  # Puede haber varios aparatos (o un emulador abierto): se instala en cada uno autorizado.
  DEVICES="$(awk '$2 == "device" {print $1}' <<<"$LIST")"
  if grep -q 'unauthorized$' <<<"$LIST"; then
    echo "⚠ Hay un Android conectado sin autorizar: acepta «Permitir depuración USB» en él y vuelve a correr android/build.sh"
  fi
fi

if [ -n "$DEVICES" ]; then
  for d in $DEVICES; do
    echo "→ Instalando en ${d}…"
    "$ADB" -s "$d" install -r "$OUT"
  done
  echo "✓ Instalada. Abre «Sofos» en el celular (con la Mac corriendo: sofos --red)."
else
  echo
  echo "Para instalarla en el celular, una de estas:"
  echo "  • Conéctalo por cable con «Depuración USB» y vuelve a correr android/build.sh"
  echo "  • Inicia Sofos con «sofos --red» y abre en el navegador del celular:"
  echo "      http://$HOST/sofos.apk?t=$TOKEN"
fi
