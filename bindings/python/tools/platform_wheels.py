# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The wheels of molap per platform: the pure wheel built by setuptools, with the shared libmolap of a platform added
beside the package's modules (where molap/_lib.py looks first) and tagged for that platform (py3-none-<platform>:
ctypes, no extension module, so any Python 3 of the platform).

    python3 tools/platform_wheels.py <pure wheel> <output folder> <platform>=<library> ...

<platform> is darwin-arm64, linux-x86_64, linux-aarch64 or windows-x86_64 (as the archives of libmolap of the R
package), <library> the shared library Kotlin/Native linked for it (libmolap.dylib, libmolap.so, molap.dll). Run by
./gradlew :molap-python:platformWheels -PnativeEnabled=true. The tags:
  - macOS: macosx_12_0_arm64, the oldest macOS Kotlin/Native targets (minVersion.macos of its konan.properties);
  - Linux: manylinux_2_<n>_<arch>, n the newest version of glibc whose symbols the library uses, 17 at least (2.14 on
    x86_64 and 2.17 on aarch64 today: Kotlin/Native links against old glibcs and links libstdc++ statically); a library
    that needs libstdc++.so (not allowed by manylinux) or libcrypt.so.1 (no longer installed by recent distributions;
    molap-api links with --as-needed to leave it out) is refused;
  - Windows: win_amd64 (libstdc++, libgcc and winpthread linked statically by Kotlin/Native).
Only the standard library: the build needs no package of PyPI for this step.
"""
from __future__ import annotations

import base64
import hashlib
import re
import sys
import zipfile
from pathlib import Path

LIBRARY_NAMES = {"darwin-arm64": "libmolap.dylib", "linux-x86_64": "libmolap.so", "linux-aarch64": "libmolap.so",
                 "windows-x86_64": "molap.dll"}


def tag_of(platform: str, library: bytes) -> str:
    if platform == "darwin-arm64":
        return "macosx_12_0_arm64"
    if platform == "windows-x86_64":
        return "win_amd64"
    if platform.startswith("linux-"):
        for needed in (b"libstdc++.so", b"libcrypt.so"):
            if needed in library:
                sys.exit(f"{platform}: the library needs {needed.decode()}, which the wheel cannot count on")
        versions = [int(m) for m in re.findall(rb"GLIBC_2\.(\d+)", library)]
        if not versions:
            sys.exit(f"{platform}: no version of glibc found in the library")
        # at least 2_17 (manylinux2014): older tags are not understood by every pip, and no glibc older is in use
        return f"manylinux_2_{max(17, *versions)}_{platform.removeprefix('linux-')}"
    sys.exit(f"unknown platform {platform}: one of {', '.join(LIBRARY_NAMES)}")


def record_line(name: str, data: bytes) -> str:
    digest = base64.urlsafe_b64encode(hashlib.sha256(data).digest()).rstrip(b"=").decode()
    return f"{name},sha256={digest},{len(data)}"


def platform_wheel(pure: Path, out: Path, platform: str, library: Path) -> Path:
    # molap-<version>-py3-none-any.whl
    distribution, version, *_ = pure.name.removesuffix(".whl").split("-")
    data = library.read_bytes()
    tag = f"py3-none-{tag_of(platform, data)}"
    target = out / f"{distribution}-{version}-{tag}.whl"
    with zipfile.ZipFile(pure) as source:
        names = source.namelist()
        dist_info = next(n.split("/")[0] for n in names if n.endswith(".dist-info/WHEEL"))
        package = next(n.split("/")[0] for n in names if n.endswith("/_lib.py"))
        records = []
        with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as wheel:
            def add(name: str, content: bytes) -> None:
                info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                # executable for the library, readable for the others
                info.external_attr = (0o755 if name.endswith(LIBRARY_NAMES[platform]) else 0o644) << 16
                wheel.writestr(info, content)
                records.append(record_line(name, content))

            for name in names:
                if name == f"{dist_info}/RECORD" or name.endswith("/"):
                    continue
                content = source.read(name)
                if name == f"{dist_info}/WHEEL":
                    # headers only: a blank line would end them (and hide those added after it)
                    lines = [line for line in content.decode().splitlines()
                             if line.strip() and not line.startswith(("Tag:", "Root-Is-Purelib:"))]
                    lines += ["Root-Is-Purelib: false", f"Tag: {tag}"]
                    content = ("\n".join(lines) + "\n").encode()
                add(name, content)
            add(f"{package}/{LIBRARY_NAMES[platform]}", data)
            records.append(f"{dist_info}/RECORD,,")
            info = zipfile.ZipInfo(f"{dist_info}/RECORD", date_time=(2026, 1, 1, 0, 0, 0))
            info.external_attr = 0o644 << 16
            wheel.writestr(info, "\n".join(records) + "\n", zipfile.ZIP_DEFLATED)
    return target


def main(argv: list[str]) -> None:
    if len(argv) < 3:
        sys.exit(__doc__)
    pure, out = Path(argv[0]), Path(argv[1])
    if not pure.name.endswith("-py3-none-any.whl"):
        sys.exit(f"{pure.name} is not a pure wheel (py3-none-any)")
    out.mkdir(parents=True, exist_ok=True)
    for argument in argv[2:]:
        platform, _, library = argument.partition("=")
        if platform not in LIBRARY_NAMES:
            sys.exit(f"unknown platform {platform}: one of {', '.join(LIBRARY_NAMES)}")
        print(platform_wheel(pure, out, platform, Path(library)).name)


if __name__ == "__main__":
    main(sys.argv[1:])
