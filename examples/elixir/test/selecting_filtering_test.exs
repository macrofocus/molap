# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule SelectingFilteringTest do
  use Examples.Case

  setup do
    {:ok, sales: Molap.read_csv!("sales.csv")}
  end

  test "columns", %{sales: sales} do
    # tag::select-columns[]
    slim = Molap.select!(sales, ["city", "units"])
    no_date = Molap.drop!(sales, "date")
    renamed = Molap.rename!(sales, units: "quantity")
    # end::select-columns[]
    assert Molap.names(slim) == ["city", "units"]
    assert Molap.width(no_date) == 5
    assert Molap.names(renamed) |> Enum.at(4) == "quantity"
  end

  test "rows", %{sales: sales} do
    # tag::rows[]
    first_three = Molap.head!(sales, 3)
    last_two = Molap.tail!(sales, 2)
    skip_ten = Molap.slice!(sales, 10, 5)              # from row 10, at most 5 rows
    city = sales |> Molap.column!("city") |> hd()      # "Zurich"
    # end::rows[]
    assert Molap.height(first_three) == 3
    assert Molap.column!(last_two, "city") == ["Lausanne", "Basel"]
    assert Molap.height(skip_ten) == 2
    assert city == "Zurich"
  end

  test "filter", %{sales: sales} do
    # tag::filter[]
    zurich = Molap.filter!(sales, "city = 'Zurich'")
    big_orders = Molap.filter!(sales, "units >= 5 AND product != 'Laptop'")
    february = Molap.filter!(sales, "date >= '2026-02-01'")      # ISO dates compare as text
    # end::filter[]
    assert Molap.height(zurich) == 3
    assert Molap.column!(big_orders, "units") == [10, 7, 5, 6, 8]
    assert Molap.height(february) == 4
  end

  test "unique", %{sales: sales} do
    # tag::unique[]
    products = Molap.unique!(sales, "product")              # the first row of each product
    places = Molap.unique!(sales, ["region", "city"])
    # end::unique[]
    assert Molap.column!(products, "product") == ["Laptop", "Phone", "Tablet"]
    assert Molap.height(places) == 6
  end

  test "pipes", %{sales: sales} do
    # tag::pipe[]
    # each function takes a frame or {:ok, frame} and returns {:ok, frame} or {:error, message}
    {:ok, top} =
      sales
      |> Molap.filter("units > 4")
      |> Molap.group_by(["region"], ["sum(units) as units"])
      |> Molap.sort("units", descending: true)

    # the first error passes through to the end
    {:error, message} = sales |> Molap.filter("unit > 4") |> Molap.select(["city"])
    # end::pipe[]
    assert Molap.column!(top, "region") == ["West", "East", "North"]
    assert message =~ "unit"
  end
end
