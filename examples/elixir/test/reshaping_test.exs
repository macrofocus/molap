# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule ReshapingTest do
  use Examples.Case

  setup do
    {:ok, sales: Molap.read_csv!("sales.csv")}
  end

  test "pivot", %{sales: sales} do
    # tag::pivot[]
    # a row per region, a column per product, the units sold
    wide = Molap.pivot!(sales, "region", "product", "units")
    # region  | Laptop | Phone | Tablet
    # East    | 3      | 7     | 5
    # West    | 2      | 14    | 6
    # Central | 1      | 3     | 4
    # North   | 2      | 8     |
    counts = Molap.pivot!(sales, "region", "product", "units", aggregate: :count)
    # end::pivot[]
    assert Molap.names(wide) == ["region", "Laptop", "Phone", "Tablet"]
    assert Molap.column!(wide, "Phone") == [7.0, 14.0, 3.0, 8.0]
    assert Molap.column!(wide, "Tablet") |> Enum.at(3) == nil
    assert Molap.column!(counts, "Laptop") == [1, 1, 1, 1]
  end

  test "gather", %{sales: _} do
    # tag::gather[]
    wide = Molap.new!([{"city", ["Zurich", "Bern"]}, {"2025", [10, 4]}, {"2026", [12, 6]}])
    long = Molap.melt!(wide, "city", variable_name: "year", value_name: "units")
    # city   | year | units
    # Zurich | 2025 | 10
    # Zurich | 2026 | 12
    # Bern   | 2025 | 4
    # Bern   | 2026 | 6
    # end::gather[]
    assert Molap.names(long) == ["city", "year", "units"]
    assert Molap.column!(long, "units") == [10, 12, 4, 6]
    assert Molap.column!(long, "year") == ["2025", "2026", "2025", "2026"]
  end

  test "concat", %{sales: _} do
    # tag::concat[]
    january = Molap.new!(city: ["Zurich"], units: [15])
    february = Molap.new!(city: ["Basel"], units: [10], price: [650.0])
    both = Molap.concat!([january, february])     # the rows of one after the other, price nil in January
    # end::concat[]
    assert Molap.height(both) == 2
    assert Molap.names(both) == ["city", "units", "price"]
    assert Molap.column!(both, "price") == [nil, 650.0]
  end
end
