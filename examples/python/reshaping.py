# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Reshaping: pivot, melt, concatenation."""
import molap


def test_pivot():
    sales = molap.read_csv("sales.csv")
    # tag::pivot[]
    # a row per region, a column per product, the units sold
    wide = sales.pivot(index="region", columns="product", values="units")
    # region  | Laptop | Phone | Tablet
    # East    | 3      | 7     | 5
    # West    | 2      | 14    | 6
    # Central | 1      | 3     | 4
    # North   | 2      | 8     |
    counts = sales.pivot(index="region", columns="product", values="units", aggregate="count")
    # end::pivot[]
    assert wide.columns == ["region", "Laptop", "Phone", "Tablet"]
    assert wide["Phone"] == [7.0, 14.0, 3.0, 8.0]
    assert wide["Tablet"][3] is None
    assert counts["Laptop"] == [1, 1, 1, 1]


def test_melt():
    # tag::gather[]
    wide = molap.from_records([
        {"city": "Zurich", "2025": 10, "2026": 12},
        {"city": "Bern", "2025": 4, "2026": 6},
    ])
    long = wide.melt("city", ["2025", "2026"], variable_name="year", value_name="units")
    # city   | year | units
    # Zurich | 2025 | 10
    # Zurich | 2026 | 12
    # Bern   | 2025 | 4
    # Bern   | 2026 | 6
    # end::gather[]
    assert long.columns == ["city", "year", "units"]
    assert long["units"] == [10, 12, 4, 6]


def test_concat():
    # tag::concat[]
    january = molap.DataFrame({"city": ["Zurich"], "units": [15]})
    february = molap.DataFrame({"city": ["Basel"], "units": [10]})
    march = molap.DataFrame({"city": ["Bern"], "price": [480.0]})
    both = molap.concat([january, february])       # the rows of one after the other
    all_three = january.concat(february, march)    # null where a frame lacks a column
    # end::concat[]
    assert both["city"] == ["Zurich", "Basel"]
    assert all_three.columns == ["city", "units", "price"]
    assert all_three["units"] == [15, 10, None]
