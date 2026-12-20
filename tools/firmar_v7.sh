#!/usr/bin/env bash
# V7 · Firma con ROTACIÓN DE CLAVE (APK Signature Scheme v3).
# La clave V6 quedó expuesta (estaba dentro del código), así que V7 firma con una clave nueva y un "linaje" que dice:
#   "la clave nueva reemplaza a la vieja". Android 9+ instala V7 ENCIMA de V6.6 (conserva la memoria) y, desde ese
#   momento, rechaza cualquier actualización firmada solo con la clave vieja (rollback = false en el linaje).
# Ninguna contraseña va en este archivo: se leen de variables de entorno.
#   SV_OLD_KS, SV_OLD_ALIAS, SV_OLD_PASS   clave V6 (solo hace falta mientras existan instalaciones de V6)
#   SV_NEW_KS, SV_NEW_ALIAS, SV_NEW_PASS   clave V7 (privada)
#   SV_LINEAGE                             archivo de linaje V6 → V7
# Uso: tools/firmar_v7.sh entrada.apk salida.apk
set -euo pipefail
AS="${APKSIGNER:-apksigner}"
"$AS" sign --in "$1" --out "$2" \
  --ks "$SV_OLD_KS" --ks-key-alias "$SV_OLD_ALIAS" --ks-pass env:SV_OLD_PASS --key-pass env:SV_OLD_PASS \
  --next-signer --ks "$SV_NEW_KS" --ks-key-alias "$SV_NEW_ALIAS" --ks-pass env:SV_NEW_PASS --key-pass env:SV_NEW_PASS \
  --lineage "$SV_LINEAGE" --rotation-min-sdk-version 28
"$AS" verify -v --print-certs "$2" | grep -E "Verified using|Signer|DN" || true
