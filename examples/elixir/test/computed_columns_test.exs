# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule ComputedColumnsTest do
  use Examples.Case

  setup do
    {:ok, sales: Molap.read_csv!("sales.csv")}
  end

  test "computed", %{sales: sales} do
    # tag::add-computed[]
    # computed a whole column at a time, from the arrays of the columns
    df = Molap.with_column!(sales, "revenue", "units * price")
    df |> Molap.column!("revenue") |> Enum.sum()        # 37600.0
    # end::add-computed[]
    assert df |> Molap.column!("revenue") |> Enum.sum() == 37_600.0
  end

  test "several", %{sales: sales} do
    # tag::add-several[]
    df =
      sales
      |> Molap.with_column("revenue", "units * price")
      |> Molap.with_column!("label", "product + ' in ' + city")
    # end::add-several[]
    assert Molap.column!(df, "label") |> hd() == "Laptop in Zurich"
    assert Molap.width(df) == 8
  end

  test "replace", %{sales: sales} do
    # tag::insert-replace[]
    with_vat = Molap.with_column!(sales, "price", "price * 1.081")    # replaced, in its place
    cents = sales |> Molap.with_column("cents", "ROUND(price * 100)") |> Molap.drop!("price")
    # end::insert-replace[]
    assert Molap.names(with_vat) == Molap.names(sales)
    assert_in_delta Molap.column!(with_vat, "price") |> hd(), 1297.2, 1.0e-9
    assert Molap.column!(cents, "cents") |> hd() == 120_000.0
  end
end
