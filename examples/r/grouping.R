# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Grouping and aggregation.

sales <- molap_read_csv("sales.csv")

test_that("group-sum", {
  # tag::group-sum[]
  units_by_region <- molap_group_by(sales, "region", "sum(units)")
  # region  | units
  # East    | 15
  # West    | 22
  # Central | 8
  # North   | 10
  # end::group-sum[]
  expect_equal(units_by_region$region, c("East", "West", "Central", "North"))
  expect_equal(units_by_region$units, c(15, 22, 8, 10))
})

test_that("group-aggregate", {
  # tag::group-aggregate[]
  summary <- molap_group_by(sales, "product",
    "sum(units)",
    "mean(price) as average price",
    "count() as orders",
    "n_unique(city) as cities",
    "median(units) as median units"
  )
  # end::group-aggregate[]
  expect_equal(names(summary), c("product", "units", "average price", "orders", "cities", "median units"))
  expect_equal(summary$product, c("Laptop", "Phone", "Tablet"))
  expect_equal(summary$orders, c(4L, 5L, 3L))
})

test_that("group-named", {
  # tag::group-named[]
  per_city <- molap_group_by(sales, "city", orders = "count()", largest = "max(units)", revenue = "sum(price)")
  totals <- molap_summarise(sales, units = "sum(units)", orders = "count()")   # one row, over all the rows
  # end::group-named[]
  expect_equal(names(per_city), c("city", "orders", "largest", "revenue"))
  expect_equal(per_city$largest, c(7L, 10L, 4L, 4L, 8L, 3L))
  expect_equal(as.data.frame(totals), data.frame(units = 55, orders = 12L))
})

test_that("group-keys", {
  # tag::group-keys[]
  by_region_and_product <- molap_group_by(sales, c("region", "product"), "sum(units)")
  largest_first <- sales |>
    molap_group_by("city", "count()") |>
    molap_sort("count", descending = TRUE)
  # end::group-keys[]
  expect_equal(names(by_region_and_product), c("region", "product", "units"))
  expect_equal(nrow(by_region_and_product), 11)
  expect_equal(largest_first$count, c(3L, 2L, 2L, 2L, 2L, 1L))
  expect_equal(largest_first$city[1], "Zurich")
})
