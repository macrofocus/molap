# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Creating frames: from columns, from a data.frame, from CSV.

test_that("from-columns", {
  # tag::from-columns[]
  cities <- molap_frame(
    city = c("Zurich", "Geneva", "Basel"),
    population = c(443037L, 209061L, 177571L),
    area = c(87.88, 15.93, 23.91)
  )
  # end::from-columns[]
  expect_equal(names(cities), c("city", "population", "area"))
  expect_equal(unname(molap_types(cities)), c("str", "i32", "f64"))
  expect_equal(cities$area[3], 23.91)
})

test_that("builder", {
  # tag::builder[]
  cities <- molap_frame(
    city = c("Zurich", "Geneva", "Basel"),
    population = c(443037L, 209061L, 177571L),
    area = c(87.88, 15.93, NA)        # a missing value
  )
  # end::builder[]
  expect_equal(nrow(cities), 3)
  expect_true(is.na(cities$area[3]))
})

test_that("from-data-frame", {
  # tag::from-data-frame[]
  cities <- as_molap(data.frame(
    city = c("Zurich", "Geneva", "Basel"),
    population = c(443037L, 209061L, 177571L),
    area = c(87.88, 15.93, 23.91)
  ))
  # end::from-data-frame[]
  expect_equal(dim(cities), c(3, 3))
})

test_that("from-csv", {
  # tag::from-csv[]
  sales <- molap_read_csv("sales.csv")
  names(sales)        # "date" "region" "city" "product" "units" "price"
  nrow(sales)         # 12
  # end::from-csv[]
  expect_equal(nrow(sales), 12)
  expect_equal(names(sales), c("date", "region", "city", "product", "units", "price"))
})
