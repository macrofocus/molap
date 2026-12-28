# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Dates: text into dates, filters on them, frames of Python dates and date-times."""
import datetime as dt

import molap


def test_dates():
    # tag::dates[]
    # the CSV reader keeps ISO dates as text: TO_DATE makes them dates
    sales = molap.read_csv("sales.csv").with_column("date", "TO_DATE(date)")
    print(sales.dtype("date"))    # date
    print(sales["date"][0])       # 2026-01-05, a datetime.date
    february = sales.filter("date >= TO_DATE('2026-02-01')")   # 4 rows

    # datetime.date values make a column of dates, datetime.datetime values one of date-times
    visits = molap.DataFrame({
        "day": [dt.date(2026, 3, 1), dt.date(2026, 3, 2), dt.date(2026, 3, 3)],
        "opened": [dt.datetime(2026, 3, 1, 8, 30), dt.datetime(2026, 3, 2, 12, 0), dt.datetime(2026, 3, 3, 17, 45)],
    })
    print(visits.dtypes)          # ['date', 'datetime']
    print(visits.to_numpy("day")) # ['2026-03-01' '2026-03-02' '2026-03-03'], datetime64[D]
    # end::dates[]
    assert sales.dtype("date") == "date"
    assert sales["date"][0] == dt.date(2026, 1, 5)
    assert february.height == 4
    assert visits.dtypes == ["date", "datetime"]
    assert visits["day"] == [dt.date(2026, 3, 1), dt.date(2026, 3, 2), dt.date(2026, 3, 3)]
    assert visits["opened"][2] == dt.datetime(2026, 3, 3, 17, 45)
    assert str(visits.to_numpy("day").dtype) == "datetime64[D]"
