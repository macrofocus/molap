# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule GroupingTest do
  use Examples.Case

  setup do
    {:ok, sales: Molap.read_csv!("sales.csv")}
  end

  test "sum", %{sales: sales} do
    # tag::group-sum[]
    units_by_region = Molap.group_by!(sales, "region", "sum(units)")
    # region  | units
    # East    | 15
    # West    | 22
    # Central | 8
    # North   | 10
    # end::group-sum[]
    assert Molap.to_columns!(units_by_region) == %{"region" => ["East", "West", "Central", "North"], "units" => [15, 22, 8, 10]}
  end

  test "aggregate", %{sales: sales} do
    # tag::group-aggregate[]
    summary =
      Molap.group_by!(sales, "product", [
        "sum(units)",
        "mean(price) as average price",
        "count() as orders",
        "n_unique(city) as cities",
        "median(units) as median units"
      ])
    # end::group-aggregate[]
    assert Molap.names(summary) == ["product", "units", "average price", "orders", "cities", "median units"]
    assert Molap.column!(summary, "product") == ["Laptop", "Phone", "Tablet"]
    assert Molap.column!(summary, "orders") == [4, 5, 3]
    assert Molap.column!(summary, "median units") == [2.0, 7.0, 5.0]
  end

  test "several keys", %{sales: sales} do
    # tag::group-keys[]
    by_region_and_product = Molap.group_by!(sales, ["region", "product"], "sum(units)")
    # end::group-keys[]
    assert Molap.names(by_region_and_product) == ["region", "product", "units"]
    assert Molap.height(by_region_and_product) == 11
  end
end
