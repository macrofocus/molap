# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""MOLAP's DataFrame for Python: a handle to a frame of the C library, released when no longer referenced."""
from __future__ import annotations

import ctypes
import datetime as _dt
import math
import operator
import os
import sys
import weakref
from pathlib import Path
from typing import TYPE_CHECKING, Any, Dict, Iterable, Iterator, List, Mapping, Optional, Sequence, Tuple, Union

from ._lib import MolapError, check_frame, check_status, encode, lib, string_array, take_string, whole

# The borders of a table written as text, for an output that has no character for them
_BORDERS = "│─┌┐└┘├┤┬┴┼"
_PLAIN = str.maketrans({**{c: "+" for c in _BORDERS}, "│": "|", "─": "-", "…": "..."})

if TYPE_CHECKING:  # pragma: no cover
    import numpy
    import pandas
    import polars

PathLike = Union[str, "os.PathLike[str]"]
Columns = Union[str, Sequence[str], None]
# What can take the place of a null (a datetime is a date)
Fill = Union[bool, int, float, str, _dt.date]

_FLOAT_TYPES = {"f64", "f32"}
_INT32_TYPES = {"i32", "i16", "i8"}
_INT_TYPES = _INT32_TYPES | {"i64"}
_DATETIME_TYPES = {"datetime", "instant"}
_TEMPORAL_TYPES = {"date"} | _DATETIME_TYPES

_EPOCH_DATE = _dt.date(1970, 1, 1)
_EPOCH = _dt.datetime(1970, 1, 1)
_MICROSECOND = _dt.timedelta(microseconds=1)

_I32_MIN, _I32_MAX = -(2**31), 2**31 - 1
_I64_MIN, _I64_MAX = -(2**63), 2**63 - 1
# The integers from -2^53 to 2^53 are exact as floats
_EXACT = 2**53


def _days(d: _dt.date) -> int:
    """The days of a date since 1970-01-01."""
    return d.toordinal() - _EPOCH_DATE.toordinal()


def _micros(t: _dt.datetime) -> int:
    """The microseconds of a date-time since 1970-01-01T00:00: one with a time zone is taken in UTC."""
    if t.tzinfo is not None and t.utcoffset() is not None:
        t = t.astimezone(_dt.timezone.utc).replace(tzinfo=None)
    return (t.replace(tzinfo=None) - _EPOCH) // _MICROSECOND


def _names(columns: Union[str, Iterable[str], None], more: Sequence[str] = ()) -> List[str]:
    """Column names given as one name, several, a list, or nothing."""
    out: List[str] = []
    if columns is not None:
        if isinstance(columns, str):
            out.append(columns)
        else:
            out.extend(columns)
    out.extend(more)
    return out


def _some(columns: Columns, what: str) -> List[str]:
    """Column names, none for ``None``; an empty list is refused, which the library takes for all the columns."""
    names = _names(columns)
    if columns is not None and not names:
        raise MolapError(f"{what} needs at least one column, or None for all")
    return names


def _numpy() -> Any:
    try:
        import numpy
    except ImportError:  # pragma: no cover - numpy is optional
        return None
    return numpy


def _rows(n: int, what: str = "number of rows") -> int:
    """A number of rows for the library, which takes 64 bits (ctypes would drop the others) and none below 0."""
    n = operator.index(n)
    if n < 0:
        raise MolapError(f"A negative {what}: {n}")
    return min(n, _I64_MAX)


def _is_text(source: str) -> bool:
    return "\n" in source or "\r" in source


class DataFrame:
    """
    A data frame of MOLAP: columns named by strings, rows by their position.

    Every operation returns a new frame and leaves this one as it was; filters, sorts and computed columns are views of
    their source where MOLAP has them, :meth:`collect` makes a copy held in columns. Expressions are in MOLAP's
    language: ``"price > 100 AND city = 'Zurich'"``, ``"units * price"``, ``"IF units >= 5 THEN 'large' ELSE 'small'"``.

    A view goes through all those it is derived from when it is computed: make a chain of several hundred of them (a
    column added at each turn of a loop) with a :meth:`collect` every hundred or so, as a longer one can exhaust the stack
    of the process.
    """

    __slots__ = ("_handle", "_finalizer", "__weakref__")

    def __init__(self, data: Optional[Mapping[str, Any]] = None) -> None:
        """A frame of a dict of columns (lists, or NumPy arrays), as :meth:`from_dict`; empty if none."""
        source = DataFrame.from_dict(data or {})
        handle = source._handle
        # the handle moves to this object: the source is not to release it
        source._finalizer.detach()
        self._adopt(handle)

    def _adopt(self, handle: int) -> None:
        self._handle = handle
        self._finalizer = weakref.finalize(self, lib.molap_free, handle)
        self._finalizer.atexit = False

    @classmethod
    def _wrap(cls, handle: Optional[int]) -> "DataFrame":
        frame = cls.__new__(cls)
        frame._adopt(check_frame(handle))
        return frame

    # ---- creating ----------------------------------------------------------------------------------------------------

    @classmethod
    def from_dict(cls, data: Mapping[str, Any]) -> "DataFrame":
        """
        A frame of the columns of ``data``: lists of numbers, booleans, strings, dates (``None`` a null), or NumPy
        arrays. Integers fit in 32 bits become ``i32``, larger ones ``i64``; a mix of integers and floats ``f64``;
        ``datetime.date`` values a column of type ``date``, ``datetime.datetime`` values one of ``datetime`` (one with
        a time zone taken in UTC), NumPy's ``datetime64`` either by its unit (days or longer: ``date``); anything else
        its text. NaN is a value among numbers, and a null among values of another type or in an array of objects. A
        Series of pandas or Polars is taken as :meth:`from_pandas` and :meth:`from_polars` do. Integers beyond 64
        bits and text with the character NUL are refused.
        """
        for name, values in data.items():
            if isinstance(values, (str, bytes)) or getattr(values, "ndim", 1) != 1:
                raise MolapError(f"Column '{name}' is not given as a list or an array of one dimension")
        lengths = {len(v) for v in data.values()}
        if len(lengths) > 1:
            raise MolapError(f"The columns have different lengths: {sorted(lengths)}")
        rows = lengths.pop() if lengths else 0
        if rows > _I32_MAX:
            raise MolapError(f"{rows} rows, more than the {_I32_MAX} a frame can have")
        builder = check_frame(lib.molap_builder_new(rows))
        keep: List[Any] = []
        try:
            for name, values in data.items():
                _add_column(builder, str(name), values, rows, keep)
        except BaseException:
            lib.molap_builder_free(builder)
            raise
        return cls._wrap(lib.molap_builder_finish(builder))

    @classmethod
    def from_records(cls, rows: Iterable[Mapping[str, Any]]) -> "DataFrame":
        """A frame of a list of dicts, a row each (the columns those of the first row, then any new ones)."""
        rows = list(rows)  # read twice
        names: Dict[str, None] = {}
        for r in rows:
            for k in r:
                names.setdefault(k, None)
        return cls.from_dict({n: [r.get(n) for r in rows] for n in names})

    @classmethod
    def from_pandas(cls, df: "pandas.DataFrame") -> "DataFrame":
        """A frame of a pandas DataFrame (its index left out), NaN a null."""
        data: Dict[str, Any] = {}
        for i, name in enumerate(df.columns):  # by position: pandas can have two columns of one name
            if str(name) in data:
                raise MolapError(f"Two columns named '{name}'")
            data[str(name)] = df.iloc[:, i]
        return cls.from_dict(data)

    @classmethod
    def from_polars(cls, df: "polars.DataFrame") -> "DataFrame":
        """A frame of a Polars DataFrame."""
        return cls.from_dict({name: df[name] for name in df.columns})

    @classmethod
    def read_csv(cls, source: Union[PathLike, bytes], separator: str = ",") -> "DataFrame":
        """A frame of a CSV file, or of CSV text (a string with a line break, or bytes): first line the names."""
        sep = encode(separator)
        if len(sep) != 1:
            raise MolapError("The separator must be one ASCII character")
        if isinstance(source, bytes):
            return cls._wrap(lib.molap_read_csv(whole(source), sep))
        if isinstance(source, str) and _is_text(source):
            return cls._wrap(lib.molap_read_csv(encode(source), sep))
        return cls._wrap(lib.molap_read_csv_file(encode(os.fspath(source)), sep))

    @classmethod
    def read_json(cls, source: Union[PathLike, bytes]) -> "DataFrame":
        """A frame of a JSON array of objects: a file, or the text itself (starting with ``[``)."""
        if isinstance(source, bytes):
            return cls._wrap(lib.molap_read_json(whole(source)))
        if isinstance(source, str) and source.lstrip().startswith(("[", "{")):
            return cls._wrap(lib.molap_read_json(encode(source)))
        return cls._wrap(lib.molap_read_json(whole(Path(source).read_bytes())))

    @classmethod
    def read_parquet(cls, source: Union[PathLike, bytes]) -> "DataFrame":
        """A frame of a Parquet file, or of its bytes."""
        if isinstance(source, (bytes, bytearray, memoryview)):
            data = bytes(source)
            return cls._wrap(lib.molap_read_parquet(data, len(data)))
        return cls._wrap(lib.molap_read_parquet_file(encode(os.fspath(source))))

    # ---- shape and columns -------------------------------------------------------------------------------------------

    @property
    def height(self) -> int:
        """The number of rows."""
        return lib.molap_height(self._handle)

    @property
    def width(self) -> int:
        """The number of columns."""
        return lib.molap_width(self._handle)

    @property
    def shape(self) -> Tuple[int, int]:
        """(rows, columns)."""
        return self.height, self.width

    def __len__(self) -> int:
        return self.height

    @property
    def columns(self) -> List[str]:
        """The names of the columns."""
        return [take_string(lib.molap_column_name(self._handle, i)) for i in range(self.width)]

    @property
    def dtypes(self) -> List[str]:
        """The types of the columns, in their order: ``f64``, ``i32``, ``i64``, ``bool``, ``str``…"""
        return [self.dtype(n) for n in self.columns]

    @property
    def schema(self) -> Dict[str, str]:
        """The name of each column and its type."""
        return {n: self.dtype(n) for n in self.columns}

    def dtype(self, column: str) -> str:
        """The type of the ``column``."""
        return take_string(lib.molap_column_type(self._handle, encode(column)))

    def __contains__(self, column: object) -> bool:
        return isinstance(column, str) and column in self.columns

    def __iter__(self) -> Iterator[str]:
        return iter(self.columns)

    # ---- values ------------------------------------------------------------------------------------------------------

    def __getitem__(self, key: Union[str, Sequence[str]]) -> Any:
        """``df["city"]``: the values of a column as a list; ``df[["city", "units"]]``: those columns as a frame."""
        if isinstance(key, str):
            return self.column(key)
        return self.select(list(key))

    def column(self, name: str) -> List[Any]:
        """The values of the column ``name`` as a list, ``None`` where null."""
        kind = self.dtype(name)
        n = self.height
        if kind in _TEMPORAL_TYPES:
            return self._temporal(name, kind, n)
        if kind not in _FLOAT_TYPES | _INT_TYPES | {"bool"}:
            return self._strings(name, n)
        valid = (ctypes.c_uint8 * n)()
        if kind in _FLOAT_TYPES:
            out = (ctypes.c_double * n)()
            check_status(lib.molap_column_f64(self._handle, encode(name), out, valid))
        elif kind in _INT32_TYPES:
            out = (ctypes.c_int32 * n)()
            check_status(lib.molap_column_i32(self._handle, encode(name), out, valid))
        elif kind == "i64":
            out = (ctypes.c_int64 * n)()
            check_status(lib.molap_column_i64(self._handle, encode(name), out, valid))
        else:
            out = (ctypes.c_uint8 * n)()
            check_status(lib.molap_column_bool(self._handle, encode(name), out, valid))
            return [bool(v) if ok else None for v, ok in zip(out, valid)]
        values = out[:]
        if all(valid):
            return values
        return [v if ok else None for v, ok in zip(values, valid)]

    def _temporal(self, name: str, kind: str, n: int) -> List[Any]:
        """A column of dates as ``datetime.date``, of date-times as ``datetime.datetime`` (in UTC for an instant)."""
        valid = (ctypes.c_uint8 * n)()
        if kind == "date":
            days = (ctypes.c_int32 * n)()
            check_status(lib.molap_column_date(self._handle, encode(name), days, valid))
            epoch = _EPOCH_DATE.toordinal()
            return [_dt.date.fromordinal(epoch + d) if ok else None for d, ok in zip(days, valid)]
        micros = (ctypes.c_int64 * n)()
        check_status(lib.molap_column_datetime(self._handle, encode(name), micros, valid))
        epoch = _EPOCH.replace(tzinfo=_dt.timezone.utc) if kind == "instant" else _EPOCH
        return [epoch + _dt.timedelta(microseconds=m) if ok else None for m, ok in zip(micros, valid)]

    def _strings(self, name: str, n: int) -> List[Optional[str]]:
        offsets = (ctypes.c_int64 * (n + 1))()
        valid = (ctypes.c_uint8 * n)()
        pointer = lib.molap_column_str(self._handle, encode(name), offsets, valid)
        if not pointer:
            check_frame(None)
        try:
            # not string_at, whose size is an int of 32 bits: the text may be of 2 GiB or more
            raw = ctypes.cast(pointer, ctypes.POINTER(ctypes.c_char))[:offsets[n]]
        finally:
            lib.molap_string_free(pointer)
        o = offsets[:]
        text = raw.decode("utf-8")
        if len(text) == len(raw):  # ASCII: the offsets of the bytes are those of the characters
            values: List[Optional[str]] = [text[o[i]:o[i + 1]] for i in range(n)]
        else:
            values = [raw[o[i]:o[i + 1]].decode("utf-8") for i in range(n)]
        if not all(valid):
            values = [v if ok else None for v, ok in zip(values, valid)]
        return values

    def to_numpy(self, column: str) -> "numpy.ndarray":
        """
        The values of the ``column`` as a NumPy array: ``float64`` (NaN where null), ``int32``/``int64`` (``float64``
        with NaN if the column has nulls, ``object`` with ``None`` if it also has integers beyond 2^53, which
        ``float64`` would round), ``bool`` (``object`` with ``None`` if it has nulls), ``datetime64[D]`` for
        dates and ``datetime64[us]`` for date-times (NaT where null), or ``object`` for text.
        """
        return self._numpy(column)[0]

    def _numpy(self, column: str) -> Tuple["numpy.ndarray", bool]:
        """The values of the ``column`` as :meth:`to_numpy` gives them, and whether the column has nulls."""
        np = _numpy()
        if np is None:  # pragma: no cover
            raise ImportError("to_numpy needs NumPy")
        kind = self.dtype(column)
        n = self.height
        valid = np.empty(n, dtype=np.uint8)
        name = encode(column)
        if kind in _FLOAT_TYPES:
            out = np.empty(n, dtype=np.float64)
            check_status(lib.molap_column_f64(self._handle, name, out.ctypes.data, valid.ctypes.data))
            return out, bool(n) and not valid.all()
        if kind in _INT_TYPES:
            out = np.empty(n, dtype=np.int64 if kind == "i64" else np.int32)
            f = lib.molap_column_i64 if kind == "i64" else lib.molap_column_i32
            check_status(f(self._handle, name, out.ctypes.data, valid.ctypes.data))
            if n and not valid.all():
                if kind == "i64" and ((out > _EXACT) | (out < -_EXACT)).any():
                    return np.array(self.column(column), dtype=object), True
                out = out.astype(np.float64)
                out[valid == 0] = np.nan
                return out, True
            return out, False
        if kind in _TEMPORAL_TYPES:
            if kind == "date":
                days = np.empty(n, dtype=np.int32)
                check_status(lib.molap_column_date(self._handle, name, days.ctypes.data, valid.ctypes.data))
                out = days.astype("datetime64[D]")
            else:
                micros = np.empty(n, dtype=np.int64)
                check_status(lib.molap_column_datetime(self._handle, name, micros.ctypes.data, valid.ctypes.data))
                out = micros.view("datetime64[us]")
            nulls = bool(n) and not valid.all()
            if nulls:
                out[valid == 0] = np.datetime64("NaT", "D" if kind == "date" else "us")
            return out, nulls
        if kind == "bool":
            out = np.empty(n, dtype=np.uint8)
            check_status(lib.molap_column_bool(self._handle, name, out.ctypes.data, valid.ctypes.data))
            if n and not valid.all():
                return np.array(self.column(column), dtype=object), True
            return out.astype(bool), False
        values = self._strings(column, n)
        return np.array(values, dtype=object), None in values

    def to_dict(self) -> Dict[str, List[Any]]:
        """The columns as a dict of lists."""
        return {n: self.column(n) for n in self.columns}

    def to_dicts(self) -> List[Dict[str, Any]]:
        """The rows as a list of dicts."""
        columns = self.to_dict()
        names = list(columns)
        return [dict(zip(names, row)) for row in zip(*columns.values())] if names else []

    def rows(self) -> List[Tuple[Any, ...]]:
        """The rows as a list of tuples."""
        return list(zip(*self.to_dict().values()))

    def to_pandas(self) -> "pandas.DataFrame":
        """A pandas DataFrame of the same columns (integers with nulls become floats with NaN, or pandas'
        ``Int64`` if floats would round them)."""
        import pandas as pd

        data: Dict[str, Any] = {}
        for n, kind in self.schema.items():
            values = self.to_numpy(n)
            data[n] = pd.array(values, dtype="Int64") if kind == "i64" and values.dtype == object else values
        return pd.DataFrame(data)

    def to_polars(self) -> "polars.DataFrame":
        """A Polars DataFrame of the same columns, nulls kept as nulls."""
        import polars as pl

        types = {
            "f64": pl.Float64, "f32": pl.Float32, "i64": pl.Int64, "i32": pl.Int32, "i16": pl.Int16, "i8": pl.Int8,
            "bool": pl.Boolean, "date": pl.Date, "datetime": pl.Datetime("us"), "instant": pl.Datetime("us", "UTC"),
        }
        series = []
        for n in self.columns:
            kind = self.dtype(n)
            dtype = types.get(kind, pl.String)
            if kind in _FLOAT_TYPES | _INT_TYPES and _numpy() is not None and self.height:
                values, nulls = self._numpy(n)
                if nulls:  # nulls, not NaN: through a list
                    series.append(pl.Series(n, self.column(n), dtype=dtype))
                else:
                    series.append(pl.Series(n, values, dtype=dtype))
            else:
                series.append(pl.Series(n, self.column(n), dtype=dtype))
        return pl.DataFrame(series)

    # ---- rows --------------------------------------------------------------------------------------------------------

    def head(self, n: int = 5) -> "DataFrame":
        """The first ``n`` rows."""
        return DataFrame._wrap(lib.molap_head(self._handle, _rows(n)))

    def tail(self, n: int = 5) -> "DataFrame":
        """The last ``n`` rows."""
        return DataFrame._wrap(lib.molap_tail(self._handle, _rows(n)))

    def slice(self, offset: int, length: Optional[int] = None) -> "DataFrame":
        """``length`` rows (all the rest if ``None``) from the row at ``offset``."""
        offset = _rows(offset, "offset")
        length = max(0, self.height - offset) if length is None else _rows(length)
        return DataFrame._wrap(lib.molap_slice(self._handle, offset, length))

    def filter(self, expression: str) -> "DataFrame":
        """The rows for which the ``expression`` is true: ``df.filter("units >= 5 AND product <> 'Laptop'")``."""
        return DataFrame._wrap(lib.molap_filter(self._handle, encode(expression)))

    def sort(self, by: Union[str, Sequence[str]], *more: str, descending: Union[bool, Sequence[bool]] = False) -> "DataFrame":
        """The rows sorted by the columns ``by`` (stable), each descending where ``descending`` says so."""
        names = _names(by, more)
        flags = [descending] * len(names) if isinstance(descending, bool) else list(descending)
        if len(flags) != len(names):
            raise MolapError("descending must be one flag, or one per column")
        array, count = string_array(names)
        desc = (ctypes.c_uint8 * count)(*[1 if f else 0 for f in flags]) if any(flags) else None
        return DataFrame._wrap(lib.molap_sort(self._handle, array, desc, count))

    def unique(self, subset: Columns = None) -> "DataFrame":
        """The rows of distinct values of the ``subset`` columns (of all if ``None``), the first of each."""
        array, count = string_array(_some(subset, "unique"))
        return DataFrame._wrap(lib.molap_unique(self._handle, array, count))

    def drop_nulls(self, subset: Columns = None) -> "DataFrame":
        """The rows without a null in the ``subset`` columns (in any if ``None``); NaN is not a null."""
        names = _names(subset)
        if subset is not None and not names:  # no column: for the library, all of them
            return self
        array, count = string_array(names)
        return DataFrame._wrap(lib.molap_drop_nulls(self._handle, array, count))

    def fill_null(
        self,
        value: Union[Fill, Mapping[str, Fill]],
        subset: Columns = None,
    ) -> "DataFrame":
        """
        The nulls replaced by ``value``: in the ``subset`` columns, else in every column of its kind (numbers in the
        numeric columns, booleans in the boolean columns, text in the text columns, a ``datetime.date`` in those of
        type ``date``, a ``datetime.datetime`` in those of type ``datetime``); a dict gives a value per column, without
        a ``subset``. A number takes the type of its column: ``2.0`` fills an integer column with 2, ``2.5`` raises a
        MolapError. A date-time with a time zone is taken in UTC, as by :meth:`from_dict`.
        """
        if isinstance(value, Mapping):
            if subset is not None:
                raise MolapError("fill_null takes a dict of a value per column, or a value and a subset, not both")
            fills = dict(value)
        else:
            value = _plain(value)
            names = _names(subset)
            if subset is None:
                if isinstance(value, bool):
                    kinds = {"bool"}
                elif isinstance(value, str):
                    kinds = {"str"}
                elif isinstance(value, _dt.datetime):  # before date: a datetime is a date in Python
                    kinds = {"datetime"}
                elif isinstance(value, _dt.date):
                    kinds = {"date"}
                elif isinstance(value, (int, float)):
                    kinds = _FLOAT_TYPES | _INT_TYPES
                else:
                    raise _no_fill(value)
                names = [n for n, t in self.schema.items() if t in kinds]
            fills = {n: value for n in names}
        frame = self
        for name, v in fills.items():
            key = encode(name)
            v = _plain(v)
            if isinstance(v, bool):  # before int: a bool is an int in Python
                handle = lib.molap_fill_null_bool(frame._handle, key, 1 if v else 0)
            elif isinstance(v, int) and _I64_MIN <= v <= _I64_MAX:
                handle = lib.molap_fill_null_i64(frame._handle, key, v)
            elif isinstance(v, (int, float)):  # an integer beyond 64 bits fits a column of floats only
                handle = lib.molap_fill_null_f64(frame._handle, key, float(v))
            elif isinstance(v, str):
                handle = lib.molap_fill_null_str(frame._handle, key, encode(v))
            elif isinstance(v, _dt.datetime):
                handle = lib.molap_fill_null_datetime(frame._handle, key, _micros(v))
            elif isinstance(v, _dt.date):
                handle = lib.molap_fill_null_date(frame._handle, key, _days(v))
            else:
                raise _no_fill(v)
            frame = DataFrame._wrap(handle)
        return frame

    # ---- columns -----------------------------------------------------------------------------------------------------

    def select(self, columns: Union[str, Sequence[str]], *more: str) -> "DataFrame":
        """The ``columns``, in that order."""
        array, count = string_array(_names(columns, more))
        return DataFrame._wrap(lib.molap_select(self._handle, array, count))

    def drop(self, columns: Union[str, Sequence[str]], *more: str) -> "DataFrame":
        """The frame without the ``columns``."""
        array, count = string_array(_names(columns, more))
        return DataFrame._wrap(lib.molap_drop(self._handle, array, count))

    def rename(self, mapping: Mapping[str, str]) -> "DataFrame":
        """The columns renamed, ``{"old": "new"}``, all at once: two can swap their names."""
        # checked first: an error of a later step would show the names of the steps before it
        for old in mapping:
            self.dtype(old)
        names = [mapping.get(n, n) for n in self.columns]
        if len(set(names)) < len(names):
            twice = next(n for n in names if names.count(n) > 1)
            raise MolapError(f"rename gives the name '{twice}' to two columns")
        frame = self
        steps = list(mapping.items())
        if not set(mapping).isdisjoint(mapping.values()):  # through names that no column has
            steps = [(old, f"\x01{i}") for i, old in enumerate(mapping)]
            steps += [(f"\x01{i}", new) for i, new in enumerate(mapping.values())]
        for old, new in steps:
            frame = DataFrame._wrap(lib.molap_rename(frame._handle, encode(old), encode(new)))
        return frame

    def with_column(self, name: str, expression: str) -> "DataFrame":
        """The frame with the column ``name`` computed by the ``expression``, replacing one of that name."""
        return DataFrame._wrap(lib.molap_with_column(self._handle, encode(name), encode(expression)))

    def with_columns(self, **expressions: str) -> "DataFrame":
        """Several computed columns, each as :meth:`with_column`, in order (a later one may use an earlier)."""
        frame = self
        for name, expression in expressions.items():
            frame = frame.with_column(name, expression)
        return frame

    # ---- groups, joins, reshaping ------------------------------------------------------------------------------------

    def group_by(self, by: Union[str, Sequence[str]], *more: str) -> "GroupBy":
        """The rows grouped by the values of the columns ``by``: ``df.group_by("region").agg("sum(units)")``."""
        return GroupBy(self, _names(by, more))

    def agg(self, *aggregations: str, **named: str) -> "DataFrame":
        """One row of aggregations over all the rows, as :meth:`GroupBy.agg`: ``df.agg(total="sum(units)")``."""
        return GroupBy(self, []).agg(*aggregations, **named)

    def join(
        self,
        other: "DataFrame",
        on: Columns = None,
        *,
        left_on: Columns = None,
        right_on: Columns = None,
        how: str = "inner",
        suffix: str = "_right",
    ) -> "DataFrame":
        """
        The rows joined with those of ``other`` with equal values of the ``on`` columns (or ``left_on`` and
        ``right_on``): ``how`` is ``inner``, ``left``, ``right``, ``full``, ``semi`` or ``anti``. A column of
        ``other`` with the name of one of this frame gets the ``suffix``.
        """
        if on is not None:
            left = right = _names(on)
        else:
            left, right = _names(left_on), _names(right_on)
        if not left or len(left) != len(right):
            raise MolapError("join needs on=, or left_on= and right_on= naming as many columns")
        left_array, count = string_array(left)
        right_array, _ = string_array(right)
        return DataFrame._wrap(
            lib.molap_join(self._handle, other._handle, left_array, right_array, count, encode(how), encode(suffix))
        )

    def concat(self, *others: "DataFrame") -> "DataFrame":
        """The rows of this frame then those of the ``others`` (null where a frame lacks a column)."""
        return concat([self, *others])

    def pivot(
        self,
        index: Union[str, Sequence[str]],
        columns: str,
        values: str,
        aggregate: str = "sum",
    ) -> "DataFrame":
        """
        A row per distinct value of the ``index`` columns and a column per distinct value of ``columns``, the
        ``values`` aggregated by ``aggregate``: ``sum``, ``mean``, ``min``, ``max``, ``first`` or ``count``.
        """
        array, count = string_array(_names(index))
        return DataFrame._wrap(
            lib.molap_pivot(self._handle, array, count, encode(columns), encode(values), encode(aggregate))
        )

    def melt(
        self,
        id_vars: Union[str, Sequence[str]],
        value_vars: Columns = None,
        variable_name: str = "variable",
        value_name: str = "value",
    ) -> "DataFrame":
        """The ``value_vars`` (all but ``id_vars`` if ``None``) gathered into ``variable_name`` and ``value_name``."""
        ids, id_count = string_array(_names(id_vars))
        values, value_count = string_array(_some(value_vars, "melt"))
        return DataFrame._wrap(
            lib.molap_melt(self._handle, ids, id_count, values, value_count, encode(variable_name), encode(value_name))
        )

    def value_counts(self, column: str) -> "DataFrame":
        """Each distinct value of the ``column`` with its number of rows (``count``), the most frequent first."""
        return DataFrame._wrap(lib.molap_value_counts(self._handle, encode(column)))

    def describe(self) -> "DataFrame":
        """A row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max."""
        return DataFrame._wrap(lib.molap_describe(self._handle))

    def collect(self) -> "DataFrame":
        """A copy held in columns: a view (a filter, a sort, a computed column) computed once."""
        return DataFrame._wrap(lib.molap_collect(self._handle))

    def clone(self) -> "DataFrame":
        """Another handle on the same frame (frames never change), released on its own: what ``copy.copy`` gives."""
        return DataFrame._wrap(lib.molap_clone(self._handle))

    def __copy__(self) -> "DataFrame":
        return self.clone()

    def __deepcopy__(self, memo: Dict[int, Any]) -> "DataFrame":
        return self.clone()

    def __reduce__(self) -> Any:
        # the handle is an address, of this process and for as long as this object lives
        raise TypeError("A molap.DataFrame cannot be pickled: send the bytes of to_parquet(), or to_dict()")

    # ---- SQL ---------------------------------------------------------------------------------------------------------

    def sql(self, query: str) -> "DataFrame":
        """
        The result of a SQL query on this frame, the table ``self``:
        ``df.sql("SELECT city, SUM(units) AS units FROM self GROUP BY city ORDER BY units DESC")``. Several frames are
        queried together through a :class:`molap.SqlContext`.
        """
        return DataFrame._wrap(lib.molap_sql(self._handle, encode(query)))

    # ---- output ------------------------------------------------------------------------------------------------------

    def write_csv(self, path: Optional[PathLike] = None) -> Optional[str]:
        """The frame as CSV into the file at ``path``, or as text if ``path`` is ``None``."""
        if path is None:
            return take_string(lib.molap_to_csv(self._handle))
        check_status(lib.molap_write_csv_file(self._handle, encode(os.fspath(path))))
        return None

    def write_json(self, path: Optional[PathLike] = None) -> Optional[str]:
        """The frame as a JSON array of objects into the file at ``path``, or as text if ``path`` is ``None``."""
        text = take_string(lib.molap_to_json(self._handle))
        if path is None:
            return text
        Path(path).write_text(text, encoding="utf-8")
        return None

    def write_parquet(self, path: PathLike) -> None:
        """The frame as a Parquet file."""
        check_status(lib.molap_write_parquet_file(self._handle, encode(os.fspath(path))))

    def to_parquet(self) -> bytes:
        """The frame as the bytes of a Parquet file."""
        length = ctypes.c_int64(0)
        pointer = lib.molap_to_parquet(self._handle, ctypes.byref(length))
        if not pointer:
            check_frame(None)
        try:
            return ctypes.string_at(pointer, length.value)
        finally:
            lib.molap_bytes_free(pointer)

    def to_text(self, max_rows: int = 10) -> str:
        """The frame as a table of text, at most ``max_rows`` rows."""
        return take_string(lib.molap_to_text(self._handle, min(_rows(max_rows), _I32_MAX)))

    def __repr__(self) -> str:
        return self.to_text()

    def __str__(self) -> str:
        text = self.to_text()
        # Python on Windows writes to a file or a pipe in the code page of the system, without those characters: print
        # would fail
        try:
            _BORDERS.encode(getattr(sys.stdout, "encoding", None) or "utf-8")
        except (UnicodeEncodeError, LookupError):
            text = text.translate(_PLAIN)
        return text

    def __eq__(self, other: object) -> bool:
        """Equal if the same columns in the same order, types and values (NaN equal to NaN)."""
        if not isinstance(other, DataFrame):
            return NotImplemented
        if list(self.schema.items()) != list(other.schema.items()) or self.height != other.height:
            return False
        for name in self.columns:
            a, b = self.column(name), other.column(name)
            for x, y in zip(a, b):
                if x != y and not (isinstance(x, float) and isinstance(y, float) and math.isnan(x) and math.isnan(y)):
                    return False
        return True

    __hash__ = None  # type: ignore[assignment]


class GroupBy:
    """The rows of a frame grouped by the values of some columns (``DataFrame.group_by``)."""

    __slots__ = ("_frame", "_keys")

    def __init__(self, frame: DataFrame, keys: List[str]) -> None:
        self._frame = frame
        self._keys = keys

    def agg(self, *aggregations: str, **named: str) -> DataFrame:
        """
        A row per group with the ``aggregations``: ``"sum(units)"``, ``"mean(price) as average"``, ``"count()"``,
        ``"n_unique(city)"``, ``"quantile(units, 0.9)"``; or named, ``average="mean(price)"``. The functions are
        sum, mean, min, max, median, std, var, first, count, n_unique and quantile.
        """
        specs = list(aggregations) + [f"{spec} as {name}" for name, spec in named.items()]
        if not specs:
            raise MolapError("agg needs at least one aggregation")
        keys, key_count = string_array(self._keys)
        aggs, agg_count = string_array(specs)
        return DataFrame._wrap(lib.molap_group_by(self._frame._handle, keys, key_count, aggs, agg_count))

    def sum(self, *columns: str) -> DataFrame:
        return self.agg(*[f"sum({c})" for c in columns])

    def mean(self, *columns: str) -> DataFrame:
        return self.agg(*[f"mean({c})" for c in columns])

    def min(self, *columns: str) -> DataFrame:
        return self.agg(*[f"min({c})" for c in columns])

    def max(self, *columns: str) -> DataFrame:
        return self.agg(*[f"max({c})" for c in columns])

    def count(self) -> DataFrame:
        """A row per group with its number of rows, in a column ``count``."""
        return self.agg("count()")


def concat(frames: Sequence[DataFrame]) -> DataFrame:
    """The rows of the ``frames`` one after the other (null where a frame lacks a column)."""
    frames = list(frames)
    if not frames:
        raise MolapError("concat needs at least one frame")
    array = (ctypes.c_void_p * len(frames))(*[f._handle for f in frames])
    return DataFrame._wrap(lib.molap_concat(array, len(frames)))


# ---- building columns ------------------------------------------------------------------------------------------------


def _no_fill(v: Any) -> MolapError:
    return MolapError(f"fill_null takes a bool, a number, a str, a date or a datetime, not {type(v).__name__}")


def _plain(v: Any) -> Any:
    """A scalar of NumPy or pandas as the value of Python it stands for, ``None`` for their nulls; others as they are."""
    np, pd = _numpy(), sys.modules.get("pandas")
    if pd is not None and (v is pd.NA or v is pd.NaT) or np is not None and v is np.ma.masked:
        return None
    if np is None or not isinstance(v, np.generic):
        return v
    if isinstance(v, np.datetime64):
        days = _unit(v.dtype, np) in _DAY_UNITS
        d = v.astype("datetime64[D]" if days else "datetime64[us]").item()
        if isinstance(d, int):  # what NumPy gives beyond the years of Python
            raise MolapError(f"The date {v} is not of the years 1 to 9999")
        return d
    if isinstance(v, np.timedelta64):  # an integer for NumPy; as text, with its unit where timedelta has it not
        d = v.item()
        return str(v) if isinstance(d, int) else d
    if isinstance(v, np.floating):
        return float(v)
    return v.item() if isinstance(v, (np.bool_, np.integer)) else v


_DAY_UNITS = ("Y", "M", "W", "D")
_PLAIN_TYPES = {type(None), bool, int, float, str, _dt.date, _dt.datetime}


def _unit(dtype: Any, np: Any) -> str:
    return np.datetime_data(dtype)[0]


def _values(values: Any, np: Any) -> Any:
    """
    The values of a column as a list or a NumPy array: of a Series of pandas or Polars, an array masked where it is
    null if of numbers, booleans or date-times, so that the column has its type even if all are null.
    """
    pd, pl = sys.modules.get("pandas"), sys.modules.get("polars")
    if pd is not None and isinstance(values, (pd.Series, pd.Index, pd.api.extensions.ExtensionArray)):
        series = pd.Series(values)
        kind = series.dtype.kind
        nulls = np.asarray(series.isna(), dtype=bool)
        if kind in "fiub":
            filled = series.fillna(False if kind == "b" else 0) if nulls.any() else series
            # the type is given for those of pandas with nulls: before pandas 2.2 they give an array of objects
            return np.ma.array(filled.to_numpy(dtype=getattr(series.dtype, "numpy_dtype", None)), mask=nulls)
        if kind == "M":
            arrow = getattr(series.dtype, "pyarrow_dtype", None)  # a date or a timestamp of Arrow, else NumPy's
            if arrow is not None and not hasattr(arrow, "tz"):
                return np.array([None if null else v for v, null in zip(series.tolist(), nulls)], dtype="datetime64[D]")
            if arrow is not None:  # by Arrow, in UTC: pandas 2.0 fails on a null
                return series.array.__arrow_array__().to_numpy()
            if getattr(series.dtype, "tz", None) is not None:
                series = series.dt.tz_convert("UTC").dt.tz_localize(None)
            return series.to_numpy()
        return [None if null else v for v, null in zip(series.tolist(), nulls)]
    if pl is not None and isinstance(values, pl.Series):
        if np is None:  # pragma: no cover
            return values.to_list()
        dtype = values.dtype
        if dtype.is_integer() or dtype.is_float() or dtype == pl.Boolean:
            if str(dtype) in ("Int128", "UInt128"):  # by name: older versions of Polars have not both
                values = values.cast(pl.Int64)
            filled = values.fill_null(False if dtype == pl.Boolean else 0)
            return np.ma.array(filled.to_numpy(), mask=values.is_null().to_numpy())
        if dtype == pl.Datetime and dtype.time_zone is not None:
            values = values.dt.convert_time_zone("UTC").dt.replace_time_zone(None)
        return values.to_numpy() if dtype in (pl.Date, pl.Datetime) else values.to_list()
    if np is not None and isinstance(values, np.ndarray):
        return values
    if hasattr(values, "to_pylist"):  # an array of Arrow
        return values.to_pylist()
    if np is not None and hasattr(values, "__array__"):
        return np.asarray(values)
    return list(values)


def _add_column(builder: int, name: str, values: Any, rows: int, keep: List[Any]) -> None:
    np = _numpy()
    key = encode(name)
    values = _values(values, np)
    if np is not None and isinstance(values, np.ndarray):
        _add_numpy(builder, name, values, rows, keep, np)
        return
    types = set(map(type, values))
    if not types <= _PLAIN_TYPES:
        values = [_plain(v) for v in values]
        types = set(map(type, values))
    if float in types and not types <= {type(None), int, float}:  # NaN among values of another type: a null
        values = [None if isinstance(v, float) and math.isnan(v) else v for v in values]
    present = [v for v in values if v is not None]
    nulls = len(present) != len(values)
    validity = (ctypes.c_uint8 * rows)(*[0 if v is None else 1 for v in values]) if nulls else None
    keep.append(validity)
    if present and all(isinstance(v, bool) for v in present):
        data = (ctypes.c_uint8 * rows)(*[1 if v else 0 for v in values])
        keep.append(data)
        check_status(lib.molap_builder_add_bool(builder, key, data, validity))
    elif present and all(isinstance(v, int) and not isinstance(v, bool) for v in present):
        low, high = min(present), max(present)
        if _I32_MIN <= low and high <= _I32_MAX:
            data = (ctypes.c_int32 * rows)(*[0 if v is None else v for v in values])
            keep.append(data)
            check_status(lib.molap_builder_add_i32(builder, key, data, validity))
        else:
            _check_i64(name, low, high)
            data = (ctypes.c_int64 * rows)(*[0 if v is None else v for v in values])
            keep.append(data)
            check_status(lib.molap_builder_add_i64(builder, key, data, validity))
    elif present and all(isinstance(v, (int, float)) and not isinstance(v, bool) for v in present):
        data = (ctypes.c_double * rows)(*[0.0 if v is None else float(v) for v in values])
        keep.append(data)
        check_status(lib.molap_builder_add_f64(builder, key, data, validity))
    elif present and all(isinstance(v, _dt.datetime) for v in present):
        data = (ctypes.c_int64 * rows)(*[0 if v is None else _micros(v) for v in values])
        keep.append(data)
        check_status(lib.molap_builder_add_datetime(builder, key, data, validity))
    elif present and all(isinstance(v, _dt.date) and not isinstance(v, _dt.datetime) for v in present):
        data = (ctypes.c_int32 * rows)(*[0 if v is None else _days(v) for v in values])
        keep.append(data)
        check_status(lib.molap_builder_add_date(builder, key, data, validity))
    else:
        texts = (ctypes.c_char_p * rows)(*[None if v is None else encode(_text(v)) for v in values])
        keep.append(texts)
        check_status(lib.molap_builder_add_str(builder, key, texts))


def _check_i64(name: str, low: int, high: int) -> None:
    """ctypes and NumPy would keep the low 64 bits."""
    if low < _I64_MIN or high > _I64_MAX:
        raise MolapError(f"Column '{name}' has the integer {low if low < _I64_MIN else high}, which does not fit in 64 bits")


def _text(v: Any) -> str:
    if isinstance(v, (_dt.date, _dt.datetime, _dt.time)):
        return v.isoformat()
    if isinstance(v, bytes):
        return v.decode("utf-8")
    return str(v)


def _add_numpy(builder: int, name: str, values: Any, rows: int, keep: List[Any], np: Any) -> None:
    kind = values.dtype.kind
    if kind not in "fiubM":  # text, Python objects, of which NaN is a null, and the types without a column of theirs
        items = values.tolist()
        if kind == "m":  # NumPy gives the number alone for the units that timedelta has not
            items = [str(v) if isinstance(t, int) else t for v, t in zip(values, items)]
        _add_column(builder, name, [None if isinstance(v, float) and math.isnan(v) else v for v in items], rows, keep)
        return
    key = encode(name)
    nulls = np.zeros(rows, dtype=bool)
    if isinstance(values, np.ma.MaskedArray):
        nulls, values = np.ma.getmaskarray(values), values.data
    if kind == "M":
        nulls = nulls | np.isnat(values)
    if nulls.any():
        # a copy: what is under a null (NaT, or anything under a mask) is not to be converted
        values = values.copy()
        values[nulls] = np.zeros(1, dtype=np.int64).astype(values.dtype)[0]
    if kind == "f":
        add, data = lib.molap_builder_add_f64, values.astype(np.float64)
    elif kind == "b":
        add, data = lib.molap_builder_add_bool, values.astype(np.uint8)
    elif kind != "M":
        if values.dtype.itemsize < 4 or values.dtype.itemsize == 4 and kind == "i":
            add, data = lib.molap_builder_add_i32, values.astype(np.int32)
        else:
            if kind == "u" and rows:
                _check_i64(name, 0, int(values.max()))
            add, data = lib.molap_builder_add_i64, values.astype(np.int64)
    else:
        unit = _unit(values.dtype, np)
        # the years 1 to 9999, as Python has them (NumPy does not tell when microseconds do not fit in 64 bits); the
        # units below the microsecond have fewer
        if rows and unit in _DAY_UNITS + ("h", "m", "s", "ms", "us"):
            first, end = np.array(["0001-01-01", "10000-01-01"], dtype="datetime64[D]").astype(values.dtype)
            if values.min() < first or values.max() >= end:
                raise MolapError(f"Column '{name}' has a date that is not of the years 1 to 9999")
        days = unit in _DAY_UNITS
        add = lib.molap_builder_add_date if days else lib.molap_builder_add_datetime
        if values.dtype == np.dtype("datetime64[ns]"):  # NumPy's own conversion wraps round at pandas' Timestamp.min
            data = values.astype("datetime64[ns]").view(np.int64) // 1000
        else:
            data = values.astype("datetime64[D]" if days else "datetime64[us]").view(np.int64)
        data = data.astype(np.int32 if days else np.int64)
    data = np.ascontiguousarray(data)
    validity = np.ascontiguousarray(~nulls, dtype=np.uint8) if nulls.any() else None
    keep += [data, validity]
    check_status(add(builder, key, data.ctypes.data, None if validity is None else validity.ctypes.data))
