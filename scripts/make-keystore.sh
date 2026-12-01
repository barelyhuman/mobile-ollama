#!/usr/bin/env bash
# Creates the private keystore used to sign releases. Run once; back the file up and never commit it.
# Losing it means everyone must uninstall before they can install a build signed with a new key.
set -euo pipefail

out="${1:-$HOME/.kamal/kamal.jks}"
alias_name="${KAMAL_KEY_ALIAS:-kamal}"

if [ -e "$out" ]; then echo "$out already exists; refusing to overwrite it." >&2; exit 1; fi
mkdir -p "$(dirname "$out")"

if [ -z "${KAMAL_STORE_PASSWORD:-}" ]; then
  read -r -s -p "Choose a keystore password (min 6 chars): " KAMAL_STORE_PASSWORD; echo
fi

keytool -genkeypair -v -keystore "$out" -alias "$alias_name" -keyalg RSA -keysize 4096 -validity 9125 \
  -storepass "$KAMAL_STORE_PASSWORD" -keypass "$KAMAL_STORE_PASSWORD" \
  -dname "CN=Kamal, O=barelyhuman"
chmod 600 "$out"

cat <<MSG

Created $out
Add to ~/.gradle/gradle.properties (local builds):
  KAMAL_STORE_FILE=$out
  KAMAL_STORE_PASSWORD=<the password>
  KAMAL_KEY_ALIAS=$alias_name

For CI, store the keystore as a secret:  base64 < "$out" | gh secret set KAMAL_KEYSTORE_BASE64
and the password as:                      gh secret set KAMAL_STORE_PASSWORD
MSG
