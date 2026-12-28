# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Tests of the R binding of MOLAP: every function of the C library through the molap_* functions.

csv <- "city,product,price,quantity
Zurich,apple,1.5,10
Zurich,pear,2.0,4
Bern,apple,1.2,7
Geneva,pear,2.5,
Bern,pear,2.1,3
"
sales <- molap_read_csv(text = csv)

test_that("version", {
  expect_match(molap_version(), "^20")
})

test_that("reading CSV text and files", {
  expect_equal(dim(sales), c(5, 4))
  expect_equal(nrow(sales), 5)
  expect_equal(ncol(sales), 4)
  expect_equal(names(sales), c("city", "product", "price", "quantity"))
  expect_equal(unname(molap_types(sales)), c("str", "str", "f64", "i32"))
  file <- tempfile(fileext = ".csv")
  writeLines(csv, file)
  expect_equal(as.data.frame(molap_read_csv(file)), as.data.frame(sales))
  expect_equal(as.data.frame(molap_read_csv(csv)), as.data.frame(sales))
  semi <- molap_read_csv(text = c("a;b", "1;x"), delim = ";")
  expect_equal(as.data.frame(semi), data.frame(a = 1L, b = "x"))
})

test_that("values", {
  expect_equal(sales$city, c("Zurich", "Zurich", "Bern", "Geneva", "Bern"))
  expect_equal(sales[["price"]], c(1.5, 2.0, 1.2, 2.5, 2.1))
  expect_equal(sales[[4]], c(10L, 4L, 7L, NA, 3L))
  df <- as.data.frame(sales)
  expect_s3_class(df, "data.frame")
  expect_equal(df$quantity, c(10L, 4L, 7L, NA, 3L))
  expect_equal(as.list(sales)$product, c("apple", "pear", "apple", "pear", "pear"))
  expect_output(print(sales), "shape: \\(5, 4\\)")
  expect_match(format(sales), "Zurich")
  expect_true(is_molap(sales))
  expect_false(is_molap(df))
})

test_that("from data.frame and vectors", {
  m <- as_molap(data.frame(
    d = c(1.5, NA, NaN), i = c(1L, NA, 3L), s = c("x", NA, "z"), b = c(TRUE, NA, FALSE),
    f = factor(c("u", "v", "u")), day = as.Date(c("2026-01-05", NA, "2026-02-09"))
  ))
  expect_equal(unname(molap_types(m)), c("f64", "i32", "str", "bool", "str", "date"))
  expect_equal(m$d, c(1.5, NA, NaN))
  expect_true(is.na(m$d[2]) && !is.nan(m$d[2]) && is.nan(m$d[3]))
  expect_equal(m$i, c(1L, NA, 3L))
  expect_equal(m$s, c("x", NA, "z"))
  expect_equal(m$b, c(TRUE, NA, FALSE))
  expect_equal(m$f, c("u", "v", "u"))
  expect_equal(m$day, as.Date(c("2026-01-05", NA, "2026-02-09")))
  expect_equal(dim(molap_frame(a = 1:3, b = c("x", "y", "z"))), c(3, 2))
  expect_error(molap_frame(a = 1:3, b = 1:2), "same length")
  expect_equal(dim(as_molap(data.frame())), c(0, 0))
})

test_that("unicode", {
  m <- molap_frame(city = c("Zürich", "Genève", NA))
  expect_equal(m$city, c("Zürich", "Genève", NA))
})

test_that("rows", {
  expect_equal(molap_head(sales, 2)$city, c("Zurich", "Zurich"))
  expect_equal(head(sales, 2)$city, c("Zurich", "Zurich"))
  expect_equal(molap_tail(sales, 2)$city, c("Geneva", "Bern"))
  expect_equal(tail(sales, 1)$city, "Bern")
  expect_equal(molap_slice(sales, 1, 2)$product, c("pear", "apple"))
  expect_equal(molap_filter(sales, "price > 2 AND product = 'pear'")$city, c("Geneva", "Bern"))
  expect_equal(molap_sort(sales, "price")$price, c(1.2, 1.5, 2.0, 2.1, 2.5))
  expect_equal(molap_sort(sales, "city", "price", descending = c(FALSE, TRUE))$price, c(2.1, 1.2, 2.5, 2.0, 1.5))
  expect_equal(molap_sort(sales, "price", descending = TRUE)$price[1], 2.5)
  expect_equal(molap_unique(sales, "city")$city, c("Zurich", "Bern", "Geneva"))
  expect_equal(nrow(molap_unique(sales)), 5)
  expect_equal(nrow(molap_drop_nulls(sales)), 4)
  expect_equal(nrow(molap_drop_nulls(sales, "price")), 5)
})

test_that("dates in and out", {
  days <- as.Date(c("2026-03-01", NA, "1969-12-31"))
  times <- as.POSIXct(c("2026-03-01 08:30:00", "2026-03-02 12:00:00.25", NA), tz = "UTC")
  m <- molap_frame(day = days, at = times)
  expect_equal(unname(molap_types(m)), c("date", "datetime"))
  expect_s3_class(m$day, "Date")
  expect_equal(m$day, days)
  expect_s3_class(m$at, "POSIXct")
  expect_equal(attr(m$at, "tzone"), "UTC")
  expect_equal(m$at, times)
  expect_equal(format(m$at[2], "%H:%M:%OS2"), "12:00:00.25")
  # a POSIXct of another time zone is the same instant, read back in UTC
  zurich <- as.POSIXct("2026-03-01 09:30:00", tz = "Europe/Zurich")
  expect_equal(as.numeric(molap_frame(at = zurich)$at), as.numeric(zurich))
  expect_equal(format(molap_frame(at = zurich)$at), "2026-03-01 08:30:00")
  # POSIXlt, and integer dates
  expect_equal(molap_frame(at = as.POSIXlt(times))$at, times)
  expect_equal(molap_frame(day = structure(1L, class = "Date"))$day, as.Date("1970-01-02"))
  df <- as.data.frame(m)
  expect_s3_class(df$day, "Date")
  expect_s3_class(df$at, "POSIXct")
  # text to dates in the expression language, and the dates as microseconds of a date-time
  parsed <- molap_read_csv(text = "d\n2026-01-05\n2026-02-09\n") |> molap_with_column("d", "TO_DATE(d)")
  expect_equal(unname(molap_types(parsed)), "date")
  expect_equal(parsed$d, as.Date(c("2026-01-05", "2026-02-09")))
  expect_equal(molap_filter(parsed, "d >= TO_DATE('2026-02-01')")$d, as.Date("2026-02-09"))
  expect_equal(molap_with_column(parsed, "y", "YEAR(d)")$y, c(2026L, 2026L))
  # round trips through Parquet keep the types
  back <- molap_read_parquet(molap_to_parquet(m))
  expect_equal(back$day, days)
  expect_equal(back$at, times)
})

test_that("fill_null", {
  m <- molap_read_csv(text = "a,b,s\n1,,x\n,2.5,\n")
  expect_equal(molap_fill_null(m, 0)$a, c(1L, 0L))
  expect_equal(molap_fill_null(m, 0)$b, c(0, 2.5))
  expect_equal(molap_fill_null(m, "?")$s, c("x", "?"))
  filled <- molap_fill_null(m, list(b = -1, s = "none"))
  expect_equal(filled$s, c("x", "none"))
  expect_equal(filled$a, c(1L, NA))
  expect_equal(molap_fill_null(m, 9, columns = "b")$a, c(1L, NA))
  # the value's type chooses the call: integer, double, logical, character
  expect_equal(molap_fill_null(m, 7L, columns = "a")$a, c(1L, 7L))
  expect_equal(molap_fill_null(m, 7L, columns = "b")$b, c(7, 2.5))
  expect_equal(molap_fill_null(m, 2, columns = "a")$a, c(1L, 2L))
  expect_error(molap_fill_null(m, 2.5, columns = "a"), "whole number")
  flags <- molap_read_csv(text = "b,s\ntrue,x\n,y\n")
  expect_equal(molap_fill_null(flags, FALSE)$b, c(TRUE, FALSE))
  expect_equal(unname(molap_types(molap_fill_null(flags, FALSE))), c("bool", "str"))
  expect_equal(molap_fill_null(flags, list(b = TRUE))$b, c(TRUE, TRUE))
  expect_error(molap_fill_null(flags, NA, columns = "b"), "not NA")
})

test_that("SQL on a frame", {
  revenue <- sales |>
    molap_sql("SELECT city, SUM(price * quantity) AS revenue, COUNT(*) AS n FROM self GROUP BY city ORDER BY revenue DESC")
  expect_equal(revenue$city, c("Zurich", "Bern", "Geneva"))
  expect_equal(revenue$revenue[1:2], c(23, 14.7))
  expect_true(is.na(revenue$revenue[3]))
  expect_equal(revenue$n, c(2, 2, 1))
  expect_equal(molap_sql(sales, "SELECT DISTINCT product FROM self ORDER BY product")$product, c("apple", "pear"))
  expect_equal(nrow(molap_sql(sales, "SELECT * FROM self WHERE quantity IS NULL")), 1)
  expect_error(molap_sql(sales, "SELECT nope FROM self"), "Unknown column 'nope'")
  expect_error(molap_sql(sales, "SELECT city, ROW_NUMBER() OVER () FROM self"))
})

test_that("SQL context", {
  cities <- molap_frame(name = c("Zurich", "Bern", "Paris"), country = c("CH", "CH", "FR"))
  ctx <- molap_context(sales = sales)
  expect_s3_class(ctx, "molap_context")
  molap_register(ctx, "cities", cities)
  rm(cities)
  gc()   # the context keeps the frame
  expect_equal(molap_tables(ctx), c("sales", "cities"))
  expect_output(print(ctx), "sales, cities")
  joined <- molap_execute(ctx, "SELECT c.country, SUM(s.quantity) AS units FROM sales s
    LEFT JOIN cities c ON s.city = c.name GROUP BY c.country ORDER BY 1")
  expect_equal(joined$country, c("CH", NA))
  expect_equal(joined$units, c(24, NA))   # Geneva: no country, its one quantity null
  expect_error(molap_execute(ctx, "SELECT nope FROM sales"), "Unknown column 'nope'")
  expect_true(molap_unregister(ctx, "cities"))
  expect_false(molap_unregister(ctx, "cities"))
  expect_error(molap_execute(ctx, "SELECT * FROM cities"))
  # pipes: molap_register returns the context
  ctx2 <- molap_context() |> molap_register("a", sales) |> molap_register("b", sales)
  expect_equal(molap_tables(ctx2), c("a", "b"))
  expect_equal(molap_tables(molap_context()), character())
  molap_close(ctx2)
  expect_output(print(ctx2), "closed")
  expect_error(molap_tables(ctx2), "no longer valid")
  molap_close(ctx2)   # twice: nothing
  expect_error(molap_execute(sales, "SELECT 1"), "molap_context")
  # contexts left to the garbage collector
  for (i in 1:500) molap_execute(molap_context(t = sales), "SELECT city FROM t LIMIT 1")
  gc()
  expect_equal(nrow(sales), 5)
})

test_that("columns", {
  expect_equal(names(molap_select(sales, "city", "price")), c("city", "price"))
  expect_equal(names(molap_select(sales, c("price", "city"))), c("price", "city"))
  expect_equal(names(molap_drop(sales, "product")), c("city", "price", "quantity"))
  expect_equal(names(molap_rename(sales, units = "quantity", `unit price` = "price")), c("city", "product", "unit price", "units"))
  revenue <- molap_with_column(sales, "revenue", "price * quantity")
  expect_equal(revenue$revenue[1:3], c(15, 8, 8.4))
  doubled <- molap_with_column(sales, "price", "price * 2")
  expect_equal(names(doubled), names(sales))
  expect_equal(doubled$price[1], 3)
  several <- molap_mutate(sales, revenue = "price * quantity", big = "revenue > 8")
  expect_equal(several$big, c(TRUE, FALSE, TRUE, NA, FALSE))
})

test_that("group_by", {
  grouped <- sales |>
    molap_group_by("city", "sum(quantity) as units", "mean(price)", "count()") |>
    molap_sort("city")
  expect_equal(names(grouped), c("city", "units", "price", "count"))
  expect_equal(grouped$units, c(10, 0, 14))
  expect_equal(grouped$count, c(2L, 1L, 2L))
  named <- molap_group_by(sales, "city", top = "max(price)", n = "n_unique(product)")
  expect_equal(names(named), c("city", "top", "n"))
  expect_equal(nrow(molap_group_by(sales, c("city", "product"), "sum(quantity)")), 5)
  expect_error(molap_group_by(sales, "city", "total(price)"), "aggregation")
  expect_error(molap_group_by(sales, "city"), "aggregation")
})

test_that("join", {
  cantons <- molap_frame(city = c("Zurich", "Bern"), canton = c("ZH", "BE"))
  expect_equal(nrow(molap_join(sales, cantons, on = "city")), 4)
  left <- molap_join(sales, cantons, on = "city", how = "left")
  expect_equal(nrow(left), 5)
  expect_true(is.na(left$canton[4]))
  expect_equal(molap_join(sales, cantons, on = "city", how = "anti")$city, "Geneva")
  expect_equal(nrow(molap_join(sales, cantons, on = "city", how = "semi")), 4)
  towns <- molap_rename(cantons, town = "city")
  expect_equal(nrow(molap_join(sales, towns, left_on = "city", right_on = "town")), 4)
  prices <- molap_frame(city = "Zurich", price = 9.9)
  expect_equal(tail(names(molap_join(sales, prices, on = "city", suffix = "_list")), 1), "price_list")
  expect_error(molap_join(sales, cantons))
})

test_that("concat, pivot and melt", {
  both <- molap_concat(molap_head(sales, 2), molap_tail(sales, 1))
  expect_equal(both$city, c("Zurich", "Zurich", "Bern"))
  expect_equal(nrow(molap_concat(list(sales, sales))), 10)
  wide <- molap_pivot(sales, index = "city", columns = "product", values = "quantity")
  expect_equal(names(wide), c("city", "apple", "pear"))
  long <- molap_melt(wide, "city", c("apple", "pear"), variable_name = "product", value_name = "units")
  expect_equal(names(long), c("city", "product", "units"))
  expect_equal(nrow(long), 6)
})

test_that("statistics", {
  counts <- molap_value_counts(sales, "city")
  expect_equal(names(counts), c("city", "count"))
  expect_equal(counts$count, c(2L, 2L, 1L))
  summary <- molap_describe(sales)
  expect_equal(names(summary)[1:3], c("name", "type", "count"))
  expect_equal(nrow(summary), 4)
  totals <- molap_summarise(sales, "sum(quantity)", top = "max(price)")
  expect_equal(as.data.frame(totals), data.frame(quantity = 24, top = 2.5))
})

test_that("collect", {
  view <- molap_filter(sales, "price > 2")
  expect_equal(as.data.frame(molap_collect(view)), as.data.frame(view))
})

test_that("output", {
  text <- molap_write_csv(molap_head(sales, 2))
  expect_match(gsub("\r\n", "\n", text), "^city,product,price,quantity\nZurich,apple,1.5,10")
  file <- tempfile(fileext = ".csv")
  molap_write_csv(sales, file)
  expect_equal(as.data.frame(molap_read_csv(file)), as.data.frame(sales))
  json <- molap_write_json(molap_head(sales, 1))
  expect_equal(molap_read_json(json)$city, "Zurich")
  jfile <- tempfile(fileext = ".json")
  molap_write_json(sales, jfile)
  expect_equal(nrow(molap_read_json(jfile)), 5)
  pfile <- tempfile(fileext = ".parquet")
  molap_write_parquet(sales, pfile)
  expect_equal(as.data.frame(molap_read_parquet(pfile)), as.data.frame(sales))
  bytes <- molap_to_parquet(sales)
  expect_type(bytes, "raw")
  expect_equal(rawToChar(bytes[1:4]), "PAR1")
  expect_equal(as.data.frame(molap_read_parquet(bytes)), as.data.frame(sales))
})

test_that("errors", {
  expect_error(molap_filter(sales, "cost > 3"), "cost")
  expect_error(molap_select(sales, "nope"), "nope")
  expect_error(sales$nope, "nope")
  expect_error(molap_read_csv("/no/such/file.csv"))
  expect_error(molap_read_parquet(as.raw(1:10)))
  expect_error(molap_filter(data.frame(a = 1), "a > 0"), "molap_frame")
})

test_that("handles released", {
  for (i in 1:2000) molap_head(molap_filter(sales, "price > 1"), 1)
  gc()
  base <- molap_read_csv(text = csv)
  view <- molap_filter(base, "price > 2")
  rm(base)
  gc()
  expect_equal(nrow(view), 2)
  # a frame restored from a saved session is no longer valid
  file <- tempfile(fileext = ".rds")
  saveRDS(view, file)
  restored <- readRDS(file)
  expect_output(print(restored), "no longer valid")
  expect_error(nrow(restored), "no longer valid")
})
