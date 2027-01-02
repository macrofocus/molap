#!/bin/sh
# Copyright (c) 2027 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Builds the packages of Python (PyPI: a wheel per platform and the source distribution) and .NET (NuGet) as they are
# published, into api/build/registry/<version>/{pypi,nuget}, with the shared libmolap of every platform built here (Gradle,
# from macOS). Needs uv and the .NET SDK. Those of 2027.1.0 have a library with corrections made after the archives of
# libmolap 2027.1.0 on www.molap.org, which are never replaced (RELEASE_NOTES.md, 2027.1.1).
#   bindings/registry-packages.sh
# Nothing is published: uvx twine upload <out>/pypi/*, dotnet nuget push <out>/nuget/*.nupkg (a version can never be replaced there).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/.." && pwd)
version=$(sed -n 's/^version = "\(.*\)"$/\1/p' "$here/python/pyproject.toml")
grep -q "^molapVersion=$version$" "$root/gradle.properties" || { echo "pyproject.toml is not at the version of MOLAP"; exit 1; }
grep -q "<Version>$version</Version>" "$here/csharp/src/Molap/Molap.csproj" || { echo "Molap.csproj is not at $version"; exit 1; }

out="$root/api/build/registry/$version"
work="$root/api/build/registry/work"
rm -rf "$out" "$work"
mkdir -p "$out/pypi" "$out/nuget" "$work/native"

(cd "$root" && ./gradlew -q :molap-api:linkReleaseSharedMacosArm64 :molap-api:linkReleaseSharedLinuxX64 \
  :molap-api:linkReleaseSharedLinuxArm64 :molap-api:linkReleaseSharedMingwX64 -PnativeEnabled=true)

# The shared library of a platform, in the folder of its Kotlin/Native target
library() {
  mkdir -p "$work/native/$1/releaseShared"
  cp "$root/api/build/bin/$1/releaseShared/$2" "$work/native/$1/releaseShared/$2"
}
library macosArm64 libmolap.dylib
library linuxX64 libmolap.so
library linuxArm64 libmolap.so
library mingwX64 molap.dll

"$here/notices.sh"
uv build --quiet --out-dir "$work/pure" "$here/python"
python3 "$here/python/tools/platform_wheels.py" "$work/pure/molap-$version-py3-none-any.whl" "$out/pypi" \
  "darwin-arm64=$work/native/macosArm64/releaseShared/libmolap.dylib" \
  "linux-x86_64=$work/native/linuxX64/releaseShared/libmolap.so" \
  "linux-aarch64=$work/native/linuxArm64/releaseShared/libmolap.so" \
  "windows-x86_64=$work/native/mingwX64/releaseShared/molap.dll"
cp "$work/pure/molap-$version.tar.gz" "$out/pypi/"
uvx --quiet twine check --strict "$out"/pypi/*

dotnet pack "$here/csharp/src/Molap/Molap.csproj" -c Release -o "$out/nuget" -p:MolapNativeDir="$work/native" --nologo -v quiet
rm -rf "$work"
(cd "$out" && shasum -a 256 pypi/* nuget/*)
