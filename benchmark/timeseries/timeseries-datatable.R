# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# The data.table solution of the time-series benchmark (README.md).
#
#   Rscript timeseries-datatable.R <data name> <data dir> <time.csv>
#
# Each question answered twice (run 1, run 2), its answer a new data.table, and its time and check values appended to
# the time.csv in db-benchmark's format, as the other solutions do. The times stay numbers of milliseconds (a POSIXct
# is a number of seconds, as fast): the hour of a tick is its time less its remainder by 3,600,000. data.table has no
# exponentially weighted mean: base R's recursive filter (stats::filter, in C) gives it within each group.
suppressPackageStartupMessages(library(data.table))

args <- commandArgs(trailingOnly = TRUE)
data <- args[1]; dir <- args[2]; time_csv <- args[3]

read <- function(name) fread(file.path(dir, sprintf("%s_%s.csv", data, name)), integer64 = "double", showProgress = FALSE)
x <- read("ticks")
q <- read("quotes")
setkey(q, id, time)
in_rows <- nrow(x)
version <- as.character(packageVersion("data.table"))

fmt <- function(v) {
  v <- as.numeric(v)
  if (v == round(v) && abs(v) < 2^53) format(v, scientific = FALSE) else sub("\\.?0+$", "", formatC(v, format = "f", digits = 3))
}

log_row <- function(question, out_rows, out_cols, run, t, chk, chk_time) {
  header <- !file.exists(time_csv) || file.size(time_csv) == 0
  row <- data.table(nodename = Sys.info()[["nodename"]], batch = Sys.getenv("BATCH"), timestamp = sprintf("%.3f", as.numeric(Sys.time())),
    task = "timeseries", data = data, in_rows = in_rows, question = question, out_rows = out_rows, out_cols = out_cols,
    solution = "data.table", version = version, git = "", fun = "[.data.table", run = run, time_sec = sprintf("%.3f", t),
    mem_gb = "", cache = "TRUE", chk = chk, chk_time_sec = sprintf("%.3f", chk_time), comment = "", on_disk = "FALSE",
    machine_type = Sys.getenv("MACHINE_TYPE", "local"))
  fwrite(row, time_csv, append = !header, col.names = header)
}

question <- function(name, answer, check) {
  for (run in 1:2) {
    invisible(gc())
    t <- system.time(ans <- answer())[["elapsed"]]
    c0 <- Sys.time()
    chk <- paste(vapply(check(ans), fmt, ""), collapse = ";")
    ct <- as.numeric(Sys.time() - c0, units = "secs")
    log_row(name, nrow(ans), ncol(ans), run, t, chk, ct)
    cat(sprintf("%s, run %d: %.3f s, %d rows, chk %s\n", name, run, t, nrow(ans), chk))
    rm(ans)
  }
}

s <- function(col) function(a) { v <- a[[col]]; list(sum(v, na.rm = TRUE), sum(!is.na(v))) }
hour <- 3600000
alpha <- 2 / 21

question("diff price by id", function() x[, .(time, d = price - shift(price)), by = id], s("d"))
question("rolling mean 100 rows by id", function() x[, .(time, r = frollmean(price, 100)), by = id], s("r"))
# (t - 1 h, t]: the rows of a window counted from the times by findInterval, then an adaptive rolling sum
question("rolling sum 1 hour by id", function() x[, .(time, s = frollsum(qty, seq_len(.N) - findInterval(time - hour, time), adaptive = TRUE)), by = id], s("s"))
# pandas' adjusted mean: the sums of the weighted prices over the sums of the weights, both recursive filters
question("ewm mean span 20 by id", function() x[, .(time, e = as.numeric(stats::filter(price, 1 - alpha, "recursive")) /
  as.numeric(stats::filter(rep(1, .N), 1 - alpha, "recursive"))), by = id], s("e"))
question("resample 1 hour ohlcv by id", function() x[, .(open = first(price), high = max(price), low = min(price), close = last(price),
  volume = sum(qty)), by = .(id, time = time - time %% hour)],
  function(a) list(sum(a$open), sum(a$high), sum(a$low), sum(a$close), sum(a$volume)))
question("asof join quotes by id", function() q[x, on = .(id, time), roll = TRUE], s("bid"))
