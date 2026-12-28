# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule SortingTest do
  use Examples.Case

  setup do
    {:ok, sales: Molap.read_csv!("sales.csv")}
  end

  test "by columns", %{sales: sales} do
    # tag::sort-by[]
    by_city = Molap.sort!(sales, "city")
    by_city_then_units = Molap.sort!(sales, ["city", "units"])
    top_sellers = sales |> Molap.sort("units", descending: true) |> Molap.head!(3)
    # end::sort-by[]
    assert Molap.column!(by_city, "city") |> hd() == "Basel"
    assert Molap.column!(top_sellers, "units") == [10, 8, 7]
    assert Molap.column!(by_city_then_units, "units") |> Enum.take(2) == [2, 8]
  end

  test "directions", %{sales: sales} do
    # tag::sort-dsl[]
    sorted = Molap.sort!(sales, ["region", "units"], descending: [false, true])
    # end::sort-dsl[]
    assert Molap.column!(sorted, "region") |> Enum.take(4) == ["Central", "Central", "Central", "East"]
    assert Molap.column!(sorted, "units") |> Enum.take(4) == [4, 3, 1, 7]
  end
end
