# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule CreatingFramesTest do
  use Examples.Case

  test "from columns" do
    # tag::from-columns[]
    cities =
      Molap.new!(
        city: ["Zurich", "Geneva", "Basel"],
        population: [443_037, 209_061, 177_571],
        area: [87.88, 15.93, 23.91]
      )
    # end::from-columns[]
    assert Molap.names(cities) == ["city", "population", "area"]
    assert Molap.dtypes(cities) == %{"city" => "str", "population" => "i64", "area" => "f64"}
    assert Molap.column!(cities, "area") |> Enum.at(2) == 23.91
  end

  test "types and missing values" do
    # tag::builder[]
    cities =
      Molap.new!([
        {"city", ["Zurich", "Geneva", "Basel"]},
        {"population", {:i32, [443_037, 209_061, 177_571]}},   # a type given: :f64, :i32, :i64, :bool, :str
        {"area", [87.88, 15.93, nil]}                           # a missing value
      ])
    # end::builder[]
    assert Molap.height(cities) == 3
    assert Molap.dtypes(cities)["population"] == "i32"
    assert Molap.column!(cities, "area") == [87.88, 15.93, nil]
  end

  test "from CSV" do
    # tag::from-csv[]
    sales = Molap.read_csv!("sales.csv")
    Molap.names(sales)          # ["date", "region", "city", "product", "units", "price"]
    Molap.height(sales)         # 12
    # end::from-csv[]
    assert Molap.height(sales) == 12
    assert Molap.names(sales) == ["date", "region", "city", "product", "units", "price"]
  end

  test "print" do
    sales = Molap.read_csv!("sales.csv")
    # tag::print[]
    Molap.head!(sales, 3)
    #Molap.DataFrame<
    # shape: (3, 6)
    # ┌────────────┬────────┬────────┬─────────┬───────┬────────┐
    # │ date       │ region │ city   │ product │ units │ price  │
    # │ str        │ str    │ str    │ str     │ i32   │ f64    │
    # ├────────────┼────────┼────────┼─────────┼───────┼────────┤
    # │ 2026-01-05 │ East   │ Zurich │ Laptop  │     3 │ 1200.0 │
    # │ 2026-01-05 │ West   │ Geneva │ Phone   │    10 │  650.0 │
    # │ 2026-01-12 │ East   │ Zurich │ Phone   │     7 │  650.0 │
    # └────────────┴────────┴────────┴─────────┴───────┴────────┘
    # >
    # end::print[]
    text = inspect(Molap.head!(sales, 3))
    assert text =~ "shape: (3, 6)"
    assert text =~ "│ 2026-01-12 │ East   │ Zurich │ Phone   │     7 │  650.0 │"
  end
end
