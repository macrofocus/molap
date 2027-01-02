# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The C library of MOLAP (molap.h), loaded with ctypes and its functions declared."""
from __future__ import annotations

import ctypes
import ctypes.util
import os
import sys
from pathlib import Path
from typing import Optional

def _repository_library() -> Path:
    """The shared library the repository builds for this machine (Kotlin/Native's target), relative to its root."""
    import platform

    arm = platform.machine().lower() in ("arm64", "aarch64")
    if sys.platform == "darwin":
        return Path("api/build/bin/macosArm64/releaseShared/libmolap.dylib")
    if sys.platform == "win32":
        return Path("api/build/bin/mingwX64/releaseShared/molap.dll")
    return Path(f"api/build/bin/{'linuxArm64' if arm else 'linuxX64'}/releaseShared/libmolap.so")


_DEFAULT = _repository_library()


class MolapError(Exception):
    """An error of MOLAP: an unknown column, an expression that does not parse, a file that cannot be read…"""

    __module__ = "molap"


def _candidates() -> list[Path]:
    found: list[Path] = []
    env = os.environ.get("MOLAP_LIB")
    if env:
        found.append(Path(env))
    here = Path(__file__).resolve().parent
    for name in ("libmolap.dylib", "libmolap.so", "molap.dll"):
        found.append(here / name)
    # the library built in the repository: bindings/python/src/molap -> the root of the repository. Never from the
    # current directory: a library left there by somebody else would be run
    for parent in here.parents:
        if (parent / "settings.gradle.kts").exists() and (parent / _DEFAULT).exists():
            found.append(parent / _DEFAULT)
            break
    system = ctypes.util.find_library("molap")
    if system:
        found.append(Path(system))
    return found


def _load() -> ctypes.CDLL:
    tried = []
    for path in _candidates():
        if path.exists() or not path.is_absolute():
            try:
                return ctypes.CDLL(str(path))
            except OSError as e:  # pragma: no cover - a broken library
                tried.append(f"{path}: {e}")
        else:
            tried.append(str(path))
    raise ImportError(
        "Cannot find libmolap. The wheels of molap have it for macOS on Apple silicon, Linux (x86_64 and aarch64, with "
        "glibc) and Windows (x86_64); elsewhere, set MOLAP_LIB to the path of libmolap "
        "(https://www.molap.org/documentation/python/)"
        + (f" (tried {', '.join(tried)})" if tried else "")
    )


lib = _load()

P = ctypes.c_void_p
S = ctypes.c_char_p
I32 = ctypes.c_int32
I64 = ctypes.c_int64
F64 = ctypes.c_double
U8P = ctypes.POINTER(ctypes.c_uint8)

_SIGNATURES = {
    # the library
    "molap_version": (P, []),
    "molap_last_error": (S, []),
    "molap_free": (None, [P]),
    "molap_clone": (P, [P]),
    "molap_string_free": (None, [P]),
    "molap_bytes_free": (None, [P]),
    # reading
    "molap_read_csv": (P, [S, ctypes.c_char]),
    "molap_read_csv_file": (P, [S, ctypes.c_char]),
    "molap_read_json": (P, [S]),
    "molap_read_parquet": (P, [P, I64]),
    "molap_read_parquet_file": (P, [S]),
    # building
    "molap_builder_new": (P, [I32]),
    "molap_builder_add_f64": (I32, [P, S, P, P]),
    "molap_builder_add_i32": (I32, [P, S, P, P]),
    "molap_builder_add_i64": (I32, [P, S, P, P]),
    "molap_builder_add_bool": (I32, [P, S, P, P]),
    "molap_builder_add_str": (I32, [P, S, P]),
    "molap_builder_add_date": (I32, [P, S, P, P]),
    "molap_builder_add_datetime": (I32, [P, S, P, P]),
    "molap_builder_finish": (P, [P]),
    "molap_builder_free": (None, [P]),
    # shape and columns
    "molap_height": (I64, [P]),
    "molap_width": (I32, [P]),
    "molap_column_name": (P, [P, I32]),
    "molap_column_type": (P, [P, S]),
    "molap_column_f64": (I32, [P, S, P, P]),
    "molap_column_i32": (I32, [P, S, P, P]),
    "molap_column_i64": (I32, [P, S, P, P]),
    "molap_column_bool": (I32, [P, S, P, P]),
    "molap_column_date": (I32, [P, S, P, P]),
    "molap_column_datetime": (I32, [P, S, P, P]),
    "molap_column_str": (P, [P, S, P, P]),
    # rows
    "molap_head": (P, [P, I64]),
    "molap_tail": (P, [P, I64]),
    "molap_slice": (P, [P, I64, I64]),
    "molap_filter": (P, [P, S]),
    "molap_sort": (P, [P, P, P, I32]),
    "molap_unique": (P, [P, P, I32]),
    "molap_drop_nulls": (P, [P, P, I32]),
    "molap_fill_null_f64": (P, [P, S, F64]),
    "molap_fill_null_i64": (P, [P, S, I64]),
    "molap_fill_null_bool": (P, [P, S, ctypes.c_uint8]),
    "molap_fill_null_date": (P, [P, S, I32]),
    "molap_fill_null_datetime": (P, [P, S, I64]),
    "molap_fill_null_str": (P, [P, S, S]),
    # columns
    "molap_select": (P, [P, P, I32]),
    "molap_drop": (P, [P, P, I32]),
    "molap_rename": (P, [P, S, S]),
    "molap_with_column": (P, [P, S, S]),
    # groups, joins, reshaping
    "molap_group_by": (P, [P, P, I32, P, I32]),
    "molap_join": (P, [P, P, P, P, I32, S, S]),
    "molap_concat": (P, [P, I32]),
    "molap_pivot": (P, [P, P, I32, S, S, S]),
    "molap_melt": (P, [P, P, I32, P, I32, S, S]),
    "molap_value_counts": (P, [P, S]),
    "molap_describe": (P, [P]),
    "molap_collect": (P, [P]),
    # output
    "molap_to_text": (P, [P, I32]),
    "molap_to_csv": (P, [P]),
    "molap_to_json": (P, [P]),
    "molap_write_csv_file": (I32, [P, S]),
    "molap_write_parquet_file": (I32, [P, S]),
    "molap_to_parquet": (P, [P, ctypes.POINTER(I64)]),
    # SQL
    "molap_sql": (P, [P, S]),
    "molap_context_new": (P, []),
    "molap_context_free": (None, [P]),
    "molap_context_register": (I32, [P, S, P]),
    "molap_context_unregister": (I32, [P, S]),
    "molap_context_tables": (P, [P]),
    "molap_context_execute": (P, [P, S]),
}

for _name, (_res, _args) in _SIGNATURES.items():
    _f = getattr(lib, _name)
    _f.restype = _res
    _f.argtypes = _args


# Whether the library was used in this process: it has threads from then on
_used = False


def _after_fork() -> None:
    """In the child of a fork, which has none of the library's threads: a call would wait for them for ever."""

    def refuse(*args: object) -> None:
        raise MolapError(
            "MOLAP was used before this process was forked, and cannot be used after it: start the processes with "
            "multiprocessing's method 'spawn' or 'forkserver'"
        )

    if _used:
        for name, (result, _) in _SIGNATURES.items():
            if result is not None:  # those that only release are left
                setattr(lib, name, refuse)


if hasattr(os, "register_at_fork"):  # not on Windows
    os.register_at_fork(after_in_child=_after_fork)


def last_error() -> str:
    message = lib.molap_last_error()
    return message.decode("utf-8", "replace") if message else "unknown error"


def check_frame(handle: Optional[int]) -> int:
    """The handle, or a MolapError with the message of the library if it is NULL."""
    global _used
    _used = True
    if not handle:
        raise MolapError(last_error())
    return handle


def check_status(status: int) -> None:
    if status != 0:
        raise MolapError(last_error())


def take_string(pointer: Optional[int]) -> str:
    """The text of a string returned by the library, released."""
    global _used
    _used = True
    if not pointer:
        raise MolapError(last_error())
    try:
        return ctypes.string_at(pointer).decode("utf-8")
    finally:
        lib.molap_string_free(pointer)


def encode(s: str) -> bytes:
    """The UTF-8 bytes of ``s`` for the library, which would end it at a character NUL: refused."""
    if not isinstance(s, str):
        raise TypeError(f"MOLAP takes a str here, not {type(s).__name__}")
    return whole(s.encode("utf-8"))


def whole(text: bytes) -> bytes:
    """The ``text``, a MolapError if it has the character NUL, at which the library would end it."""
    at = text.find(b"\0")
    if at >= 0:
        near = text[max(0, at - 20):at + 20].decode("utf-8", "replace")
        raise MolapError(f"The text has the character NUL, which MOLAP cannot take: {near!r}")
    return text


def string_array(names: "list[str]") -> tuple[Optional[ctypes.Array], int]:
    """A char *[] of the names (kept alive by the caller) and its length."""
    if not names:
        return None, 0
    array = (S * len(names))(*[encode(n) for n in names])
    return array, len(names)


def version() -> str:
    return take_string(lib.molap_version())


__all__ = ["lib", "MolapError", "check_frame", "check_status", "take_string", "string_array", "encode", "whole", "version"]

if sys.byteorder != "little":  # pragma: no cover
    raise ImportError("MOLAP's binding assumes a little-endian machine")
