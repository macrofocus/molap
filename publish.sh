#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0
#
# Publishes a release of MOLAP, every module, in the version of gradle.properties.
#
#   ./publish.sh macrofocus   to maven.macrofocus.com (reposilite.user, reposilite.password)
#   ./publish.sh central      to Maven Central: one deployment, to check and publish by hand on
#                             https://central.sonatype.com/publishing/deployments (mavenCentralUsername,
#                             mavenCentralPassword, the key signing.gnupg.*)
#   ./publish.sh all          both, Maven Central last
#
# Run on a Mac with Apple silicon, so that every target is in the release: Kotlin/Native builds the Linux, Windows,
# macOS and iOS klibs only there, and Maven Central never takes a version twice (no target added later). Run the tests
# first (CONTRIBUTING.md): this script does not.
set -euo pipefail
cd "$(dirname "$0")"

case "${1:-}" in
  macrofocus) tasks=(publishAllPublicationsToMacrofocusRepository) ;;
  central) tasks=(publishToMavenCentral) ;;
  all) tasks=(publishAllPublicationsToMacrofocusRepository publishToMavenCentral) ;;
  *) echo "usage: $0 macrofocus|central|all" >&2; exit 2 ;;
esac
if [ "$(uname -s)/$(uname -m)" != "Darwin/arm64" ]; then
  echo "Run on a Mac with Apple silicon: the native targets of MOLAP are built there only" >&2
  exit 1
fi
version=$(sed -n 's/^molapVersion=//p' gradle.properties)
case "$version" in ""|*-SNAPSHOT) echo "Not a release: $version" >&2; exit 1 ;; esac
echo "MOLAP $version: ${tasks[*]}"
for task in "${tasks[@]}"; do
  ./gradlew -PnativeEnabled=true -PiosEnabled=true --no-configuration-cache "$task"
done
