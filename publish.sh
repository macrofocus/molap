#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0
#
# Publishes a release of MOLAP, every module, in the version of gradle.properties, to maven.macrofocus.com, with
# reposilite.user and reposilite.password.
#
#   ./publish.sh
#
# Run on a Mac with Apple silicon, so that every target is in the release: Kotlin/Native builds the Linux, Windows,
# macOS and iOS klibs only there, and the repository never takes a version twice (no target added later). Run the tests
# first (CONTRIBUTING.md): this script does not.
set -euo pipefail
cd "$(dirname "$0")"

if [ $# -ne 0 ]; then
  echo "usage: $0 (no argument: maven.macrofocus.com is the only repository)" >&2
  exit 2
fi
if [ "$(uname -s)/$(uname -m)" != "Darwin/arm64" ]; then
  echo "Run on a Mac with Apple silicon: the native targets of MOLAP are built there only" >&2
  exit 1
fi
version=$(sed -n 's/^molapVersion=//p' gradle.properties)
case "$version" in ""|*-SNAPSHOT) echo "Not a release: $version" >&2; exit 1 ;; esac
task=publishAllPublicationsToMacrofocusRepository
echo "MOLAP $version: $task"
./gradlew -PnativeEnabled=true -PiosEnabled=true --no-configuration-cache "$task"
