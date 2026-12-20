#!/usr/bin/env bash
set -euo pipefail

checker=.github/scripts/check-signing-certificate.sh
signature=$(mktemp)
output=$(mktemp)
trap 'rm -f "$signature" "$output"' EXIT

digest=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
export ANDROID_SIGNING_CERT_SHA256="01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF"

for prefix in 'Signer #1' 'V2 Signer:' 'V3.0 Signer:'; do
  printf '%s certificate SHA-256 digest: %s\n' "$prefix" "$digest" > "$signature"
  bash "$checker" "$signature"
done

expect_failure() {
  local message=$1
  if bash "$checker" "$signature" > "$output" 2>&1; then
    echo "Expected fingerprint check to fail: $message" >&2
    exit 1
  fi
  if ! grep -Fq "$message" "$output"; then
    cat "$output" >&2
    echo "Missing expected error: $message" >&2
    exit 1
  fi
}

echo 'No certificate digest' > "$signature"
expect_failure 'Could not find a SHA-256 certificate fingerprint'
echo 'V2 Signer: certificate SHA-256 digest: invalid' > "$signature"
expect_failure 'Could not extract a valid SHA-256 certificate fingerprint'
printf 'Signer #1 certificate SHA-256 digest: %064d\n' 0 > "$signature"
expect_failure 'does not match ANDROID_SIGNING_CERT_SHA256'
printf 'Signer #1 certificate SHA-256 digest: %s\nV2 Signer: certificate SHA-256 digest: %064d\n' "$digest" 0 > "$signature"
expect_failure 'does not match ANDROID_SIGNING_CERT_SHA256'
ANDROID_SIGNING_CERT_SHA256=invalid
expect_failure 'ANDROID_SIGNING_CERT_SHA256 must be a SHA-256 fingerprint'

echo 'Certificate fingerprint regression tests passed.'
