# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule ExpressionsTest do
  use Examples.Case

  setup do
    {:ok, sales: Molap.read_csv!("sales.csv")}
  end

  test "calculated columns", %{sales: sales} do
    # tag::expression-columns[]
    df =
      sales
      |> Molap.with_column("revenue", "units * price")
      |> Molap.with_column("size", "IF units >= 5 THEN 'large' ELSE 'small'")
      |> Molap.with_column!("label", "UPPER(LEFT(city, 3)) + '-' + product")

    revenue = Molap.column!(df, "revenue") |> hd()    # 3600.0
    size = Molap.column!(df, "size") |> Enum.at(1)    # "large"
    label = Molap.column!(df, "label") |> hd()        # "ZUR-Laptop"
    # end::expression-columns[]
    assert {revenue, size, label} == {3600.0, "large", "ZUR-Laptop"}
    assert %{"revenue" => "f64", "size" => "str"} = Molap.dtypes(df)
  end

  test "operators", %{sales: sales} do
    # tag::operators[]
    df =
      sales
      |> Molap.with_column("discounted", "ROUND(price * 0.9)")
      |> Molap.with_column("eastern big", "region = 'East' AND units > 4")
      |> Molap.with_column("power", "2 ^ 10 + (7 % 4)")
      |> Molap.with_column!("row", "ROW() + 1")        # the position of the row, from 0
    # end::operators[]
    assert Molap.column!(df, "discounted") |> hd() == 1080.0
    assert Molap.column!(df, "eastern big") |> Enum.take(6) == [false, false, true, false, false, true]
    assert Molap.column!(df, "power") |> hd() == 1027
    assert Molap.column!(df, "row") |> List.last() == 12
  end

  test "field names", %{sales: sales} do
    # tag::field-names[]
    {:ok, big} =
      sales
      |> Molap.rename("price", "unit price")
      |> Molap.with_column("revenue", "units * [unit price]")   # a name with spaces, or a keyword, in brackets
      |> Molap.with_column("big", "revenue > 5000")             # a computed column can use another
      |> Molap.filter("big")
    # end::field-names[]
    assert Molap.column!(big, "city") == ["Geneva", "Basel"]
  end

  test "errors", %{sales: sales} do
    # tag::parse-errors[]
    {:error, message} = Molap.filter(sales, "units * * price")
    # "Unexpected '*' (at position 8 in \"units * * price\")"

    # the bang variants raise Molap.Error
    error = assert_raise Molap.Error, fn -> Molap.with_column!(sales, "cost", "units * cost") end
    # end::parse-errors[]
    assert message =~ "position 8"
    assert error.message =~ "cost"
  end
end
