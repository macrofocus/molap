# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# MOLAP's expression language, in filters and computed columns.

sales <- molap_read_csv("sales.csv")

test_that("expression-columns", {
  # tag::expression-columns[]
  df <- sales |> molap_mutate(
    revenue = "units * price",
    size = "IF units >= 5 THEN 'large' ELSE 'small'",
    label = "UPPER(LEFT(city, 3)) + '-' + product"
  )
  df$revenue[1]        # 3600
  df$size[2]           # "large"
  df$label[1]          # "ZUR-Laptop"
  # end::expression-columns[]
  expect_equal(df$revenue[1], 3600)
  expect_equal(df$size[2], "large")
  expect_equal(df$label[1], "ZUR-Laptop")
  expect_equal(unname(molap_types(df)[c("revenue", "size")]), c("f64", "str"))
})

test_that("operators", {
  # tag::operators[]
  df <- sales |> molap_mutate(
    discounted = "ROUND(price * 0.9)",
    eastern_big = "region = 'East' AND units > 4",
    power = "2 ^ 10 + (7 % 4)",
    row = "ROW() + 1"                  # the position of the row, from 0
  )
  # end::operators[]
  expect_equal(df$discounted[1], 1080)
  expect_equal(df$eastern_big[1:6], c(FALSE, FALSE, TRUE, FALSE, FALSE, TRUE))
  expect_equal(df$power[1], 1027)
  expect_equal(df$row[12], 12)
})

test_that("field-names", {
  # tag::field-names[]
  df <- sales |>
    molap_rename(`unit price` = "price") |>
    # a name with spaces, or one that clashes with a keyword, in brackets
    molap_with_column("revenue", "units * [unit price]") |>
    # a computed column can use another
    molap_with_column("big", "revenue > 5000")
  big <- molap_filter(df, "big")
  # end::field-names[]
  expect_equal(big$units, c(10L, 8L))
})

test_that("parse-errors", {
  # tag::parse-errors[]
  message <- tryCatch(molap_filter(sales, "units * * price"), error = conditionMessage)
  message              # "Unexpected '*' (at position 8 in \"units * * price\")"
  # end::parse-errors[]
  expect_match(message, "position 8")
  expect_error(molap_with_column(sales, "total", "cost * 2"), "Unknown column 'cost'")
})
