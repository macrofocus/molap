# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Dates: text to dates in the expression language, Date and POSIXct in and out.

test_that("dates", {
  # tag::dates[]
  # the CSV reader keeps ISO dates as text: TO_DATE makes them dates, which come out as Date
  sales <- molap_read_csv("sales.csv") |> molap_with_column("date", "TO_DATE(date)")
  sales$date[1]                                                    # "2026-01-05"
  february <- molap_filter(sales, "date >= TO_DATE('2026-02-01')")  # 4 rows

  # Date and POSIXct columns are dates and date-times (POSIXct in UTC), and come back as such
  visits <- molap_frame(
    day = as.Date(c("2026-03-01", "2026-03-02", "2026-03-03")),
    opened = as.POSIXct(c("2026-03-01 08:30", "2026-03-02 12:00", "2026-03-03 17:45"), tz = "UTC")
  )
  molap_types(visits)   # day "date", opened "datetime"
  visits$opened         # "2026-03-01 08:30:00 UTC" "2026-03-02 12:00:00 UTC" "2026-03-03 17:45:00 UTC"
  # end::dates[]
  expect_equal(unname(molap_types(sales)["date"]), "date")
  expect_equal(sales$date[1], as.Date("2026-01-05"))
  expect_equal(nrow(february), 4)
  expect_equal(unname(molap_types(visits)), c("date", "datetime"))
  expect_equal(visits$day, as.Date(c("2026-03-01", "2026-03-02", "2026-03-03")))
  expect_equal(visits$opened, as.POSIXct(c("2026-03-01 08:30", "2026-03-02 12:00", "2026-03-03 17:45"), tz = "UTC"))
  expect_equal(molap_with_column(february, "month", "MONTH(date)")$month, rep(2L, 4))
})
