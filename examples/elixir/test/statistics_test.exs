# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule StatisticsTest do
  use Examples.Case

  setup do
    {:ok, sales: Molap.read_csv!("sales.csv")}
  end

  test "column statistics", %{sales: sales} do
    # tag::column-statistics[]
    # a group by without keys: one row, the statistics of the whole frame
    stats =
      Molap.group_by!(sales, [], [
        "sum(units) as total",          # 55
        "mean(units) as mean",          # 4.583…
        "median(units) as median",      # 4.0
        "min(price) as cheapest",       # 480.0
        "max(price) as dearest",        # 1200.0
        "std(units) as std"             # the sample standard deviation
      ])
    # end::column-statistics[]
    columns = Molap.to_columns!(stats)
    assert columns["total"] == [55]
    assert columns["median"] == [4.0]
    assert columns["cheapest"] == [480.0]
    assert_in_delta hd(columns["std"]), 2.7122058561364044, 1.0e-12
  end

  test "describe", %{sales: sales} do
    # tag::describe[]
    summary = Molap.describe!(sales)
    # a row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max
    # end::describe[]
    assert Molap.names(summary) == ~w(name type count unique nulls top freq mean std min p25 median p75 max)
    assert Molap.height(summary) == 6
    assert_in_delta Molap.column!(summary, "mean") |> Enum.at(4), 4.583333333333333, 1.0e-12
  end

  test "value counts", %{sales: sales} do
    # tag::value-counts[]
    products = Molap.value_counts!(sales, "product")
    # product | count
    # Phone   | 5
    # Laptop  | 4
    # Tablet  | 3
    # end::value-counts[]
    assert Molap.to_columns!(products) == %{"product" => ["Phone", "Laptop", "Tablet"], "count" => [5, 4, 3]}
  end
end
