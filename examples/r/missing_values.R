# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Missing values: NA (a null) and NaN (a number), dropping and filling.

# tag::data[]
readings <- molap_frame(
  station = c("Zurich", "Bern", "Basel", "Geneva"),
  temperature = c(3.5, NA, NaN, 6.0),
  rain = c(1.2, 0.0, NA, 2.4)
)
# end::data[]

test_that("drop", {
  # tag::drop[]
  with_temperature <- molap_drop_nulls(readings, "temperature")   # Basel's NaN kept: NaN is a number
  complete <- molap_drop_nulls(readings)                           # an NA in any column: dropped
  # end::drop[]
  expect_equal(nrow(with_temperature), 3)
  expect_equal(complete$station, c("Zurich", "Geneva"))
})

test_that("fill", {
  # tag::fill[]
  zeros <- molap_fill_null(readings, 0, columns = "rain")
  filled <- molap_fill_null(readings, list(temperature = 4.75, rain = 0))
  # end::fill[]
  expect_equal(zeros$rain[3], 0)
  expect_equal(filled$temperature, c(3.5, 4.75, NaN, 6.0))
})

test_that("statistics-skip", {
  # tag::statistics-skip[]
  # aggregations leave the nulls out; NaN is a number, which makes them NaN
  totals <- molap_summarise(readings, rain = "sum(rain)", temperature = "mean(temperature)", measured = "count()")
  as.data.frame(totals)                    # rain 3.6, temperature NaN, measured 4
  molap_describe(readings)$nulls           # 0 1 1: the nulls of each column
  # end::statistics-skip[]
  expect_equal(totals$rain, 3.6)
  expect_true(is.nan(totals$temperature))
  expect_equal(molap_describe(readings)$nulls, c(0L, 1L, 1L))
})
