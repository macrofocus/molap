# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# MOLAP with R's data frames.

sales <- molap_read_csv("sales.csv")

test_that("data-frame", {
  # tag::data-frame[]
  west <- as.data.frame(molap_filter(sales, "region = 'West'"))   # a data.frame
  back <- as_molap(west)                                           # and back
  from_r <- as_molap(head(mtcars, 3))                              # any data.frame: Date and POSIXct as dates, factors as text
  # end::data-frame[]
  expect_s3_class(west, "data.frame")
  expect_equal(west$units, c(10L, 2L, 6L, 4L))
  expect_equal(names(back), names(sales))
  expect_equal(nrow(from_r), 3)
})

test_that("vectors", {
  # tag::vectors[]
  revenue <- sales$units * sales$price                 # columns are R vectors
  with_revenue <- as_molap(c(as.list(sales), list(revenue = revenue)))
  # end::vectors[]
  expect_equal(sum(with_revenue$revenue), 37600)
})
