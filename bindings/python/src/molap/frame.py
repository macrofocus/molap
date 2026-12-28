# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""MOLAP's DataFrame for Python: a handle to a frame of the C library, released when no longer referenced."""
from __future__ import annotations

import ctypes
import datetime as _dt
import math
import os
import weakref
from pathlib import Path
from typing import TYPE_CHECKING, Any, Dict, Iterable, Iterator, List, Mapping, Optional, Sequence, Tuple, Union

from ._lib import MolapError, check_frame, check_status, encode, lib, string_array, take_string

if TYPE_CHECKING:  # pragma: no cover
    import numpy
    import pandas
    import polars

PathLike = Union[str, "os.PathLike[str]"]
Columns = Union[str, Sequence[str], None]

_FLOAT_TYPES = {"f64", "f32"}
_INT32_TYPES = {"i32", "i16", "i8"}
_INT_TYPES = _INT32_TYPES | {"i64"}
_DATETIME_TYPES = {"datetime", "instant"}
_TEMPORAL_TYPES = {"date"} | _DATETIME_TYPES

_EPOCH_DATE = _dt.date(1970, 1, 1)
_EPOCH = _dt.datetime(1970, 1, 1)
_MICROSECOND = _dt.timedelta(microseconds=1)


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


def _numpy() -> Any:
    try:
        import numpy
    except ImportError:  # pragma: no cover - numpy is optional
        return None
    return numpy


def _is_text(source: str) -> bool:
    return "\n" in source or "\r" in source


class DataFrame:
    """
    A data frame of MOLAP: columns named by strings, rows by their position.

    Every operation returns a new frame and leaves this one as it was; filters, sorts and computed columns are views of
    their source where MOLAP has them, :meth:`collect` makes a copy held in columns. Expressions are in MOLAP's
    language: ``"price > 100 AND city = 'Zurich'"``, ``"units * price"``, ``"IF units >= 5 THEN 'large' ELSE 'small'"``.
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
        its text.
        """
        lengths = {len(v) for v in data.values()}
        if len(lengths) > 1:
            raise MolapError(f"The columns have different lengths: {sorted(lengths)}")
        rows = lengths.pop() if lengths else 0
        builder = lib.molap_builder_new(rows)
        keep: List[Any] = []
        try:
            for name, values in data.items():
                _add_column(builder, str(name), values, rows, keep)
        except BaseException:
            lib.molap_builder_free(builder)
            raise
        return cls._wrap(lib.molap_builder_finish(builder))

    @classmethod
    def from_records(cls, rows: Sequence[Mapping[str, Any]]) -> "DataFrame":
        """A frame of a list of dicts, a row each (the columns those of the first row, then any new ones)."""
        names: Dict[str, None] = {}
        for r in rows:
            for k in r:
                names.setdefault(k, None)
        return cls.from_dict({n: [r.get(n) for r in rows] for n in names})

    @classmethod
    def from_pandas(cls, df: "pandas.DataFrame") -> "DataFrame":
        """A frame of a pandas DataFrame (its index left out)."""
        import pandas as pd

        data: Dict[str, Any] = {}
        for name in df.columns:
            series = df[name]
            if series.isna().any():
                data[str(name)] = [None if pd.isna(v) else v for v in series.tolist()]
            elif series.dtype.kind in "fiub" or (series.dtype.kind == "M" and getattr(series.dtype, "tz", None) is None):
                data[str(name)] = series.to_numpy()
            else:
                data[str(name)] = series.tolist()
        return cls.from_dict(data)

    @classmethod
    def from_polars(cls, df: "polars.DataFrame") -> "DataFrame":
        """A frame of a Polars DataFrame."""
        data: Dict[str, Any] = {}
        for name in df.columns:
            series = df[name]
            if series.dtype.is_numeric() and series.null_count() == 0:
                data[name] = series.to_numpy()
            else:
                data[name] = series.to_list()
        return cls.from_dict(data)

    @classmethod
    def read_csv(cls, source: Union[PathLike, bytes], separator: str = ",") -> "DataFrame":
        """A frame of a CSV file, or of CSV text (a string with a line break, or bytes): first line the names."""
        sep = encode(separator)
        if len(sep) != 1:
            raise MolapError("The separator must be one ASCII character")
        if isinstance(source, bytes):
            return cls._wrap(lib.molap_read_csv(source, sep))
        if isinstance(source, str) and _is_text(source):
            return cls._wrap(lib.molap_read_csv(encode(source), sep))
        return cls._wrap(lib.molap_read_csv_file(encode(os.fspath(source)), sep))

    @classmethod
    def read_json(cls, source: Union[PathLike, bytes]) -> "DataFrame":
        """A frame of a JSON array of objects: a file, or the text itself (starting with ``[``)."""
        if isinstance(source, bytes):
            return cls._wrap(lib.molap_read_json(source))
        if isinstance(source, str) and source.lstrip().startswith(("[", "{")):
            return cls._wrap(lib.molap_read_json(encode(source)))
        return cls._wrap(lib.molap_read_json(Path(source).read_bytes()))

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
            raw = ctypes.string_at(pointer, offsets[n])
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
        with NaN if the column has nulls), ``bool`` (``object`` with ``None`` if it has nulls), ``datetime64[D]`` for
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
        """A pandas DataFrame of the same columns (integers with nulls become floats with NaN)."""
        import pandas as pd

        return pd.DataFrame({n: self.to_numpy(n) for n in self.columns})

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
        return DataFrame._wrap(lib.molap_head(self._handle, n))

    def tail(self, n: int = 5) -> "DataFrame":
        """The last ``n`` rows."""
        return DataFrame._wrap(lib.molap_tail(self._handle, n))

    def slice(self, offset: int, length: Optional[int] = None) -> "DataFrame":
        """``length`` rows (all the rest if ``None``) from the row at ``offset``."""
        if length is None:
            length = max(0, self.height - offset)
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
        array, count = string_array(_names(subset))
        return DataFrame._wrap(lib.molap_unique(self._handle, array, count))

    def drop_nulls(self, subset: Columns = None) -> "DataFrame":
        """The rows without a null in the ``subset`` columns (in any if ``None``); NaN is not a null."""
        array, count = string_array(_names(subset))
        return DataFrame._wrap(lib.molap_drop_nulls(self._handle, array, count))

    def fill_null(
        self,
        value: Union[bool, int, float, str, Mapping[str, Union[bool, int, float, str]]],
        subset: Columns = None,
    ) -> "DataFrame":
        """
        The nulls replaced by ``value``: in the ``subset`` columns, else in every column of its kind (numbers in the
        numeric columns, booleans in the boolean columns, text in the text columns); a dict gives a value per column.
        A number takes the type of its column: ``2.0`` fills an integer column with 2, ``2.5`` raises a MolapError.
        """
        if isinstance(value, Mapping):
            fills = dict(value)
        else:
            names = _names(subset)
            if not names:
                if isinstance(value, bool):
                    kinds = {"bool"}
                elif isinstance(value, str):
                    kinds = {"str"}
                else:
                    kinds = _FLOAT_TYPES | _INT_TYPES
                names = [n for n, t in self.schema.items() if t in kinds]
            fills = {n: value for n in names}
        frame = self
        for name, v in fills.items():
            key = encode(name)
            if isinstance(v, bool):  # before int: a bool is an int in Python
                handle = lib.molap_fill_null_bool(frame._handle, key, 1 if v else 0)
            elif isinstance(v, int):
                handle = lib.molap_fill_null_i64(frame._handle, key, v)
            elif isinstance(v, float):
                handle = lib.molap_fill_null_f64(frame._handle, key, v)
            elif isinstance(v, str):
                handle = lib.molap_fill_null_str(frame._handle, key, encode(v))
            else:
                np = _numpy()
                if np is not None and isinstance(v, np.bool_):
                    handle = lib.molap_fill_null_bool(frame._handle, key, 1 if v else 0)
                elif np is not None and isinstance(v, np.integer):
                    handle = lib.molap_fill_null_i64(frame._handle, key, int(v))
                elif np is not None and isinstance(v, np.floating):
                    handle = lib.molap_fill_null_f64(frame._handle, key, float(v))
                else:
                    raise MolapError(f"fill_null takes a bool, a number or a str, not {type(v).__name__}")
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
        """The columns renamed, ``{"old": "new"}``."""
        frame = self
        for old, new in mapping.items():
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
        values, value_count = string_array(_names(value_vars))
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
        return take_string(lib.molap_to_text(self._handle, max_rows))

    def __repr__(self) -> str:
        return self.to_text()

    def __str__(self) -> str:
        return self.to_text()

    def __eq__(self, other: object) -> bool:
        """Equal if the same columns, types and values (NaN equal to NaN)."""
        if not isinstance(other, DataFrame):
            return NotImplemented
        if self.schema != other.schema or self.height != other.height:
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

_I32_MIN, _I32_MAX = -(2**31), 2**31 - 1


def _add_column(builder: int, name: str, values: Any, rows: int, keep: List[Any]) -> None:
    np = _numpy()
    key = encode(name)
    if np is not None and isinstance(values, np.ndarray):
        _add_numpy(builder, key, values, rows, keep, np)
        return
    values = list(values)
    present = [v for v in values if v is not None]
    nulls = len(present) != len(values)
    validity = (ctypes.c_uint8 * rows)(*[0 if v is None else 1 for v in values]) if nulls else None
    keep.append(validity)
    if present and all(isinstance(v, bool) for v in present):
        data = (ctypes.c_uint8 * rows)(*[1 if v else 0 for v in values])
        keep.append(data)
        check_status(lib.molap_builder_add_bool(builder, key, data, validity))
    elif present and all(isinstance(v, int) and not isinstance(v, bool) for v in present):
        if all(_I32_MIN <= v <= _I32_MAX for v in present):
            data = (ctypes.c_int32 * rows)(*[0 if v is None else v for v in values])
            keep.append(data)
            check_status(lib.molap_builder_add_i32(builder, key, data, validity))
        else:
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


def _text(v: Any) -> str:
    if isinstance(v, (_dt.date, _dt.datetime, _dt.time)):
        return v.isoformat()
    return str(v)


def _add_numpy(builder: int, key: bytes, values: Any, rows: int, keep: List[Any], np: Any) -> None:
    kind = values.dtype.kind
    if kind == "f":
        data = np.ascontiguousarray(values, dtype=np.float64)
        keep.append(data)
        check_status(lib.molap_builder_add_f64(builder, key, data.ctypes.data, None))
    elif kind in "iu":
        if values.dtype.itemsize <= 4 and not (kind == "u" and values.dtype.itemsize == 4):
            data = np.ascontiguousarray(values, dtype=np.int32)
            keep.append(data)
            check_status(lib.molap_builder_add_i32(builder, key, data.ctypes.data, None))
        else:
            data = np.ascontiguousarray(values, dtype=np.int64)
            keep.append(data)
            check_status(lib.molap_builder_add_i64(builder, key, data.ctypes.data, None))
    elif kind == "b":
        data = np.ascontiguousarray(values, dtype=np.uint8)
        keep.append(data)
        check_status(lib.molap_builder_add_bool(builder, key, data.ctypes.data, None))
    elif kind == "M":
        unit = np.datetime_data(values.dtype)[0]
        nat = np.isnat(values)
        validity = None
        if nat.any():
            validity = np.ascontiguousarray(~nat, dtype=np.uint8)
            keep.append(validity)
        if unit in ("Y", "M", "W", "D"):
            data = np.ascontiguousarray(values.astype("datetime64[D]").view(np.int64), dtype=np.int32)
            add = lib.molap_builder_add_date
        else:
            data = np.ascontiguousarray(values.astype("datetime64[us]").view(np.int64))
            add = lib.molap_builder_add_datetime
        if validity is not None:
            data[nat] = 0
        keep.append(data)
        check_status(add(builder, key, data.ctypes.data, None if validity is None else validity.ctypes.data))
    elif kind == "O":  # Python objects (dates, text…), NaN a null
        items = [None if isinstance(v, float) and math.isnan(v) else v for v in values.tolist()]
        _add_column(builder, key.decode("utf-8"), items, rows, keep)
    else:
        items = values.tolist()
        texts = (ctypes.c_char_p * rows)(
            *[None if v is None or (isinstance(v, float) and math.isnan(v)) else encode(_text(v)) for v in items]
        )
        keep.append(texts)
        check_status(lib.molap_builder_add_str(builder, key, texts))
