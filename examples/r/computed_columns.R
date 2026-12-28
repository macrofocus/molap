# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Computed columns: added, several at once, replaced.

sales <- molap_read_csv("sales.csv")

test_that("add-computed", {
  # tag::add-computed[]
  with_revenue <- molap_with_column(sales, "revenue", "units * price")
  sum(with_revenue$revenue)            # 37600
  # end::add-computed[]
  expect_equal(sum(with_revenue$revenue), 37600)
})

test_that("add-several", {
  # tag::add-several[]
  df <- molap_mutate(sales,
    revenue = "units * price",
    label = "product + ' in ' + city",
    vat = "revenue * 0.081"            # a later column may use an earlier one
  )
  # end::add-several[]
  expect_equal(df$label[1], "Laptop in Zurich")
  expect_equal(df$vat[1], 291.6)
})

test_that("insert-replace", {
  # tag::insert-replace[]
  doubled <- molap_with_column(sales, "units", "units * 2")     # replaces the column, in its place
  cents <- sales |> molap_with_column("cents", "price * 100") |> molap_drop("price")
  # end::insert-replace[]
  expect_equal(names(doubled), names(sales))
  expect_equal(doubled$units[1], 6)
  expect_equal(cents$cents[1], 120000)
})
