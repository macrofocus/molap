# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Reshaping: pivot, melt, concatenation.

sales <- molap_read_csv("sales.csv")

test_that("pivot", {
  # tag::pivot[]
  # a row per region, a column per product, the units sold
  wide <- molap_pivot(sales, index = "region", columns = "product", values = "units")
  # region  | Laptop | Phone | Tablet
  # East    | 3      | 7     | 5
  # West    | 2      | 14    | 6
  # Central | 1      | 3     | 4
  # North   | 2      | 8     | NA
  counts <- molap_pivot(sales, index = "region", columns = "product", values = "units", aggregate = "count")
  # end::pivot[]
  expect_equal(names(wide), c("region", "Laptop", "Phone", "Tablet"))
  expect_equal(wide$Phone, c(7, 14, 3, 8))
  expect_true(is.na(wide$Tablet[4]))
  expect_equal(counts$Laptop, c(1L, 1L, 1L, 1L))
})

test_that("gather", {
  # tag::gather[]
  wide <- molap_frame(city = c("Zurich", "Bern"), `2025` = c(10L, 4L), `2026` = c(12L, 6L))
  long <- molap_melt(wide, "city", c("2025", "2026"), variable_name = "year", value_name = "units")
  # city   | year | units
  # Zurich | 2025 | 10
  # Zurich | 2026 | 12
  # Bern   | 2025 | 4
  # Bern   | 2026 | 6
  # end::gather[]
  expect_equal(names(long), c("city", "year", "units"))
  expect_equal(long$units, c(10L, 12L, 4L, 6L))
})

test_that("concat", {
  # tag::concat[]
  january <- molap_frame(city = "Zurich", units = 15L)
  february <- molap_frame(city = "Basel", units = 10L)
  march <- molap_frame(city = "Bern", price = 480)
  both <- molap_concat(january, february)              # the rows of one after the other
  all_three <- molap_concat(january, february, march)  # NA where a frame lacks a column
  # end::concat[]
  expect_equal(both$city, c("Zurich", "Basel"))
  expect_equal(names(all_three), c("city", "units", "price"))
  expect_equal(all_three$units, c(15L, 10L, NA))
})
