#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0
#
# Changes the version of MOLAP in every place it is written: gradle.properties, the README, the developer guide, the
# bindings and the lock files of their benchmarks. Not the C library the bindings pin (bindings/release-libmolap.sh)
# nor the release notes.
#   ./bump-version.sh <YYYY.minor.patch>
set -euo pipefail
cd "$(dirname "$0")"
new=${1:?Usage: ./bump-version.sh <YYYY.minor.patch>}
[[ "$new" =~ ^[0-9]{4}\.[0-9]+\.[0-9]+$ ]] || { echo "Not a version: $new" >&2; exit 2; }
old=$(sed -n 's/^molapVersion=//p' gradle.properties)
[ "$new" != "$old" ] || { echo "Already $old"; exit 0; }
re=${old//./\\.}
replace() { # <perl substitution> <file>...: each file must change
  local expression=$1; shift
  for file in "$@"; do
    before=$(cksum < "$file")
    perl -pi -e "$expression" "$file"
    [ "$before" != "$(cksum < "$file")" ] || { echo "$file does not name $old" >&2; exit 1; }
    echo "  $file"
  done
}
echo "MOLAP $old -> $new"
replace "s/^molapVersion=$re\$/molapVersion=$new/" gradle.properties
replace "s/(org\.molap:molap[\w-]*:)$re\b/\${1}$new/" README.md
replace "s/^:molap-version: $re\$/:molap-version: $new/" "src/docs/asciidoc/MOLAP Developer Guide.adoc"
replace "s/\b$re\b/$new/" bindings/python/pyproject.toml bindings/python/src/molap/__init__.py bindings/r/DESCRIPTION \
  bindings/rust/Cargo.toml bindings/rust/molap-sys/Cargo.toml bindings/dart/pubspec.yaml bindings/elixir/mix.exs \
  bindings/csharp/src/Molap/Molap.csproj benchmark/languages/rust/Cargo.lock benchmark/languages/dart/pubspec.lock
