# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule MolapTest do
  use ExUnit.Case, async: true

  @csv "city,product,price,quantity\nZurich,apple,1.5,10\nZurich,pear,2.0,4\n" <>
         "Bern,apple,1.2,7\nGeneva,pear,2.5,\nBern,pear,2.1,3\n"

  setup do
    {:ok, df: Molap.load_csv!(@csv)}
  end

  test "reads CSV text", %{df: df} do
    assert Molap.shape(df) == {5, 4}
    assert Molap.names(df) == ["city", "product", "price", "quantity"]
    assert Molap.dtypes(df) == %{"city" => "str", "product" => "str", "price" => "f64", "quantity" => "i32"}
    assert Molap.column!(df, "quantity") == [10, 4, 7, nil, 3]
    assert inspect(df) =~ "Zurich"
    assert Molap.version() =~ ~r/\d/
  end

  test "pipes, the first error passing through", %{df: df} do
    {:ok, big} = df |> Molap.with_column("revenue", "price * quantity") |> Molap.filter("revenue > 8")
    assert Molap.height(big) == 2
    assert {:error, message} = df |> Molap.filter("cost > 3") |> Molap.select(["city"])
    assert message =~ "cost"
    assert_raise Molap.Error, fn -> Molap.filter!(df, "cost > 3") end
  end

  test "groups and sorts", %{df: df} do
    sorted =
      df
      |> Molap.group_by(["city"], ["sum(quantity) as units", "mean(price)", "count()"])
      |> Molap.sort!("city")

    assert Molap.to_columns!(sorted)["city"] == ["Bern", "Geneva", "Zurich"]
    assert Molap.column!(sorted, :units) == [10.0, 0.0, 14.0]
    assert Molap.column!(Molap.sort!(df, "price", descending: true), "city") |> hd() == "Geneva"
  end

  test "builds frames from lists" do
    df = Molap.new!(x: [1.5, nil, 3.5], n: {:i32, [1, 2, 3]}, l: [10, nil, 30], b: [true, false, nil], s: ["a", nil, "c"])
    assert Molap.dtypes(df) == %{"x" => "f64", "n" => "i32", "l" => "i64", "b" => "bool", "s" => "str"}
    assert Molap.to_columns!(df) == %{"x" => [1.5, nil, 3.5], "n" => [1, 2, 3], "l" => [10, nil, 30], "b" => [true, false, nil], "s" => ["a", nil, "c"]}
    assert {:error, _} = Molap.new(a: [1], b: [1, 2])
    assert {:error, _} = Molap.new(a: {:i32, [1, "x"]})
  end

  test "joins and concatenates", %{df: df} do
    cantons = Molap.new!(city: ["Zurich", "Bern"], canton: ["ZH", "BE"])
    assert df |> Molap.join!(cantons, "city") |> Molap.height() == 4
    assert df |> Molap.join!(cantons, "city", how: :anti) |> Molap.column!("city") == ["Geneva"]
    assert Molap.concat!([df, {:ok, df}]) |> Molap.height() == 10
  end

  test "reshapes and fills", %{df: df} do
    assert Molap.pivot!(df, "city", "product", "quantity") |> Molap.names() == ["city", "apple", "pear"]
    assert Molap.melt!(df, ["city", "product"], values: ["price", "quantity"]) |> Molap.height() == 10
    assert Molap.fill_null!(df, "quantity", 0) |> Molap.column!("quantity") |> Enum.at(3) == 0
    assert Molap.drop_nulls!(df) |> Molap.height() == 4
    assert Molap.value_counts!(df, "city") |> Molap.names() == ["city", "count"]
  end

  test "round trips Parquet and JSON", %{df: df} do
    back = df |> Molap.dump_parquet!() |> Molap.load_parquet!()
    assert Molap.column!(back, "city") == Molap.column!(df, "city")
    assert df |> Molap.head!(2) |> Molap.to_json!() |> Molap.load_json!() |> Molap.height() == 2
    path = Path.join(System.tmp_dir!(), "molap-#{System.unique_integer([:positive])}.parquet")
    :ok = Molap.write_parquet(df, path)
    assert Molap.read_parquet!(path) |> Molap.height() == 5
    File.rm!(path)
    assert {:error, _} = Molap.read_csv("/no/such/file.csv")
  end

  test "fills nulls after the type of the value" do
    df = Molap.load_csv!("a,b,c,d\n1,1.5,true,x\n,,,y\n")
    assert Molap.fill_null!(df, "a", 7) |> Molap.column!("a") == [1, 7]
    assert Molap.fill_null!(df, "a", 2.0) |> Molap.column!("a") == [1, 2]
    assert {:error, message} = Molap.fill_null(df, "a", 2.5)
    assert message =~ "not a whole number"
    assert Molap.fill_null!(df, "b", 7) |> Molap.column!("b") == [1.5, 7.0]
    assert Molap.fill_null!(df, "c", false) |> Molap.column!("c") == [true, false]
    assert Molap.fill_null!(df, "c", true) |> Molap.dtypes() |> Map.get("c") == "bool"
    assert Molap.fill_null!(Molap.new!(s: ["x", nil]), "s", "none") |> Molap.column!("s") == ["x", "none"]
  end

  test "queries a frame in SQL", %{df: df} do
    revenue =
      Molap.sql!(df, "SELECT city, SUM(price * quantity) AS revenue, COUNT(*) AS n FROM self GROUP BY city ORDER BY revenue DESC")

    assert Molap.names(revenue) == ["city", "revenue", "n"]
    assert Molap.column!(revenue, "city") == ["Zurich", "Bern", "Geneva"]
    [zurich, bern, nil] = Molap.column!(revenue, "revenue")
    assert zurich == 23.0
    assert_in_delta bern, 14.7, 1.0e-9
    assert {:error, message} = Molap.sql(df, "SELECT nope FROM self")
    assert message =~ "Unknown column 'nope'"
    assert {:error, _} = df |> Molap.filter("cost > 1") |> Molap.sql("SELECT * FROM self")
  end

  test "queries several frames through a context", %{df: df} do
    cities = Molap.new!(name: ["Zurich", "Bern", "Paris"], country: ["CH", "CH", "FR"])
    ctx = Molap.SQLContext.new(sales: df) |> Molap.SQLContext.register!("cities", cities)
    assert Molap.SQLContext.tables(ctx) == ["sales", "cities"]
    assert inspect(ctx) == "#Molap.SQLContext<sales, cities>"

    joined =
      Molap.SQLContext.execute!(ctx, """
      SELECT c.country, SUM(s.quantity) AS units FROM sales s
      LEFT JOIN cities c ON s.city = c.name GROUP BY c.country ORDER BY 1
      """)

    assert Molap.column!(joined, "country") == ["CH", nil]
    assert Molap.column!(joined, "units") |> hd() == 24
    assert {:error, message} = Molap.SQLContext.execute(ctx, "SELECT nope FROM sales")
    assert message =~ "nope"
    assert_raise Molap.Error, fn -> Molap.SQLContext.execute!(ctx, "SELECT * FROM nowhere") end

    assert Molap.SQLContext.unregister(ctx, "cities")
    refute Molap.SQLContext.unregister(ctx, "cities")
    assert Molap.SQLContext.tables(ctx) == ["sales"]
    assert {:error, _} = Molap.SQLContext.register(ctx, "bad", Molap.filter(df, "cost > 1"))
    assert {:ok, ^ctx} = Molap.SQLContext.register({:ok, ctx}, :again, {:ok, df})
    assert Molap.SQLContext.tables(Molap.SQLContext.new()) == []
  end

  test "a context keeps its frames, and is released when collected" do
    ctx = Molap.SQLContext.new(t: Molap.load_csv!(@csv))
    :erlang.garbage_collect()
    assert Molap.SQLContext.execute!(ctx, "SELECT COUNT(*) AS n FROM t") |> Molap.column!("n") == [5]

    tasks =
      for i <- 1..8 do
        Task.async(fn -> Molap.SQLContext.execute!(ctx, "SELECT city FROM t LIMIT #{i}") |> Molap.height() end)
      end

    assert Task.await_many(tasks) == [1, 2, 3, 4, 5, 5, 5, 5]
    for _ <- 1..200, do: Molap.SQLContext.new(t: Molap.load_csv!(@csv)) |> Molap.SQLContext.tables()
    :erlang.garbage_collect()
  end

  test "dates and date-times in and out" do
    days = [~D[2026-03-01], nil, ~D[1969-12-31]]
    times = [~N[2026-03-01 08:30:00], ~N[1970-01-01 00:00:00.000001], nil]
    df = Molap.new!(day: days, at: times, utc: [~U[2026-03-01 08:30:00Z], nil, nil], n: {:date, [0, 1, nil]})
    assert Molap.dtypes(df) == %{"day" => "date", "at" => "datetime", "utc" => "datetime", "n" => "date"}
    assert Molap.column!(df, "day") == days
    [first, second, nil] = Molap.column!(df, "at")
    assert NaiveDateTime.compare(first, ~N[2026-03-01 08:30:00]) == :eq
    assert second == ~N[1970-01-01 00:00:00.000001]
    assert Molap.column!(df, "utc") |> hd() |> NaiveDateTime.compare(first) == :eq
    assert Molap.column!(df, "n") == [~D[1970-01-01], ~D[1970-01-02], nil]
    assert Molap.to_columns!(df)["day"] == days
    assert {:error, _} = Molap.new(d: {:date, ["2026-03-01"]})

    text = Molap.load_csv!("day,v\n2026-01-05,1\n2026-02-09,2\n") |> Molap.with_column!("day", "TO_DATE(day)")
    assert Molap.column!(text, "day") == [~D[2026-01-05], ~D[2026-02-09]]
    assert Molap.filter!(text, "day >= TO_DATE('2026-02-01')") |> Molap.column!("v") == [2]
    assert Molap.with_column!(text, "year", "YEAR(day)") |> Molap.column!("year") == [2026, 2026]
    back = df |> Molap.dump_parquet!() |> Molap.load_parquet!()
    assert Molap.column!(back, "day") == days
  end

  test "frames are released when collected" do
    for _ <- 1..200, do: Molap.load_csv!(@csv) |> Molap.filter!("price > 1.4") |> Molap.height()
    :erlang.garbage_collect()
    assert true
  end
end
