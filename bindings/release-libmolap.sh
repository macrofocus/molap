#!/bin/sh
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Builds the archives of libmolap of every platform and the XCFramework of macOS (Gradle, from macOS: Kotlin/Native
# cross-compiles to Linux and Windows), and pins them in the bindings that download them: the SHA-256 sums into
# r/tools/libmolap.sha256, rust/molap-sys/libmolap.sha256, elixir/libmolap.sha256 and dart/hook/libmolap.sha256, the
# URL and checksum of the XCFramework into swift/Package.swift; and copies the notices into them (notices.sh). Upload the files of api/build/libmolap yourself
# to https://www.molap.org/installers/libmolap/<version>/ before publishing a binding: an archive changed after that
# no longer matches its sum.
#   bindings/release-libmolap.sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
"$here/notices.sh"
root=$(cd "$here/.." && pwd)
(cd "$root" && ./gradlew :molap-api:libmolapArchives -PnativeEnabled=true)
out="$root/api/build/libmolap"
sums="$out/libmolap.sha256"
for target in r/tools rust/molap-sys elixir dart/hook; do
  cp "$sums" "$here/$target/libmolap.sha256"
done
version=$(sed -n 's/^[0-9a-f]*  libmolap-\(.*\)-darwin-arm64\.tar\.gz$/\1/p' "$sums")
checksum=$(sed -n 's/^\([0-9a-f]*\)  libmolap-.*-macos\.xcframework\.zip$/\1/p' "$sums")
perl -pi -e "s|^(let libmolapVersion = \")[^\"]*(\")|\${1}$version\${2}|; s|^(let libmolapChecksum = \")[^\"]*(\")|\${1}$checksum\${2}|" \
  "$here/swift/Package.swift"
echo "The bindings now pin libmolap $version:"
cat "$sums"
echo
echo "Upload these to https://www.molap.org/installers/libmolap/$version/:"
ls -l "$out"/libmolap-"$version"-*
