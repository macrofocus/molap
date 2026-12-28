# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule DatesTest do
  use Examples.Case

  test "dates" do
    # tag::dates[]
    # the CSV reader keeps ISO dates as text: TO_DATE makes them dates
    sales = Molap.read_csv!("sales.csv") |> Molap.with_column!("date", "TO_DATE(date)")
    Molap.dtypes(sales)["date"]                          # "date"
    [first | _] = Molap.column!(sales, "date")           # first: ~D[2026-01-05]
    february = Molap.filter!(sales, "date >= TO_DATE('2026-02-01')")   # 4 rows

    # Date and NaiveDateTime values make columns of type date and datetime, and come back as such
    visits =
      Molap.new!(
        day: [~D[2026-03-01], ~D[2026-03-02], ~D[2026-03-03]],
        opened: [~N[2026-03-01 08:30:00], ~N[2026-03-02 12:00:00], ~N[2026-03-03 17:45:00]]
      )

    Molap.dtypes(visits)                # %{"day" => "date", "opened" => "datetime"}
    Molap.column!(visits, "opened")     # [~N[2026-03-01 08:30:00.000000], ...]: to the microsecond
    # end::dates[]
    assert Molap.dtypes(sales)["date"] == "date"
    assert first == ~D[2026-01-05]
    assert Molap.height(february) == 4
    assert Molap.dtypes(visits) == %{"day" => "date", "opened" => "datetime"}
    assert Molap.column!(visits, "day") == [~D[2026-03-01], ~D[2026-03-02], ~D[2026-03-03]]

    assert Molap.column!(visits, "opened") ==
             [~N[2026-03-01 08:30:00.000000], ~N[2026-03-02 12:00:00.000000], ~N[2026-03-03 17:45:00.000000]]
  end
end
