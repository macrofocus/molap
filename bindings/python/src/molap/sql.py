# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""SQL over MOLAP's frames: a context of frames registered under names, queried together."""
from __future__ import annotations

import weakref
from typing import Any, List, Mapping, Optional

from ._lib import MolapError, check_status, encode, last_error, lib, take_string
from .frame import DataFrame


class SqlContext:
    """
    Frames registered under names, the tables of SQL queries::

        with molap.SqlContext(sales=sales, cantons=cantons) as ctx:
            revenue = ctx.execute("SELECT c.canton, SUM(s.units * s.price) AS revenue "
                                  "FROM sales s JOIN cantons c ON s.city = c.city GROUP BY c.canton")

    The queries are SELECTs (joins, WHERE, GROUP BY, HAVING, ORDER BY, LIMIT/OFFSET, UNION/EXCEPT/INTERSECT,
    subqueries in FROM, WITH) translated to MOLAP's operations. The context keeps the frames registered; it is released
    by :meth:`close` (or the end of a ``with`` block), else when it is no longer referenced.
    """

    __slots__ = ("_handle", "_finalizer", "__weakref__")

    def __init__(self, frames: Optional[Mapping[str, DataFrame]] = None, **named: DataFrame) -> None:
        """A context of the ``frames`` (a dict of names and frames) and the frames given by keyword."""
        handle = lib.molap_context_new()
        if not handle:
            raise MolapError(last_error())
        self._handle = handle
        self._finalizer = weakref.finalize(self, lib.molap_context_free, handle)
        self._finalizer.atexit = False
        for name, frame in {**dict(frames or {}), **named}.items():
            self.register(name, frame)

    def _live(self) -> int:
        if not self._finalizer.alive:
            raise MolapError("The SQL context is closed")
        return self._handle

    def register(self, name: str, frame: DataFrame) -> "SqlContext":
        """The ``frame`` as the table ``name`` (replacing a frame of that name); the context, to chain calls."""
        if not isinstance(frame, DataFrame):
            raise TypeError(f"register takes a molap.DataFrame, not {type(frame).__name__}")
        check_status(lib.molap_context_register(self._live(), encode(name), frame._handle))
        return self

    def unregister(self, name: str) -> bool:
        """Removes the table ``name``: whether there was one."""
        result = lib.molap_context_unregister(self._live(), encode(name))
        if result < 0:
            raise MolapError(last_error())
        return result == 1

    def tables(self) -> List[str]:
        """The names of the tables, in the order they were registered."""
        text = take_string(lib.molap_context_tables(self._live()))
        return text.split("\n") if text else []

    def execute(self, query: str) -> DataFrame:
        """The result of the SQL ``query`` on the tables; a query that does not parse or is not supported raises
        a MolapError saying why and where."""
        return DataFrame._wrap(lib.molap_context_execute(self._live(), encode(query)))

    def __contains__(self, name: object) -> bool:
        return isinstance(name, str) and name in self.tables()

    def close(self) -> None:
        """Releases the context (and its hold on the frames); a closed context raises a MolapError when used."""
        self._finalizer()

    @property
    def closed(self) -> bool:
        return not self._finalizer.alive

    def __enter__(self) -> "SqlContext":
        self._live()
        return self

    def __exit__(self, *exc: Any) -> None:
        self.close()

    def __repr__(self) -> str:
        if self.closed:
            return "SqlContext(closed)"
        return f"SqlContext(tables={self.tables()!r})"
