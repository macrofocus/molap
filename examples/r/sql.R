# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# SQL: queries on one frame (the table self) and on several frames registered in a context.

sales <- molap_read_csv("sales.csv")

test_that("sql-query", {
  # tag::sql-query[]
  # the frame is the table self
  by_city <- sales |> molap_sql("
    SELECT city, SUM(units) AS units, SUM(units * price) AS revenue
    FROM self
    GROUP BY city
    ORDER BY revenue DESC
  ")
  # city     | units | revenue
  # Zurich   | 15    | 10550.0
  # Geneva   | 16    |  9380.0
  # Basel    | 10    |  7600.0
  # Lausanne |  6    |  5000.0
  # Bern     |  5    |  3120.0
  # Lucerne  |  3    |  1950.0
  # end::sql-query[]
  expect_equal(names(by_city), c("city", "units", "revenue"))
  expect_equal(by_city$city, c("Zurich", "Geneva", "Basel", "Lausanne", "Bern", "Lucerne"))
  expect_equal(by_city$units, c(15, 16, 10, 6, 5, 3))
  expect_equal(unname(molap_types(by_city)["units"]), "i64")
  expect_equal(by_city$revenue, c(10550, 9380, 7600, 5000, 3120, 1950))
})

test_that("sql-context", {
  # tag::sql-context[]
  cantons <- molap_frame(
    city = c("Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Lucerne"),
    canton = c("ZH", "GE", "BE", "VD", "BS", "LU"),
    population = c(1620000L, 520000L, 1060000L, 840000L, 200000L, 420000L)
  )
  # frames under names, kept by the context; released by the garbage collector (or molap_close)
  sql <- molap_context(sales = sales, cantons = cantons)
  molap_tables(sql)   # "sales" "cantons"
  orders <- molap_execute(sql, "SELECT region, COUNT(*) AS orders FROM sales GROUP BY region ORDER BY region")
  # region  | orders
  # Central | 3
  # East    | 3
  # North   | 2
  # West    | 4
  # end::sql-context[]
  expect_equal(molap_tables(sql), c("sales", "cantons"))
  expect_equal(orders$region, c("Central", "East", "North", "West"))
  expect_equal(orders$orders, c(3, 3, 2, 4))

  # tag::sql-join[]
  revenue <- molap_execute(sql, "
    SELECT c.canton, SUM(s.units * s.price) AS revenue
    FROM sales s JOIN cantons c ON s.city = c.city
    GROUP BY c.canton
    ORDER BY revenue DESC
    LIMIT 3
  ")
  # canton | revenue
  # ZH     | 10550.0
  # GE     |  9380.0
  # BS     |  7600.0
  molap_close(sql)   # at once, rather than when collected
  # end::sql-join[]
  expect_equal(revenue$canton, c("ZH", "GE", "BS"))
  expect_equal(revenue$revenue, c(10550, 9380, 7600))
})

test_that("sql-errors", {
  # a query that is wrong or not supported is an R error saying what and where
  expect_error(molap_sql(sales, "SELECT city, SUM(units) FROM self GROUP BY"))
  expect_error(molap_sql(sales, "SELECT nope FROM self"), "Unknown column 'nope'")
})
