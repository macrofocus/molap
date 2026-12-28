# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Statistics: aggregations over a column, describe, value counts.

sales <- molap_read_csv("sales.csv")

test_that("column-statistics", {
  # tag::column-statistics[]
  stats <- molap_summarise(sales,
    total = "sum(units)",              # 55
    mean = "mean(units)",              # 4.583…
    median = "median(units)",          # 4
    cheapest = "min(price)",           # 480
    dearest = "max(price)",            # 1200
    std = "std(units)"                 # the sample standard deviation
  )
  # end::column-statistics[]
  expect_equal(stats$total, 55)
  expect_equal(stats$mean, 55 / 12)
  expect_equal(stats$median, 4)
  expect_equal(c(stats$cheapest, stats$dearest), c(480, 1200))
  expect_equal(stats$std, sd(sales$units))
})

test_that("describe", {
  # tag::describe[]
  summary <- molap_describe(sales)
  # a row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max
  # end::describe[]
  expect_equal(names(summary), c("name", "type", "count", "unique", "nulls", "top", "freq", "mean", "std", "min", "p25", "median", "p75", "max"))
  expect_equal(nrow(summary), 6)
})

test_that("value-counts", {
  # tag::value-counts[]
  products <- molap_value_counts(sales, "product")
  # product | count
  # Phone   | 5
  # Laptop  | 4
  # Tablet  | 3
  # end::value-counts[]
  expect_equal(names(products), c("product", "count"))
  expect_equal(products$count, c(5L, 4L, 3L))
})
