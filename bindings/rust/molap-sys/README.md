# molap-sys

The C API of [MOLAP](https://www.molap.org) (`molap.h`), declared by hand, and the linking of libmolap, its C library.
Use the safe binding of the crate [`molap`](https://crates.io/crates/molap) instead.

The build script takes libmolap from `MOLAP_LIB_DIR` (a folder with `libmolap.a` or the shared library) or `MOLAP_LIB`
(the path of the one to link), both absolute; else it downloads the archive of the target listed in `libmolap.sha256` from
<https://www.molap.org/installers/libmolap/> (or `MOLAP_DOWNLOAD_URL`) with `curl`, checks its SHA-256 and unpacks it with
`tar`. Targets: macOS arm64 and Linux x86_64 and aarch64 (glibc), linked statically; Windows x86_64, MSVC and GNU,
through `molap.dll`, which is copied beside the programs of the build. `MOLAP_LINK=dylib` prefers the shared library of a
folder that has both.

Prefer the static library on macOS and Linux: it needs nothing more. A program linked to the shared one does not start
until it is told where the library is, which cargo does not let this crate do for it:

```sh
MOLAP_LIB_DIR=/opt/molap/lib MOLAP_LINK=dylib RUSTFLAGS="-C link-arg=-Wl,-rpath,/opt/molap/lib" cargo run
```
