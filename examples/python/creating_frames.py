# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Creating frames: from rows, from columns, from NumPy arrays, from CSV."""
import molap


def test_from_values():
    # tag::from-values[]
    cities = molap.from_records([
        {"city": "Zurich", "population": 443_037, "area": 87.88},
        {"city": "Geneva", "population": 209_061, "area": 15.93},
        {"city": "Basel", "population": 177_571, "area": 23.91},
    ])
    # end::from-values[]
    assert cities.shape == (3, 3)
    assert cities.schema == {"city": "str", "population": "i32", "area": "f64"}
    assert cities["population"][1] == 209_061


def test_from_columns():
    # tag::from-columns[]
    cities = molap.DataFrame({
        "city": ["Zurich", "Geneva", "Basel"],
        "population": [443_037, 209_061, 177_571],
        "area": [87.88, 15.93, 23.91],
    })
    # end::from-columns[]
    assert cities.columns == ["city", "population", "area"]
    assert cities["area"][2] == 23.91


def test_missing():
    # tag::builder[]
    cities = molap.from_dict({
        "city": ["Zurich", "Geneva", "Basel"],
        "population": [443_037, 209_061, 177_571],
        "area": [87.88, 15.93, None],        # a missing value
    })
    # end::builder[]
    assert cities.height == 3
    assert cities["area"][2] is None


def test_from_numpy():
    # tag::from-numpy[]
    import numpy as np

    readings = molap.from_dict({
        "sensor": np.arange(1_000, dtype=np.int32),
        "value": np.random.default_rng(42).random(1_000),
    })
    print(readings.dtypes)                  # ['i32', 'f64']
    # end::from-numpy[]
    assert readings.dtypes == ["i32", "f64"]
    assert readings.height == 1_000


def test_from_csv():
    # tag::from-csv[]
    sales = molap.read_csv("sales.csv")
    print(sales.columns)                    # ['date', 'region', 'city', 'product', 'units', 'price']
    print(sales.height)                     # 12
    # end::from-csv[]
    assert sales.height == 12
    assert sales.columns == ["date", "region", "city", "product", "units", "price"]
