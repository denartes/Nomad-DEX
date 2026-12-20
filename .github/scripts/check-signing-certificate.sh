#!/usr/bin/env bash
set -euo pipefail

expected=${ANDROID_SIGNING_CERT_SHA256//:/}
expected=${expected^^}
if [[ ! $expected =~ ^[0-9A-F]{64}$ ]]; then
  echo "Error: ANDROID_SIGNING_CERT_SHA256 must be a SHA-256 fingerprint." >&2
  exit 1
fi

found=false
while IFS= read -r line || [[ -n $line ]]; do
  if [[ $line =~ ^(Signer[[:space:]]+#[0-9]+|V[0-9]+(\.[0-9]+)*[[:space:]]+Signer([[:space:]]+#[0-9]+)?):?[[:space:]]+certificate[[:space:]]+SHA-256[[:space:]]+digest:[[:space:]]*(.*)$ ]]; then
    found=true
    actual=${BASH_REMATCH[4]//:/}
    actual=${actual^^}
    if [[ ! $actual =~ ^[0-9A-F]{64}$ ]]; then
      echo "Error: Could not extract a valid SHA-256 certificate fingerprint from apksigner output." >&2
      exit 1
    fi
    if [[ $actual != "$expected" ]]; then
      echo "Error: APK certificate fingerprint does not match ANDROID_SIGNING_CERT_SHA256." >&2
      exit 1
    fi
  fi
done < "$1"

if [[ $found == false ]]; then
  echo "Error: Could not find a SHA-256 certificate fingerprint in apksigner output." >&2
  exit 1
fi
