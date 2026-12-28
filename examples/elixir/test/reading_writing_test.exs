# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule ReadingWritingTest do
  use Examples.Case

  setup do
    folder = Path.join(System.tmp_dir!(), "molap-examples-#{System.unique_integer([:positive])}")
    File.mkdir_p!(folder)
    on_exit(fn -> File.rm_rf!(folder) end)
    {:ok, folder: folder, sales: Molap.read_csv!("sales.csv")}
  end

  test "CSV", %{folder: folder} do
    path = Path.join(folder, "copy.csv")
    # tag::csv[]
    sales = Molap.read_csv!("sales.csv")
    semicolons = Molap.load_csv!("city;units\nZurich;3\nBern;4", delimiter: ";")

    {:ok, text} = sales |> Molap.select(["city", "units"]) |> Molap.head(2) |> Molap.to_csv()
    # city,units
    # Zurich,3
    # Geneva,10
    :ok = Molap.write_csv(sales, path)
    # end::csv[]
    assert Molap.height(semicolons) == 2
    assert String.replace(text, "\r\n", "\n") == "city,units\nZurich,3\nGeneva,10\n"
    assert Molap.column!(Molap.read_csv!(path), "city") == Molap.column!(sales, "city")
  end

  test "JSON", %{sales: sales} do
    # tag::json[]
    {:ok, json} = sales |> Molap.select(["city", "units"]) |> Molap.head(2) |> Molap.to_json()
    # [{"city":"Zurich","units":3},{"city":"Geneva","units":10}]

    back = Molap.load_json!(json)
    # end::json[]
    assert String.replace(json, ~r/\s/, "") == ~s([{"city":"Zurich","units":3},{"city":"Geneva","units":10}])
    assert Molap.column!(back, "units") == [3, 10]
  end

  test "Parquet", %{sales: sales, folder: folder} do
    path = Path.join(folder, "sales.parquet")
    # tag::parquet[]
    :ok = Molap.write_parquet(sales, path)
    again = Molap.read_parquet!(path)

    bytes = Molap.dump_parquet!(sales)        # a binary, as for a database or a web response
    from_bytes = Molap.load_parquet!(bytes)
    # end::parquet[]
    assert Molap.height(again) == 12
    assert Molap.names(again) == Molap.names(sales)
    assert Molap.column!(again, "price") |> hd() == 1200.0
    assert Molap.column!(from_bytes, "units") == Molap.column!(sales, "units")
  end
end
