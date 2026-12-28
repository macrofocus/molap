# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule InteropTest do
  use Examples.Case

  test "maps in and out" do
    # tag::records[]
    orders = [
      %{city: "Zurich", units: 3, price: 1200.0},
      %{city: "Geneva", units: 10, price: 650.0},
      %{city: "Bern", units: 4, price: 480.0}
    ]

    # into MOLAP: a list per column
    {:ok, big} =
      [:city, :units, :price]
      |> Enum.map(fn key -> {key, Enum.map(orders, & &1[key])} end)
      |> Molap.new()
      |> Molap.with_column("revenue", "units * price")
      |> Molap.filter("revenue > 3000")

    # and out: a map of lists, zipped into rows
    columns = Molap.to_columns!(big)
    rows = Enum.zip(columns["city"], columns["revenue"])
    # [{"Zurich", 3600.0}, {"Geneva", 6500.0}]
    # end::records[]
    assert rows == [{"Zurich", 3600.0}, {"Geneva", 6500.0}]
  end

  test "values" do
    # tag::values[]
    df = Molap.load_csv!("city,units,share\nZurich,3,0.5\nGeneva,,NaN\nBern,4,0.25")
    Molap.column!(df, "units")       # [3, nil, 4]: nil where the value is missing
    Molap.column!(df, "share")       # [0.5, :nan, 0.25]: NaN, infinities as atoms
    Molap.dtypes(df)                 # %{"city" => "str", "units" => "i32", "share" => "f64"}
    # end::values[]
    assert Molap.column!(df, "units") == [3, nil, 4]
    assert Molap.column!(df, "share") == [0.5, :nan, 0.25]
    assert Molap.dtypes(df) == %{"city" => "str", "units" => "i32", "share" => "f64"}
  end

  test "Explorer" do
    # tag::explorer[]
    df = Molap.load_csv!("city,units,price\nZurich,3,1.5\nBern,,2.0")

    # to Explorer and back, as Parquet: the types and the missing values kept
    explorer = df |> Molap.dump_parquet!() |> Explorer.DataFrame.load_parquet!()
    Explorer.DataFrame.dtypes(explorer)       # %{"city" => :string, "price" => {:f, 64}, "units" => {:s, 32}}
    back = explorer |> Explorer.DataFrame.dump_parquet!() |> Molap.load_parquet!()
    # end::explorer[]
    assert Explorer.DataFrame.to_columns(explorer) == %{"city" => ["Zurich", "Bern"], "price" => [1.5, 2.0], "units" => [3, nil]}
    assert Explorer.DataFrame.dtypes(explorer)["units"] == {:s, 32}
    assert Molap.to_columns!(back) == Molap.to_columns!(df)
  end
end
