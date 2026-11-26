#!/usr/bin/env bash
# Creates the signing key for Home Kiosk releases ONCE and stores it as GitHub Actions secrets.
# Every release must be signed with this same key, or the tablet refuses to install it as an update,
# so also keep the .jks file and passwords somewhere safe (password manager).
#
#   scripts/create-release-key.sh            (needs keytool from a JDK, and the gh CLI logged in)
set -euo pipefail
KEYSTORE="${1:-homekiosk-release.jks}"
ALIAS=homekiosk
[[ -e "$KEYSTORE" ]] && { echo "$KEYSTORE already exists; refusing to overwrite your release key"; exit 1; }
PASSWORD="$(openssl rand -base64 24 | tr -d '/+=')"

keytool -genkeypair -v -keystore "$KEYSTORE" -alias "$ALIAS" -keyalg RSA -keysize 4096 -validity 36500 \
  -storepass "$PASSWORD" -keypass "$PASSWORD" -dname "CN=HomeKiosk"

if command -v gh >/dev/null; then
  base64 -w0 "$KEYSTORE" | gh secret set HOMEKIOSK_KEYSTORE_BASE64
  printf '%s' "$PASSWORD" | gh secret set HOMEKIOSK_KEYSTORE_PASSWORD
  printf '%s' "$PASSWORD" | gh secret set HOMEKIOSK_KEY_PASSWORD
  printf '%s' "$ALIAS" | gh secret set HOMEKIOSK_KEY_ALIAS
  echo "Secrets stored in GitHub."
else
  echo "gh CLI not found: add these repository secrets by hand (Settings → Secrets and variables → Actions):"
  echo "  HOMEKIOSK_KEYSTORE_BASE64 = output of: base64 -w0 $KEYSTORE"
  echo "  HOMEKIOSK_KEYSTORE_PASSWORD = HOMEKIOSK_KEY_PASSWORD = $PASSWORD"
  echo "  HOMEKIOSK_KEY_ALIAS = $ALIAS"
fi
echo
echo "Keep $KEYSTORE and its password safe and out of git. Password: $PASSWORD"
