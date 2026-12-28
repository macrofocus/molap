# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Sorting rows."""
import molap


def test_sort_by():
    sales = molap.read_csv("sales.csv")
    # tag::sort-by[]
    by_city = sales.sort("city")
    by_city_then_units = sales.sort("city", "units")
    top_sellers = sales.sort("units", descending=True).head(3)
    # end::sort-by[]
    assert by_city["city"][0] == "Basel"
    assert top_sellers["units"] == [10, 8, 7]
    assert by_city_then_units["units"][:2] == [2, 8]


def test_mixed():
    sales = molap.read_csv("sales.csv")
    # tag::sort-dsl[]
    # region ascending, then units descending
    sorted_ = sales.sort(["region", "units"], descending=[False, True])
    # end::sort-dsl[]
    assert sorted_["region"][:4] == ["Central", "Central", "Central", "East"]
    assert sorted_["units"][:3] == [4, 3, 1]
