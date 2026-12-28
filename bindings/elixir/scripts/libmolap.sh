#!/bin/sh
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Downloads the archive of libmolap of a platform pinned in libmolap.sha256, checks its SHA-256 and unpacks it:
#   scripts/libmolap.sh <platform> <destination folder>
# <platform>: darwin-arm64, linux-x86_64 or linux-aarch64. From https://www.molap.org/installers/libmolap/<version>/,
# or MOLAP_DOWNLOAD_URL (a folder of the archives: https or file). Prints the folder of lib/ and include/.
set -eu
platform=$1
destination=$2
here=$(cd "$(dirname "$0")/.." && pwd)
line=$(grep "  libmolap-.*-$platform\.tar\.gz\$" "$here/libmolap.sha256") || {
  echo "libmolap.sha256 lists no archive for $platform" >&2; exit 1; }
sum=${line%%  *}
file=${line#*  }
version=$(echo "$file" | sed "s/^libmolap-\(.*\)-$platform\.tar\.gz\$/\1/")
root="$destination/${file%.tar.gz}"
if [ -f "$root/lib/libmolap.a" ]; then echo "$root"; exit 0; fi
base=${MOLAP_DOWNLOAD_URL:-https://www.molap.org/installers/libmolap/$version}
mkdir -p "$destination"
archive="$destination/$file"
curl --fail --silent --show-error --location --retry 3 --max-time 600 --output "$archive" "${base%/}/$file" || {
  echo "could not download ${base%/}/$file: set MOLAP_LIB to the path of libmolap instead" >&2; exit 1; }
if command -v shasum >/dev/null 2>&1; then actual=$(shasum -a 256 "$archive" | cut -d' ' -f1)
else actual=$(sha256sum "$archive" | cut -d' ' -f1); fi
if [ "$actual" != "$sum" ]; then
  rm -f "$archive"
  echo "the SHA-256 of $file is $actual, not $sum (libmolap.sha256)" >&2; exit 1
fi
tar -xzf "$archive" -C "$destination"
rm -f "$archive"
echo "$root"
