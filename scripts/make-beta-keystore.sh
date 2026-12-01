#!/usr/bin/env bash
# Creates the private keystore used to sign beta builds. Run once; back the file up and never commit it.
# Losing it means beta testers must uninstall before they can install a build signed with a new key.
set -euo pipefail

out="${1:-$HOME/.kamal/kamal-beta.jks}"
alias_name="${KAMAL_BETA_KEY_ALIAS:-kamal-beta}"

if [ -e "$out" ]; then echo "$out already exists; refusing to overwrite it." >&2; exit 1; fi
mkdir -p "$(dirname "$out")"

if [ -z "${KAMAL_BETA_STORE_PASSWORD:-}" ]; then
  read -r -s -p "Choose a keystore password (min 6 chars): " KAMAL_BETA_STORE_PASSWORD; echo
fi

keytool -genkeypair -v -keystore "$out" -alias "$alias_name" -keyalg RSA -keysize 4096 -validity 9125 \
  -storepass "$KAMAL_BETA_STORE_PASSWORD" -keypass "$KAMAL_BETA_STORE_PASSWORD" \
  -dname "CN=Kamal Beta, O=barelyhuman"
chmod 600 "$out"

cat <<MSG

Created $out
Add to ~/.gradle/gradle.properties (local builds):
  KAMAL_BETA_STORE_FILE=$out
  KAMAL_BETA_STORE_PASSWORD=<the password>
  KAMAL_BETA_KEY_ALIAS=$alias_name

For CI, store the keystore as a secret:  base64 < "$out" | gh secret set KAMAL_BETA_KEYSTORE_BASE64
and the password as:                      gh secret set KAMAL_BETA_STORE_PASSWORD
MSG
