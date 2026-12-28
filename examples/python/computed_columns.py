# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Computed columns: added, several at once, replaced."""
import molap


def test_add():
    sales = molap.read_csv("sales.csv")
    # tag::add-computed[]
    with_revenue = sales.with_column("revenue", "units * price")
    print(sum(with_revenue["revenue"]))     # 37600.0
    # end::add-computed[]
    assert sum(with_revenue["revenue"]) == 37_600.0
    assert with_revenue.dtype("revenue") == "f64"


def test_several():
    sales = molap.read_csv("sales.csv")
    # tag::add-several[]
    df = sales.with_columns(
        revenue="units * price",
        label="product + ' in ' + city",
        vat="revenue * 0.081",              # a later column may use an earlier one
    )
    # end::add-several[]
    assert df["label"][0] == "Laptop in Zurich"
    assert round(df["vat"][0], 6) == 291.6


def test_replace():
    sales = molap.read_csv("sales.csv")
    # tag::insert-replace[]
    doubled = sales.with_column("units", "units * 2")       # replaces the column, in its place
    cents = sales.with_column("cents", "price * 100").drop("price")
    # end::insert-replace[]
    assert doubled.columns == sales.columns
    assert doubled["units"][0] == 6
    assert cents["cents"][0] == 120_000.0
