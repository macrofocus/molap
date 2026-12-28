# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Selecting columns and rows, filtering with expressions.

sales <- molap_read_csv("sales.csv")

test_that("select-columns", {
  # tag::select-columns[]
  slim <- molap_select(sales, "city", "units")
  no_date <- molap_drop(sales, "date")
  renamed <- molap_rename(sales, quantity = "units")
  # end::select-columns[]
  expect_equal(names(slim), c("city", "units"))
  expect_equal(ncol(no_date), 5)
  expect_equal(names(renamed)[5], "quantity")
})

test_that("rows", {
  # tag::rows[]
  first_three <- molap_head(sales, 3)
  last_two <- molap_tail(sales, 2)
  some <- molap_slice(sales, 4, 3)     # 3 rows from the fifth (offsets from 0)
  sales$city[1]                        # "Zurich"
  # end::rows[]
  expect_equal(nrow(first_three), 3)
  expect_equal(last_two$date, c("2026-02-09", "2026-02-09"))
  expect_equal(some$city, c("Lausanne", "Zurich", "Bern"))
})

test_that("filter", {
  # tag::filter[]
  zurich <- molap_filter(sales, "city = 'Zurich'")
  big_orders <- molap_filter(sales, "units >= 5 AND product <> 'Laptop'")
  # end::filter[]
  expect_equal(nrow(zurich), 3)
  expect_equal(big_orders$units, c(10L, 7L, 5L, 6L, 8L))
})

test_that("xs", {
  # tag::xs[]
  zurich_phones <- molap_filter(sales, "city = 'Zurich' AND product = 'Phone'")
  products <- molap_unique(sales, "product")      # the first row of each product
  # end::xs[]
  expect_equal(zurich_phones$units, 7L)
  expect_equal(products$product, c("Laptop", "Phone", "Tablet"))
})

test_that("values", {
  # tag::values[]
  cities <- sales$city                 # a character vector
  units <- sales[["units"]]            # an integer vector
  df <- as.data.frame(molap_head(sales, 2))
  # end::values[]
  expect_equal(cities[1:2], c("Zurich", "Geneva"))
  expect_equal(sum(units), 55)
  expect_equal(df$city, c("Zurich", "Geneva"))
})
