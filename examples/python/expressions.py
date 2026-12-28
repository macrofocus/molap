# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""MOLAP's expression language, in filters and computed columns."""
import pytest

import molap


def test_expression_columns():
    sales = molap.read_csv("sales.csv")
    # tag::expression-columns[]
    df = sales.with_columns(
        revenue="units * price",
        size="IF units >= 5 THEN 'large' ELSE 'small'",
        label="UPPER(LEFT(city, 3)) + '-' + product",
    )
    print(df["revenue"][0])                 # 3600.0
    print(df["size"][1])                    # large
    print(df["label"][0])                   # ZUR-Laptop
    # end::expression-columns[]
    assert df["revenue"][0] == 3600.0
    assert df["size"][1] == "large"
    assert df["label"][0] == "ZUR-Laptop"
    assert df.dtype("revenue") == "f64" and df.dtype("size") == "str"


def test_operators():
    sales = molap.read_csv("sales.csv")
    # tag::operators[]
    df = sales.with_columns(
        discounted="ROUND(price * 0.9)",
        eastern_big="region = 'East' AND units > 4",
        power="2 ^ 10 + (7 % 4)",
        row="ROW() + 1",                    # the position of the row, from 0
    )
    # end::operators[]
    assert df["discounted"][0] == 1080.0
    assert df["eastern_big"][:6] == [False, False, True, False, False, True]
    assert df["power"][0] == 1027
    assert df["row"][11] == 12


def test_field_names():
    sales = molap.read_csv("sales.csv")
    # tag::field-names[]
    df = (
        sales.rename({"price": "unit price"})
        # a name with spaces, or one that clashes with a keyword, in brackets
        .with_column("revenue", "units * [unit price]")
        # a computed column can use another
        .with_column("big", "revenue > 5000")
    )
    big = df.filter("big")
    # end::field-names[]
    assert big["units"] == [10, 8]


def test_errors():
    sales = molap.read_csv("sales.csv")
    # tag::parse-errors[]
    try:
        sales.filter("units * * price")
    except molap.MolapError as error:
        print(error)                        # Unexpected '*' (at position 8 in "units * * price")
    # end::parse-errors[]
    with pytest.raises(molap.MolapError, match="position 8"):
        sales.filter("units * * price")
    with pytest.raises(molap.MolapError, match="Unknown column 'cost'"):
        sales.with_column("total", "cost * 2")
