#!/bin/bash
# Build di rilascio dell'app RSSIntel: ridotta con R8, allineata e firmata.
#   ./compila.sh        ->  dist/RSSIntel-Android-<versione>.apk
#
# Chiave di firma e indirizzo del server stanno FUORI dal repository, in ~/.config/rssintel-android/
# (o nella cartella indicata da RSSINTEL_ANDROID_CONF), leggibili solo dal proprietario:
#   rssintel.keystore   alias «rssintel»
#   ambiente            RSSINTEL_KS_PASS=...   e, se si vuole, RSSINTEL_SERVER=https://...
# La chiave va conservata: senza, gli aggiornamenti non si installano sopra l'app gia' presente.
# Per crearla la prima volta: ./compila.sh --chiave
set -euo pipefail
cd "$(dirname "$0")"
[ -f ~/Android/env.sh ] && . ~/Android/env.sh
: "${ANDROID_HOME:?imposta ANDROID_HOME con la cartella di Android SDK}"
CONF=${RSSINTEL_ANDROID_CONF:-~/.config/rssintel-android}

if [ "${1:-}" = --chiave ]; then
  [ -e "$CONF/rssintel.keystore" ] && { echo "la chiave c'e' gia' in $CONF: non la tocco"; exit 1; }
  umask 077; mkdir -p "$CONF"
  PASS=$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9')
  RSSINTEL_KS_PASS=$PASS keytool -genkeypair -keystore "$CONF/rssintel.keystore" -storetype PKCS12 -alias rssintel \
    -keyalg RSA -keysize 4096 -validity 20000 -dname "CN=RSSIntel per Android" -storepass:env RSSINTEL_KS_PASS >/dev/null 2>&1
  echo "RSSINTEL_KS_PASS=$PASS" >> "$CONF/ambiente"
  echo "chiave creata in $CONF: fanne una copia al sicuro"
  exit 0
fi

[ -f "$CONF/rssintel.keystore" ] && [ -f "$CONF/ambiente" ] || { echo "manca la chiave di firma in $CONF (./compila.sh --chiave)"; exit 1; }
set -a; . "$CONF/ambiente"; set +a
VER=$(grep -o 'versionName = "[^"]*"' app/build.gradle.kts | cut -d'"' -f2)
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
APK=dist/RSSIntel-Android-$VER.apk
# senza daemon: niente da fermare dopo, e niente «--stop» che fermerebbe anche le build di altri progetti
./gradlew --no-daemon -q testDebugUnitTest assembleRelease
mkdir -p dist
"$BT/zipalign" -f -P 16 4 app/build/outputs/apk/release/app-release-unsigned.apk dist/allineato.apk
"$BT/apksigner" sign --ks "$CONF/rssintel.keystore" --ks-key-alias rssintel --ks-pass env:RSSINTEL_KS_PASS --out "$APK" dist/allineato.apk
rm -f dist/allineato.apk "$APK.idsig"
"$BT/apksigner" verify "$APK" && echo "firmato: $APK"
sha256sum "$APK"
