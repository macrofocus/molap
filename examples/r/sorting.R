# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Sorting rows.

sales <- molap_read_csv("sales.csv")

test_that("sort-by", {
  # tag::sort-by[]
  by_city <- molap_sort(sales, "city")
  by_city_then_units <- molap_sort(sales, "city", "units")
  top_sellers <- sales |> molap_sort("units", descending = TRUE) |> molap_head(3)
  # end::sort-by[]
  expect_equal(by_city$city[1], "Basel")
  expect_equal(top_sellers$units, c(10L, 8L, 7L))
  expect_equal(by_city_then_units$units[1:2], c(2L, 8L))
})

test_that("sort-dsl", {
  # tag::sort-dsl[]
  # region ascending, then units descending
  sorted <- molap_sort(sales, "region", "units", descending = c(FALSE, TRUE))
  # end::sort-dsl[]
  expect_equal(sorted$region[1:4], c("Central", "Central", "Central", "East"))
  expect_equal(sorted$units[1:3], c(4L, 3L, 1L))
})
