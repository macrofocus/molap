# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# MOLAP in R against dplyr and data.table: the common benchmark of benchmark/languages/README.md.
#
#   Rscript benchmark/languages/r/bench.R        (with molap, dplyr, readr, data.table and jsonlite installed)
#
# MOLAP runs through its R package (bindings/r) over the C library libmolap; each operation is timed from R,
# crossing into the library included. Every result is materialised (MOLAP's views with molap_collect) and checked
# against MOLAP's. Writes benchmark/results/languages/r-dplyr.json and r-data.table.json.
suppressPackageStartupMessages({
  library(molap)
  library(dplyr)
  library(readr)
  library(data.table)
  library(jsonlite)
})

args <- commandArgs(trailingOnly = FALSE)
script <- normalizePath(sub("^--file=", "", args[grep("^--file=", args)]))
root <- normalizePath(file.path(dirname(script), "..", "..", "..", ".."))
dataset <- file.path(root, "build", "dataframe-benchmark", "dataset.csv")
out_dir <- file.path(root, "molap", "benchmark", "results", "languages")
if (!file.exists(dataset)) system2("python3", file.path(root, "molap", "benchmark", "languages", "make_dataset.py"))
WARMUP <- 2
RUNS <- 5

operations <- c(
  "Read CSV", "Filter", "Computed column", "Sort by value", "Sort by category", "Group by, sum",
  "Group by, 3 aggregates", "Join", "Filter, group by", "Unique", "Value counts", "Write CSV"
)

# The median of RUNS runs after WARMUP, in milliseconds, and the result of the last run; after (not timed) runs after
# each run.
timed <- function(run, after = function(result) NULL) {
  for (i in seq_len(WARMUP)) {
    warm <- run()             # forced here: after() may not use its argument
    after(warm)
  }
  times <- numeric(RUNS)
  result <- NULL
  for (i in seq_len(RUNS)) {
    if (!is.null(result)) after(result)
    result <- NULL
    start <- Sys.time()
    result <- run()
    times[i] <- as.numeric(Sys.time() - start, units = "secs") * 1000
  }
  after(result)
  list(ms = median(times), result = result)
}

# ---- the summaries of the results, compared across libraries ---------------------------------------------------------

ends <- function(ids) c(length(ids), head(ids, 10), tail(ids, 10))
per_category <- function(keys, values) values[order(keys)] |> setNames(sort(keys))

molap_run <- function(df, cats, tmp) {
  out <- list()
  t <- timed(function() molap_read_csv(dataset))
  out[["Read CSV"]] <- list(t$ms, c(nrow(t$result), sum(t$result$value)))
  t <- timed(function() molap_collect(molap_filter(df, "value > 0.5")))
  out[["Filter"]] <- list(t$ms, c(nrow(t$result), sum(t$result$value)))
  t <- timed(function() molap_collect(molap_with_column(df, "amount", "value * qty")))
  out[["Computed column"]] <- list(t$ms, c(nrow(t$result), sum(t$result$amount)))
  t <- timed(function() molap_collect(molap_sort(df, "value")))
  out[["Sort by value"]] <- list(t$ms, ends(t$result$id))
  t <- timed(function() molap_collect(molap_sort(df, "category")))
  out[["Sort by category"]] <- list(t$ms, ends(t$result$id))
  t <- timed(function() molap_collect(molap_group_by(df, "category", "sum(value)")))
  out[["Group by, sum"]] <- list(t$ms, per_category(t$result$category, t$result$value))
  t <- timed(function() molap_collect(molap_group_by(df, "category", "sum(value)", "mean(qty)", "count()")))
  r <- t$result
  out[["Group by, 3 aggregates"]] <- list(t$ms, c(per_category(r$category, r$value), per_category(r$category, r$qty), per_category(r$category, r$count)))
  t <- timed(function() molap_collect(molap_join(df, cats, on = "category")))
  out[["Join"]] <- list(t$ms, c(nrow(t$result), sum(t$result$weight)))
  t <- timed(function() molap_collect(molap_group_by(molap_filter(df, "value > 0.5"), "category", "sum(qty)")))
  out[["Filter, group by"]] <- list(t$ms, per_category(t$result$category, t$result$qty))
  t <- timed(function() molap_collect(molap_unique(molap_select(df, "category"))))
  out[["Unique"]] <- list(t$ms, sort(t$result$category))
  t <- timed(function() molap_collect(molap_value_counts(df, "category")))
  out[["Value counts"]] <- list(t$ms, per_category(t$result$category, t$result$count))
  file <- file.path(tmp, "molap.csv")
  t <- timed(function() molap_write_csv(df, file))
  out[["Write CSV"]] <- list(t$ms, nrow(molap_read_csv(file)))
  out
}

dplyr_run <- function(df, cats, tmp) {
  out <- list()
  t <- timed(function() read_csv(dataset, show_col_types = FALSE, progress = FALSE, lazy = FALSE))
  out[["Read CSV"]] <- list(t$ms, c(nrow(t$result), sum(t$result$value)))
  t <- timed(function() filter(df, value > 0.5))
  out[["Filter"]] <- list(t$ms, c(nrow(t$result), sum(t$result$value)))
  t <- timed(function() mutate(df, amount = value * qty))
  out[["Computed column"]] <- list(t$ms, c(nrow(t$result), sum(t$result$amount)))
  t <- timed(function() arrange(df, value))
  out[["Sort by value"]] <- list(t$ms, ends(t$result$id))
  t <- timed(function() arrange(df, category))
  out[["Sort by category"]] <- list(t$ms, ends(t$result$id))
  t <- timed(function() df |> group_by(category) |> summarise(value = sum(value)))
  out[["Group by, sum"]] <- list(t$ms, per_category(t$result$category, t$result$value))
  t <- timed(function() df |> group_by(category) |> summarise(value = sum(value), qty = mean(qty), count = n()))
  r <- t$result
  out[["Group by, 3 aggregates"]] <- list(t$ms, c(per_category(r$category, r$value), per_category(r$category, r$qty), per_category(r$category, r$count)))
  t <- timed(function() inner_join(df, cats, by = "category"))
  out[["Join"]] <- list(t$ms, c(nrow(t$result), sum(t$result$weight)))
  t <- timed(function() df |> filter(value > 0.5) |> group_by(category) |> summarise(qty = sum(qty)))
  out[["Filter, group by"]] <- list(t$ms, per_category(t$result$category, t$result$qty))
  t <- timed(function() distinct(df, category))
  out[["Unique"]] <- list(t$ms, sort(t$result$category))
  t <- timed(function() count(df, category, sort = TRUE))
  out[["Value counts"]] <- list(t$ms, per_category(t$result$category, t$result$n))
  file <- file.path(tmp, "dplyr.csv")
  t <- timed(function() write_csv(df, file, progress = FALSE))
  out[["Write CSV"]] <- list(t$ms, nrow(read_csv(file, show_col_types = FALSE, progress = FALSE)))
  out
}

data_table_run <- function(dt, cats, tmp) {
  out <- list()
  t <- timed(function() fread(dataset, showProgress = FALSE))
  out[["Read CSV"]] <- list(t$ms, c(nrow(t$result), sum(t$result$value)))
  t <- timed(function() dt[value > 0.5])
  out[["Filter"]] <- list(t$ms, c(nrow(t$result), sum(t$result$value)))
  # by reference, data.table's way: the column added to dt, removed after each run
  t <- timed(function() dt[, amount := value * qty], after = function(r) dt[, amount := NULL])
  out[["Computed column"]] <- list(t$ms, c(nrow(dt), sum(dt$value * dt$qty)))
  t <- timed(function() dt[order(value)])
  out[["Sort by value"]] <- list(t$ms, ends(t$result$id))
  t <- timed(function() dt[order(category)])
  out[["Sort by category"]] <- list(t$ms, ends(t$result$id))
  t <- timed(function() dt[, .(value = sum(value)), by = category])
  out[["Group by, sum"]] <- list(t$ms, per_category(t$result$category, t$result$value))
  t <- timed(function() dt[, .(value = sum(value), qty = mean(qty), count = .N), by = category])
  r <- t$result
  out[["Group by, 3 aggregates"]] <- list(t$ms, c(per_category(r$category, r$value), per_category(r$category, r$qty), per_category(r$category, r$count)))
  t <- timed(function() merge(dt, cats, by = "category"))
  out[["Join"]] <- list(t$ms, c(nrow(t$result), sum(t$result$weight)))
  t <- timed(function() dt[value > 0.5, .(qty = sum(qty)), by = category])
  out[["Filter, group by"]] <- list(t$ms, per_category(t$result$category, t$result$qty))
  t <- timed(function() unique(dt$category))
  out[["Unique"]] <- list(t$ms, sort(t$result))
  t <- timed(function() dt[, .N, by = category])
  out[["Value counts"]] <- list(t$ms, per_category(t$result$category, t$result$N))
  file <- file.path(tmp, "data.table.csv")
  t <- timed(function() fwrite(dt, file, showProgress = FALSE))
  out[["Write CSV"]] <- list(t$ms, nrow(fread(file, showProgress = FALSE)))
  out
}

check <- function(ours, theirs, library) {
  for (name in operations) {
    a <- ours[[name]][[2]]
    b <- theirs[[name]][[2]]
    same <- if (is.character(a)) identical(a, b) else isTRUE(all.equal(as.numeric(a), as.numeric(b), tolerance = 1e-9)) &&
      identical(names(a), names(b))
    if (!same) stop(sprintf("%s: %s differs from MOLAP: %s vs %s", name, library, paste(head(b), collapse = " "), paste(head(a), collapse = " ")))
  }
}

machine <- function() {
  known <- Sys.getenv("MOLAP_BENCHMARK_MACHINE")
  if (nzchar(known)) return(paste0(known, ", ", R.version.string))
  cpu <- tryCatch(system2("sysctl", c("-n", "machdep.cpu.brand_string"), stdout = TRUE), error = function(e) R.version$arch)
  cores <- tryCatch(system2("sysctl", c("-n", "hw.ncpu"), stdout = TRUE), error = function(e) parallel::detectCores())
  mac <- tryCatch(system2("sw_vers", "-productVersion", stdout = TRUE), error = function(e) "")
  sprintf("%s, %s cores, macOS %s, %s", cpu, cores, mac, R.version.string)
}

tmp <- tempfile("molap-bench-")
dir.create(tmp)
categories <- data.frame(
  category = paste0("cat-", 0:999),
  region = paste0("region-", 0:999 %% 10),
  weight = (0:999) / 1000
)

cat("MOLAP…\n")
ours <- molap_run(molap_read_csv(dataset), as_molap(categories), tmp)
cat("dplyr…\n")
theirs_dplyr <- dplyr_run(read_csv(dataset, show_col_types = FALSE, progress = FALSE, lazy = FALSE), as_tibble(categories), tmp)
cat("data.table…\n")
theirs_dt <- data_table_run(fread(dataset, showProgress = FALSE), as.data.table(categories), tmp)
unlink(tmp, recursive = TRUE)

common <- paste0(
  "MOLAP ", molap_version(), " through its R package (bindings/r, .Call) over the C library libmolap ",
  "(Kotlin/Native, release build), timed from R with the crossing into the library; every MOLAP view (filter, ",
  "sort, computed column, join) copied into columns with molap_collect inside the timing. ", WARMUP, " warm-up runs ",
  "then ", RUNS, " timed runs per operation, the median (Sys.time). Every result checked against MOLAP's (row counts, ",
  "sums, the ids at both ends of the sorted rows, the sums, means and counts per category, the distinct values, the ",
  "CSV written read back). Unique is the distinct categories (MOLAP: select then unique). ",
  "Load average at the end of the run: ",
  tryCatch(if (file.exists("/proc/loadavg")) sub(" .*", "", readLines("/proc/loadavg")[1]) else sub("^\\{ *([0-9.]+).*", "\\1", system2("sysctl", c("-n", "vm.loadavg"), stdout = TRUE)), error = function(e) "?"),
  " (other work on the machine slows the libraries that use many threads most). "
)
notes <- list(
  dplyr = paste0(
    "dplyr ", packageVersion("dplyr"), " with readr ", packageVersion("readr"), " (read_csv with lazy = FALSE, ",
    "write_csv; vroom reads and writes on several threads), on their defaults; arrange sorts in the C locale (stable), ",
    "value counts with count(sort = TRUE)."
  ),
  data.table = paste0(
    "data.table ", packageVersion("data.table"), " on its defaults (", getDTthreads(), " threads: fread, fwrite, ",
    "forder and grouping are parallel); the computed column added by reference (:=) as data.table does, removed after ",
    "each run; the join with merge(); sorts with dt[order(...)] (radix, stable, C locale)."
  )
)

for (library in c("dplyr", "data.table")) {
  theirs <- if (library == "dplyr") theirs_dplyr else theirs_dt
  check(ours, theirs, library)
  data <- list(
    language = "R",
    library = library,
    machine = machine(),
    date = format(Sys.Date()),
    rows = as.integer(ours[["Read CSV"]][[2]][1]),
    title = paste("R: MOLAP vs", library),
    source = "benchmark/languages/r (Rscript bench.R)",
    notes = paste0(common, notes[[library]]),
    operations = lapply(operations, function(name) {
      list(name = name, molap_ms = round(ours[[name]][[1]], 3), other_ms = round(theirs[[name]][[1]], 3))
    })
  )
  file <- file.path(out_dir, paste0("r-", tolower(library), ".json"))
  writeLines(toJSON(data, auto_unbox = TRUE, pretty = 2, digits = NA), file, useBytes = TRUE)
  cat(sprintf("\n%s (%s)\n", data$title, file))
  for (o in data$operations) {
    cat(sprintf("  %-24s MOLAP %9.2f ms   %s %9.2f ms   x%.2f\n", o$name, o$molap_ms, library, o$other_ms, o$other_ms / o$molap_ms))
  }
}
