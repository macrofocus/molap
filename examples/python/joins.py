# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Joins: inner, left, full, semi and anti; keys of other names; columns in both frames."""
import pytest

import molap


@pytest.fixture
def sales():
    return molap.read_csv("sales.csv")


@pytest.fixture
def cantons():
    # tag::cantons[]
    cantons = molap.DataFrame({
        "city": ["Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Winterthur"],
        "canton": ["ZH", "GE", "BE", "VD", "BS", "ZH"],
    })
    # end::cantons[]
    return cantons


def test_inner_left(sales, cantons):
    # tag::inner-left[]
    inner = sales.join(cantons, on="city")              # Lucerne is not in the cantons: its sale left out
    left = sales.join(cantons, on="city", how="left")   # every sale, the canton of Lucerne null
    full = sales.join(cantons, on="city", how="full")   # and Winterthur, without sales
    # end::inner-left[]
    assert inner.height == 11
    assert left.height == 12
    assert full.height == 13
    assert left["canton"][9] is None


def test_semi_anti(sales, cantons):
    # tag::semi-anti[]
    in_cantons = sales.join(cantons, on="city", how="semi")   # the sales of a city in the cantons
    elsewhere = sales.join(cantons, on="city", how="anti")    # the others
    # end::semi-anti[]
    assert in_cantons.height == 11
    assert elsewhere["city"] == ["Lucerne"]


def test_keys(sales):
    # tag::join-keys[]
    towns = molap.DataFrame({"town": ["Zurich", "Basel"], "lake": ["Lake Zurich", "none"]})
    with_lake = sales.join(towns, left_on="city", right_on="town")
    # end::join-keys[]
    assert with_lake.height == 5


def test_collisions(sales):
    # tag::collisions[]
    targets = molap.DataFrame({"city": ["Zurich", "Geneva"], "units": [20, 15]})
    # a column in both frames (other than the key) gets a suffix
    vs_target = sales.join(targets, on="city", suffix="_target")
    # end::collisions[]
    assert vs_target.columns == ["date", "region", "city", "product", "units", "price", "units_target"]
    assert vs_target["units_target"][0] == 20
