# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Selecting columns and rows, filtering with expressions."""
import molap


def sales():
    return molap.read_csv("sales.csv")


def test_columns():
    sales = molap.read_csv("sales.csv")
    # tag::select-columns[]
    slim = sales.select("city", "units")
    no_date = sales.drop("date")
    renamed = sales.rename({"units": "quantity"})
    also_slim = sales[["city", "units"]]
    # end::select-columns[]
    assert slim.columns == ["city", "units"]
    assert no_date.width == 5
    assert renamed.columns[4] == "quantity"
    assert also_slim == slim


def test_rows():
    sales = molap.read_csv("sales.csv")
    # tag::rows[]
    first_three = sales.head(3)
    last_two = sales.tail(2)
    skip_ten = sales.slice(10)
    some = sales.slice(4, 3)                 # 3 rows from the fifth
    print(sales["city"][0])                 # Zurich
    # end::rows[]
    assert first_three.height == 3
    assert last_two["date"] == ["2026-02-09", "2026-02-09"]
    assert skip_ten.height == 2
    assert some["city"] == ["Lausanne", "Zurich", "Bern"]


def test_filter():
    sales = molap.read_csv("sales.csv")
    # tag::filter[]
    zurich = sales.filter("city = 'Zurich'")
    big_orders = sales.filter("units >= 5 AND product <> 'Laptop'")
    # end::filter[]
    assert zurich.height == 3
    assert big_orders["units"] == [10, 7, 5, 6, 8]


def test_distinct():
    sales = molap.read_csv("sales.csv")
    # tag::xs[]
    zurich_phones = sales.filter("city = 'Zurich' AND product = 'Phone'")
    products = sales.unique("product")      # the first row of each product
    # end::xs[]
    assert zurich_phones["units"] == [7]
    assert products["product"] == ["Laptop", "Phone", "Tablet"]


def test_values():
    sales = molap.read_csv("sales.csv")
    # tag::values[]
    cities = sales["city"]                  # a list: ['Zurich', 'Geneva', …]
    units = sales.to_numpy("units")         # a NumPy array of int32
    rows = sales.head(2).to_dicts()         # [{'date': '2026-01-05', 'region': 'East', …}, …]
    # end::values[]
    assert cities[:2] == ["Zurich", "Geneva"]
    assert units.sum() == 55
    assert rows[1]["city"] == "Geneva"
