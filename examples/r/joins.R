# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Joins: inner, left, full, semi and anti; keys of other names; columns in both frames.

sales <- molap_read_csv("sales.csv")

# tag::cantons[]
cantons <- molap_frame(
  city = c("Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Winterthur"),
  canton = c("ZH", "GE", "BE", "VD", "BS", "ZH")
)
# end::cantons[]

test_that("inner-left", {
  # tag::inner-left[]
  inner <- molap_join(sales, cantons, on = "city")                 # Lucerne is not in the cantons: its sale left out
  left <- molap_join(sales, cantons, on = "city", how = "left")    # every sale, the canton of Lucerne NA
  full <- molap_join(sales, cantons, on = "city", how = "full")    # and Winterthur, without sales
  # end::inner-left[]
  expect_equal(nrow(inner), 11)
  expect_equal(nrow(left), 12)
  expect_equal(nrow(full), 13)
  expect_true(is.na(left$canton[10]))
})

test_that("semi-anti", {
  # tag::semi-anti[]
  in_cantons <- molap_join(sales, cantons, on = "city", how = "semi")   # the sales of a city in the cantons
  elsewhere <- molap_join(sales, cantons, on = "city", how = "anti")    # the others
  # end::semi-anti[]
  expect_equal(nrow(in_cantons), 11)
  expect_equal(elsewhere$city, "Lucerne")
})

test_that("join-keys", {
  # tag::join-keys[]
  towns <- molap_frame(town = c("Zurich", "Basel"), lake = c("Lake Zurich", "none"))
  with_lake <- molap_join(sales, towns, left_on = "city", right_on = "town")
  # end::join-keys[]
  expect_equal(nrow(with_lake), 5)
})

test_that("collisions", {
  # tag::collisions[]
  targets <- molap_frame(city = c("Zurich", "Geneva"), units = c(20L, 15L))
  # a column in both frames (other than the key) gets a suffix
  vs_target <- molap_join(sales, targets, on = "city", suffix = "_target")
  # end::collisions[]
  expect_equal(names(vs_target), c("date", "region", "city", "product", "units", "price", "units_target"))
  expect_equal(vs_target$units_target[1], 20L)
})
