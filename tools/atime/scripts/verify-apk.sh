#!/bin/sh
# Copyright (c) 2026 Feng-chill
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
set -eu
export LC_ALL=C
if [ "$#" -ne 1 ]; then
    echo "Usage: $0 path/to/atime.apk" >&2
    exit 2
fi
apk=$1
case $apk in -*) apk="./$apk" ;; esac
for tool in apksigner aapt; do
    command -v "$tool" >/dev/null || { echo "Missing $tool (Android SDK Build Tools)" >&2; exit 2; }
done
expected=291b84242b35644ed06d08fd43c3e3289636b593648c08a7228add0d5bd6f5b6
certs=$(apksigner verify --print-certs "$apk")
fingerprint=$(printf '%s\n' "$certs" | sed -n 's/^Signer #[0-9]* certificate SHA-256 digest: //p')
[ "$fingerprint" = "$expected" ] || { echo 'Unexpected signing certificate' >&2; exit 1; }
info=$(aapt dump badging "$apk")
package=$(printf '%s\n' "$info" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
[ "$package" = dev.feng.atime ] || { echo 'Unexpected package name' >&2; exit 1; }
printf 'Verified %s\nSHA-256 (signing certificate) %s\n' "$package" "$fingerprint"
