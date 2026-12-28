# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Missing values: nulls, NaN, dropping and filling."""
import math

import pytest

import molap


@pytest.fixture
def readings():
    # tag::data[]
    readings = molap.DataFrame({
        "station": ["Zurich", "Bern", "Basel", "Geneva"],
        "temperature": [3.5, None, float("nan"), 6.0],
        "rain": [1.2, 0.0, None, 2.4],
    })
    # end::data[]
    return readings


def test_drop(readings):
    # tag::drop[]
    with_temperature = readings.drop_nulls("temperature")   # Basel's NaN kept: NaN is a number
    complete = readings.drop_nulls()                         # a null in any column: dropped
    # end::drop[]
    assert with_temperature.height == 3
    assert complete["station"] == ["Zurich", "Geneva"]


def test_fill(readings):
    # tag::fill[]
    zeros = readings.fill_null(0.0, subset="rain")
    filled = readings.fill_null({"temperature": 4.75, "rain": 0.0})
    # end::fill[]
    assert zeros["rain"][2] == 0.0
    temperatures = filled["temperature"]
    assert temperatures[:2] == [3.5, 4.75] and math.isnan(temperatures[2]) and temperatures[3] == 6.0


def test_statistics(readings):
    # tag::statistics-skip[]
    # aggregations leave the nulls out; NaN is a number, which makes them NaN
    totals = readings.agg(rain="sum(rain)", temperature="mean(temperature)", measured="count()")
    print(totals.to_dicts())                    # [{'rain': 3.6, 'temperature': nan, 'measured': 4}]
    print(readings.describe()["nulls"])         # [0, 1, 1]: the nulls of each column
    # end::statistics-skip[]
    row = totals.to_dicts()[0]
    assert row["rain"] == pytest.approx(3.6)
    assert math.isnan(row["temperature"])
    assert readings.describe()["nulls"] == [0, 1, 1]
