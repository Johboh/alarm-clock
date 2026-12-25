#!/bin/sh
# Signs a release build in GitHub's workflows: tools/sign-apk.sh <unsigned apk> <signed apk>
# The key comes from the secrets of the environment "release", in KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS and
# KEY_PASSWORD. Only Android's own signing tool gets it. CERTIFICATE is what the app has to be signed with: another
# one could not update the installed app.
set -eu
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
tools="$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 | sort -V | tail -1)"
"$tools/zipalign" -P 16 -f 4 "$1" "$work/aligned.apk"
(umask 077; printf '%s' "$KEYSTORE_BASE64" | base64 -d > "$work/release.jks")
"$tools/apksigner" sign --ks "$work/release.jks" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD --v4-signing-enabled false \
  --out "$2" "$work/aligned.apk"
"$tools/apksigner" verify --print-certs "$2" > "$work/certificate.txt"
grep "certificate SHA-256 digest: $CERTIFICATE" "$work/certificate.txt"
