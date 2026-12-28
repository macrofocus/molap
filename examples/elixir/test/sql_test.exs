# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule SqlTest do
  use Examples.Case

  setup do
    {:ok, sales: Molap.read_csv!("sales.csv")}
  end

  test "a query of one frame", %{sales: sales} do
    # tag::sql-query[]
    # the frame is the table "self"
    {:ok, by_city} =
      Molap.sql(sales, """
      SELECT city, SUM(units) AS units, SUM(units * price) AS revenue
      FROM self
      GROUP BY city
      ORDER BY revenue DESC
      """)

    # city     | units | revenue
    # Zurich   | 15    | 10550.0
    # Geneva   | 16    | 9380.0
    # Basel    | 10    | 7600.0
    # Lausanne | 6     | 5000.0
    # Bern     | 5     | 3120.0
    # Lucerne  | 3     | 1950.0
    # end::sql-query[]
    assert Molap.names(by_city) == ["city", "units", "revenue"]
    assert Molap.column!(by_city, "city") == ["Zurich", "Geneva", "Basel", "Lausanne", "Bern", "Lucerne"]
    assert Molap.column!(by_city, "units") == [15, 16, 10, 6, 5, 3]
    assert Molap.dtypes(by_city)["units"] == "i64"
    assert Molap.column!(by_city, "revenue") == [10550.0, 9380.0, 7600.0, 5000.0, 3120.0, 1950.0]
  end

  test "a context of several frames", %{sales: sales} do
    # tag::sql-context[]
    cantons =
      Molap.new!(
        city: ["Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Lucerne"],
        canton: ["ZH", "GE", "BE", "VD", "BS", "LU"],
        population: [1_620_000, 520_000, 1_060_000, 840_000, 200_000, 420_000]
      )

    # the frames under the names of their tables; the context is released when garbage collected
    sql = Molap.SQLContext.new(sales: sales, cantons: cantons)
    Molap.SQLContext.tables(sql)      # ["sales", "cantons"]

    {:ok, orders} =
      Molap.SQLContext.execute(sql, "SELECT region, COUNT(*) AS orders FROM sales GROUP BY region ORDER BY region")

    # region  | orders
    # Central | 3
    # East    | 3
    # North   | 2
    # West    | 4
    # end::sql-context[]
    assert Molap.SQLContext.tables(sql) == ["sales", "cantons"]
    assert Molap.column!(orders, "region") == ["Central", "East", "North", "West"]
    assert Molap.column!(orders, "orders") == [3, 3, 2, 4]

    # tag::sql-join[]
    {:ok, top} =
      Molap.SQLContext.execute(sql, """
      SELECT c.canton, SUM(s.units * s.price) AS revenue
      FROM sales s JOIN cantons c ON s.city = c.city
      GROUP BY c.canton
      ORDER BY revenue DESC
      LIMIT 3
      """)

    # canton | revenue
    # ZH     | 10550.0
    # GE     | 9380.0
    # BS     | 7600.0
    # end::sql-join[]
    assert Molap.column!(top, "canton") == ["ZH", "GE", "BS"]
    assert Molap.column!(top, "revenue") == [10550.0, 9380.0, 7600.0]
  end

  test "an invalid query", %{sales: sales} do
    assert {:error, message} = Molap.sql(sales, "SELECT city, SUM(units) FROM self GROUP BY")
    assert is_binary(message)
  end
end
