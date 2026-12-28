# molap-sys

The C API of [MOLAP](https://www.molap.org) (`molap.h`), declared by hand, and the linking of libmolap, its C library.
Use the safe binding of the crate `molap` instead.

The build script takes libmolap from `MOLAP_LIB_DIR` (a folder with `libmolap.a` or the shared library) or `MOLAP_LIB`,
else downloads the archive of the target pinned in `libmolap.sha256` from <https://www.molap.org/installers/libmolap/>
(or `MOLAP_DOWNLOAD_URL`) with curl, checks its SHA-256 and links the static library. Targets: macOS arm64, Linux
x86_64 and aarch64, Windows x86_64 (MinGW statically; MSVC through `molap.dll`, copied beside the programs).
`MOLAP_LINK=dylib` prefers the shared library of a folder that has both.
