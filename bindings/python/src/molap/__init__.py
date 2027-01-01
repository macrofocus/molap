# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
MOLAP for Python: data frames of MOLAP, the data frame library of Macrofocus, through its C library (libmolap).

    import molap

    sales = molap.read_csv("sales.csv")
    big = sales.filter("units >= 5").with_column("revenue", "units * price")
    print(big.group_by("region").agg("sum(revenue)", orders="count()"))
    print(sales.sql("SELECT city, SUM(units) AS units FROM self GROUP BY city ORDER BY units DESC"))
"""
from __future__ import annotations

from typing import Union

from ._lib import MolapError, version
from .frame import DataFrame, GroupBy, PathLike, concat
from .sql import SqlContext

__all__ = [
    "DataFrame",
    "GroupBy",
    "MolapError",
    "SqlContext",
    "concat",
    "from_dict",
    "from_pandas",
    "from_polars",
    "from_records",
    "read_csv",
    "read_json",
    "read_parquet",
    "version",
]

__version__ = "2027.1.0"


def read_csv(source: Union[PathLike, bytes], separator: str = ",") -> DataFrame:
    """A frame of a CSV file, or of CSV text (a string with a line break, or bytes): first line the names."""
    return DataFrame.read_csv(source, separator)


def read_json(source: Union[PathLike, bytes]) -> DataFrame:
    """A frame of a JSON array of objects: a file, or the text itself."""
    return DataFrame.read_json(source)


def read_parquet(source: Union[PathLike, bytes]) -> DataFrame:
    """A frame of a Parquet file, or of its bytes."""
    return DataFrame.read_parquet(source)


from_dict = DataFrame.from_dict
from_records = DataFrame.from_records
from_pandas = DataFrame.from_pandas
from_polars = DataFrame.from_polars
