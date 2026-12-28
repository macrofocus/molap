# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Grouping and aggregation."""
import molap


def test_simple():
    sales = molap.read_csv("sales.csv")
    # tag::group-sum[]
    units_by_region = sales.group_by("region").agg("sum(units)")
    # region  | units
    # East    | 15
    # West    | 22
    # Central | 8
    # North   | 10
    # end::group-sum[]
    assert units_by_region["region"] == ["East", "West", "Central", "North"]
    assert units_by_region["units"] == [15, 22, 8, 10]


def test_aggregate():
    sales = molap.read_csv("sales.csv")
    # tag::group-aggregate[]
    summary = sales.group_by("product").agg(
        "sum(units)",
        "mean(price) as average price",
        "count() as orders",
        "n_unique(city) as cities",
        "median(units) as median units",
    )
    # end::group-aggregate[]
    assert summary.columns == ["product", "units", "average price", "orders", "cities", "median units"]
    assert summary["product"] == ["Laptop", "Phone", "Tablet"]
    assert summary["orders"] == [4, 5, 3]


def test_named():
    sales = molap.read_csv("sales.csv")
    # tag::group-named[]
    per_city = sales.group_by("city").agg(orders="count()", largest="max(units)", revenue="sum(price)")
    totals = sales.agg(units="sum(units)", orders="count()")   # one row, over all the rows
    # end::group-named[]
    assert per_city.columns == ["city", "orders", "largest", "revenue"]
    assert per_city["largest"] == [7, 10, 4, 4, 8, 3]
    assert totals.to_dicts() == [{"units": 55, "orders": 12}]


def test_several_keys():
    sales = molap.read_csv("sales.csv")
    # tag::group-keys[]
    by_region_and_product = sales.group_by("region", "product").agg("sum(units)")
    orders = sales.group_by("city").count()                     # a column "count"
    largest_first = orders.sort("count", descending=True)
    # end::group-keys[]
    assert by_region_and_product.columns == ["region", "product", "units"]
    assert by_region_and_product.height == 11
    assert largest_first["count"] == [3, 2, 2, 2, 2, 1]
    assert largest_first["city"][0] == "Zurich"
