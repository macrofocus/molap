# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Statistics: aggregations over a column, describe, value counts."""
import pytest

import molap


def test_column_statistics():
    sales = molap.read_csv("sales.csv")
    # tag::column-statistics[]
    stats = sales.agg(
        total="sum(units)",                 # 55
        mean="mean(units)",                 # 4.583…
        median="median(units)",             # 4.0
        cheapest="min(price)",              # 480.0
        dearest="max(price)",               # 1200.0
        std="std(units)",                   # the sample standard deviation
    )
    # end::column-statistics[]
    row = stats.to_dicts()[0]
    assert row["total"] == 55
    assert row["mean"] == pytest.approx(4.583333, rel=1e-6)
    assert row["median"] == 4.0
    assert row["cheapest"] == 480.0 and row["dearest"] == 1200.0
    assert row["std"] == pytest.approx(2.7122, rel=1e-4)


def test_describe():
    sales = molap.read_csv("sales.csv")
    # tag::describe[]
    summary = sales.describe()
    # a row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max
    # end::describe[]
    assert summary.columns == ["name", "type", "count", "unique", "nulls", "top", "freq", "mean", "std", "min", "p25", "median", "p75", "max"]
    assert summary.height == 6
    assert summary["median"][4] == 4.0


def test_value_counts():
    sales = molap.read_csv("sales.csv")
    # tag::value-counts[]
    products = sales.value_counts("product")
    # product | count
    # Phone   | 5
    # Laptop  | 4
    # Tablet  | 3
    # end::value-counts[]
    assert products.columns == ["product", "count"]
    assert products["count"] == [5, 4, 3]
