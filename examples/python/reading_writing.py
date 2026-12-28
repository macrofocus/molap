# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Reading and writing CSV, JSON and Parquet."""
import molap


def test_csv():
    # tag::csv[]
    sales = molap.read_csv("sales.csv")
    semicolons = molap.read_csv("city;units\nZurich;3\nBern;4\n", separator=";")

    text = sales.select("city", "units").head(2).write_csv()
    # city,units
    # Zurich,3
    # Geneva,10
    sales.write_csv("copy.csv")
    # end::csv[]
    assert semicolons.height == 2
    assert text.replace("\r\n", "\n") == "city,units\nZurich,3\nGeneva,10\n"
    assert molap.read_csv("copy.csv") == sales


def test_json():
    sales = molap.read_csv("sales.csv")
    # tag::json[]
    json = sales.select("city", "units").head(2).write_json()
    # [{"city":"Zurich","units":3},{"city":"Geneva","units":10}]

    back = molap.read_json(json)
    # end::json[]
    assert "".join(json.split()) == '[{"city":"Zurich","units":3},{"city":"Geneva","units":10}]'
    assert back["units"] == [3, 10]


def test_parquet():
    sales = molap.read_csv("sales.csv")
    # tag::parquet[]
    sales.write_parquet("sales.parquet")
    back = molap.read_parquet("sales.parquet")

    data = sales.to_parquet()               # the bytes of a Parquet file
    again = molap.read_parquet(data)
    # end::parquet[]
    assert back == sales
    assert again == sales
    assert data[:4] == b"PAR1"
