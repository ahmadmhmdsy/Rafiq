#!/usr/bin/env bash
# Signs the release app and writes dist/: the APK, SHA256SUMS.txt and notes.md.
# Uses the permanent key when all three signing values are set. With none of them, a version
# before 1.0 gets a one-time key that is thrown away afterwards.
set -euo pipefail

unsigned="$1"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
keystore="$work/key.jks"
notes_options=()

if [ -n "${KEYSTORE_BASE64:-}" ] && [ -n "${STORE_PASSWORD:-}" ] && [ -n "${KEY_PASSWORD:-}" ]; then
  printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$keystore"
elif [ -n "${KEYSTORE_BASE64:-}${STORE_PASSWORD:-}${KEY_PASSWORD:-}" ]; then
  echo "Set all three signing secrets, or none of them." >&2
  exit 1
else
  case "$VERSION" in
    0.*) ;;
    *) echo "Version $VERSION needs the permanent signing key." >&2; exit 1 ;;
  esac
  echo "No signing secrets: using a one-time key."
  STORE_PASSWORD="$(openssl rand -hex 24)"
  KEY_PASSWORD="$STORE_PASSWORD"
  export STORE_PASSWORD KEY_PASSWORD
  keytool -genkeypair -keystore "$keystore" -storetype PKCS12 -alias upload -keyalg RSA -keysize 4096 \
    -validity 3650 -dname "CN=RafiqSham preview (temporary key)" -storepass:env STORE_PASSWORD
  notes_options+=(--temporary-key)
fi

tools="$ANDROID_HOME/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)"
mkdir -p dist
apk="dist/rafiqsham-$VERSION.apk"
"$tools/zipalign" -f -P 16 4 "$unsigned" "$apk"
"$tools/apksigner" sign --ks "$keystore" --ks-key-alias upload \
  --ks-pass env:STORE_PASSWORD --key-pass env:KEY_PASSWORD "$apk"
rm -f "$apk.idsig"
"$tools/zipalign" -c -P 16 4 "$apk"
cert="$("$tools/apksigner" verify --print-certs "$apk" | sed -n 's/.*certificate SHA-256 digest: //p' | head -1)"
[ -n "$cert" ] || { echo "The signed app has no readable certificate." >&2; exit 1; }

(cd dist && sha256sum "rafiqsham-$VERSION.apk" > SHA256SUMS.txt)
python3 scripts/release.py notes "v$VERSION" --apk "$apk" --cert "$cert" "${notes_options[@]}" > dist/notes.md
cat dist/notes.md
