# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""MOLAP with NumPy, pandas and Polars."""
import molap


def test_numpy():
    sales = molap.read_csv("sales.csv")
    # tag::numpy[]
    import numpy as np

    prices = sales.to_numpy("price")                 # float64, NaN where null
    units = sales.to_numpy("units")                  # int32 (float64 with NaN if it has nulls)
    revenue = molap.from_dict({"revenue": prices * units})
    # end::numpy[]
    assert prices.dtype == np.float64 and units.dtype == np.int32
    assert revenue.agg("sum(revenue)")["revenue"] == [37_600.0]


def test_pandas():
    sales = molap.read_csv("sales.csv")
    # tag::pandas[]
    import pandas as pd

    pdf = sales.filter("region = 'West'").to_pandas()     # a pandas DataFrame
    back = molap.from_pandas(pdf)                          # and back
    from_pandas = molap.from_pandas(pd.DataFrame({"city": ["Zurich", "Bern"], "units": [3, 4]}))
    # end::pandas[]
    assert list(pdf["units"]) == [10, 2, 6, 4]
    assert back.columns == sales.columns
    assert from_pandas.schema == {"city": "str", "units": "i64"}


def test_polars():
    sales = molap.read_csv("sales.csv")
    # tag::polars[]
    import polars as pl

    pldf = sales.group_by("region").agg("sum(units)").to_polars()   # a Polars DataFrame
    back = molap.from_polars(pldf.filter(pl.col("units") > 9))
    # end::polars[]
    assert pldf["units"].to_list() == [15, 22, 8, 10]
    assert back["region"] == ["East", "West", "North"]
