#!/bin/sh
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Copies the licence and the notices of MOLAP, and the notices of the libraries compiled into libmolap, into the bindings,
# whose packages can only hold files of their own folder: change LICENSE, NOTICE, THIRD-PARTY-NOTICES.txt or
# api/THIRD-PARTY-NOTICES-LIBRARIES.txt, never the copies. Run by release-libmolap.sh. The NuGet package takes
# the original notices, and Swift has them in its XCFramework. R names the licence in DESCRIPTION, and CRAN wants no copy.
#   bindings/notices.sh           copies them
#   bindings/notices.sh --check   fails if a copy differs
set -eu
here=$(cd "$(dirname "$0")" && pwd)
status=0
for target in python rust rust/molap-sys elixir dart csharp; do
  if [ "${1:-}" = "--check" ]; then
    cmp -s "$here/../LICENSE" "$here/$target/LICENSE" || { echo "$here/$target/LICENSE is not up to date: run bindings/notices.sh" >&2; status=1; }
  else
    cp "$here/../LICENSE" "$here/$target/LICENSE"
  fi
done
for target in python r/inst rust rust/molap-sys elixir dart; do
  for file in "$here/../NOTICE" "$here/../THIRD-PARTY-NOTICES.txt" "$here/../api/THIRD-PARTY-NOTICES-LIBRARIES.txt"; do
    copy="$here/$target/$(basename "$file")"
    if [ "${1:-}" = "--check" ]; then
      cmp -s "$file" "$copy" || { echo "$copy is not up to date: run bindings/notices.sh" >&2; status=1; }
    else
      mkdir -p "$here/$target"
      cp "$file" "$copy"
    fi
  done
done
exit $status
