#!/bin/sh
# Signs the bundle for Google Play in GitHub's workflows: tools/sign-bundle.sh <unsigned aab> <signed aab>
# With the upload key, which is not the key of the app: that one Google has too, and it signs what people install.
# The key comes from the secrets of the environment "release", in PLAY_UPLOAD_KEYSTORE_BASE64 and PLAY_UPLOAD_PASSWORD.
set -eu
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
(umask 077; printf '%s' "$PLAY_UPLOAD_KEYSTORE_BASE64" | base64 -d > "$work/upload.jks")
jarsigner -keystore "$work/upload.jks" -storepass:env PLAY_UPLOAD_PASSWORD -sigalg SHA256withRSA -digestalg SHA-256 \
  -signedjar "$2" "$1" upload > /dev/null
jarsigner -verify "$2" | grep "jar verified"
