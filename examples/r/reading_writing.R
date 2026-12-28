# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Reading and writing CSV, JSON and Parquet.

test_that("csv", {
  # tag::csv[]
  sales <- molap_read_csv("sales.csv")
  semicolons <- molap_read_csv(text = "city;units\nZurich;3\nBern;4", delim = ";")

  text <- sales |> molap_select("city", "units") |> molap_head(2) |> molap_write_csv()
  # city,units
  # Zurich,3
  # Geneva,10
  molap_write_csv(sales, "copy.csv")
  # end::csv[]
  expect_equal(nrow(semicolons), 2)
  expect_equal(gsub("\r\n", "\n", text), "city,units\nZurich,3\nGeneva,10\n")
  expect_equal(as.data.frame(molap_read_csv("copy.csv")), as.data.frame(sales))
})

test_that("json", {
  sales <- molap_read_csv("sales.csv")
  # tag::json[]
  json <- sales |> molap_select("city", "units") |> molap_head(2) |> molap_write_json()
  # [{"city":"Zurich","units":3},{"city":"Geneva","units":10}]

  back <- molap_read_json(json)
  # end::json[]
  expect_equal(gsub("\\s", "", json), '[{"city":"Zurich","units":3},{"city":"Geneva","units":10}]')
  expect_equal(back$units, c(3L, 10L))
})

test_that("parquet", {
  sales <- molap_read_csv("sales.csv")
  # tag::parquet[]
  molap_write_parquet(sales, "sales.parquet")
  back <- molap_read_parquet("sales.parquet")

  bytes <- molap_to_parquet(sales)       # a raw vector: the bytes of a Parquet file
  again <- molap_read_parquet(bytes)
  # end::parquet[]
  expect_equal(as.data.frame(back), as.data.frame(sales))
  expect_equal(as.data.frame(again), as.data.frame(sales))
})
