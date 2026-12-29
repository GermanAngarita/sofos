#!/bin/bash
# Reúne los accesos de Sofos de esta Mac para pasarlos a otra: el token del modo red, la clave
# con que se firma la APK y la APK. Así la app ya instalada en el celular sigue sirviendo.
# El paquete da acceso a Sofos: pásalo por AirDrop y bórralo después. No lo subas a git.
set -euo pipefail
umask 077
DATA="${SOFOS_DATA_DIR:-$HOME/.sofos}"
OUT="$DATA/sofos-accesos.tar.gz"
[ -s "$DATA/remote-token" ] || { echo "Aquí no hay token todavía ($DATA/remote-token)."; exit 1; }
FILES=(remote-token)
for f in android/sofos.keystore android/sofos.apk; do
  [ -f "$DATA/$f" ] && FILES+=("$f")
done
rm -f "$OUT"
COPYFILE_DISABLE=1 tar -czf "$OUT" -C "$DATA" "${FILES[@]}"
echo "✓ Paquete listo: $OUT"
printf '    %s\n' "${FILES[@]}"
[ "${1:-}" = "--no-abrir" ] || open -R "$OUT"
