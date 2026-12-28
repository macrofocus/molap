#!/bin/sh
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Prepares the package for CRAN: the help pages and NAMESPACE from the roxygen comments, the source tarball, and
# R CMD check --as-cran on it. The tarball (molap_<version>.tar.gz, in bindings) is what is submitted at
# https://cran.r-project.org/submit.html, with cran-comments.md as the comments.
#   bindings/r/tools/cran.sh            libmolap from MOLAP_LIB, else the static one built in the repository
#                                             (bindings/release-libmolap.sh), else the download (see configure)
#   bindings/r/tools/cran.sh --download libmolap downloaded as on CRAN's machines (MOLAP_LIB and the repository
#                                             ignored: tools/libmolap.sha256 must name archives that are online)
set -eu
here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"
# the libmolap pinned is that of the package's version (after bump-version.sh, bindings/release-libmolap.sh pins it again)
version=$(sed -n 's/^Version: //p' DESCRIPTION)
pinned=$(sed -n 's/^[0-9a-f]*  libmolap-\(.*\)-darwin-arm64\.tar\.gz$/\1/p' tools/libmolap.sha256)
if [ "$version" != "$pinned" ]; then
  echo "The package is $version but tools/libmolap.sha256 pins libmolap $pinned: run bindings/release-libmolap.sh" >&2
  exit 1
fi
Rscript -e 'roxygen2::roxygenise()'
cd ..
rm -f molap_*.tar.gz
R CMD build r
tarball=$(ls molap_*.tar.gz)
if [ "${1:-}" = "--download" ]; then
  # the repository out of reach: the package is checked from a copy of the tarball elsewhere
  dir=$(mktemp -d)
  cp "$tarball" "$dir/"
  cd "$dir"
  unset MOLAP_LIB MOLAP_INCLUDE
elif [ -z "${MOLAP_LIB:-}" ]; then
  # R CMD check installs from the tarball, unpacked elsewhere, where configure cannot see the repository: its static
  # library given by path
  for target in macosArm64 linuxX64 linuxArm64; do
    candidate="$here/../../api/build/bin/$target/releaseStatic/libmolap.a"
    if [ -f "$candidate" ]; then
      export MOLAP_LIB="$candidate" MOLAP_INCLUDE="$here/../../api/include"
      break
    fi
  done
fi
R CMD check --as-cran "$tarball"
echo "Checked $(pwd)/$tarball"
