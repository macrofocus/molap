# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# The terra solution of the raster benchmark (README.md), with exactextractr for the zones.
#
#   Rscript raster-terra.R <data name> <data dir> <time.csv>
#
# The bands read into memory (toMemory), the zones made polygons of sf and the points a matrix, not timed. Each question
# answered twice (run 1, run 2), its answer a raster in memory, a data frame or a vector, and its time and check values
# appended to the time.csv in db-benchmark's format, as the other solutions do. The zones by exactextractr, which
# weighs each cell by the share of it a zone covers, as MOLAP does: terra's own extract takes the cells whose center
# is inside, as PostGIS does; on these zones, on the edges of cells, both give the same.
suppressPackageStartupMessages({
  library(terra)
  library(sf)
  library(exactextractr)
})

args <- commandArgs(trailingOnly = TRUE)
data <- args[1]; dir <- args[2]; time_csv <- args[3]

t0 <- Sys.time()
tif <- toMemory(rast(file.path(dir, sprintf("%s.tif", data))))
b1 <- tif[[1]]
b2 <- tif[[2]]
zones_df <- read.csv(file.path(dir, sprintf("%s_zones.csv", data)))
zones <- st_sf(id = zones_df$id, geometry = st_as_sfc(sprintf("POLYGON((%s %s, %s %s, %s %s, %s %s, %s %s))",
  zones_df$xmin, zones_df$ymin, zones_df$xmax, zones_df$ymin, zones_df$xmax, zones_df$ymax, zones_df$xmin, zones_df$ymax,
  zones_df$xmin, zones_df$ymin), crs = 2056))
points_df <- read.csv(file.path(dir, sprintf("%s_points.csv", data)), colClasses = c("integer", "numeric", "numeric"))
points <- cbind(points_df$x, points_df$y)
in_rows <- ncell(b1)
cat(sprintf("read %s: %d x %d cells, %d zones, %d points in %.1f s (in memory: %s)\n", data, ncol(b1), nrow(b1),
  nrow(zones), nrow(points), as.numeric(Sys.time() - t0, units = "secs"), inMemory(b1)))
version <- sprintf("%s (exactextractr %s)", packageVersion("terra"), packageVersion("exactextractr"))

fmt <- function(v) {
  v <- as.numeric(v)
  if (v == round(v) && abs(v) < 2^53) format(v, scientific = FALSE) else sub("\\.?0+$", "", formatC(v, format = "f", digits = 3))
}

log_row <- function(question, out_rows, out_cols, run, t, chk, chk_time) {
  header <- !file.exists(time_csv) || file.size(time_csv) == 0
  row <- data.frame(nodename = Sys.info()[["nodename"]], batch = Sys.getenv("BATCH"), timestamp = sprintf("%.3f", as.numeric(Sys.time())),
    task = "raster", data = data, in_rows = in_rows, question = question, out_rows = out_rows, out_cols = out_cols,
    solution = "terra", version = version, git = "", fun = "terra", run = run, time_sec = sprintf("%.3f", t),
    mem_gb = "", cache = "TRUE", chk = chk, chk_time_sec = sprintf("%.3f", chk_time), comment = "", on_disk = "FALSE",
    machine_type = Sys.getenv("MACHINE_TYPE", "local"))
  write.table(row, time_csv, append = !header, col.names = header, row.names = FALSE, sep = ",", quote = FALSE)
}

# The rows of an answer: the cells of a raster, the rows of a data frame, the length of a vector
rows <- function(ans) if (inherits(ans, "SpatRaster")) ncell(ans) else if (is.data.frame(ans)) nrow(ans) else length(ans)
columns <- function(ans) if (inherits(ans, "SpatRaster")) nlyr(ans) else if (is.data.frame(ans)) ncol(ans) else 1L

question <- function(name, answer, check) {
  for (run in 1:2) {
    invisible(gc())
    t <- system.time(ans <- answer())[["elapsed"]]
    c0 <- Sys.time()
    chk <- paste(vapply(check(ans), fmt, ""), collapse = ";")
    ct <- as.numeric(Sys.time() - c0, units = "secs")
    log_row(name, rows(ans), columns(ans), run, t, chk, ct)
    cat(sprintf("%s, run %d: %.3f s, %d rows, chk %s\n", name, run, t, rows(ans), chk))
    rm(ans)
  }
}

# The number of cells with a value and their sum
count_sum <- function(r) {
  v <- values(r, mat = FALSE)
  c(sum(!is.na(v)), sum(v, na.rm = TRUE))
}

question("summary statistics",
  function() global(b1, c("notNA", "sum", "mean", "std", "min", "max"), na.rm = TRUE),
  function(ans) unlist(ans[1, ]))
question("map algebra normalized difference",
  function() (b2 - b1) / (b2 + b1),
  count_sum)
rcl <- matrix(c(0, 20, 1, 20, 40, 2, 40, 60, 3, 60, 80, 4, 80, 100, 5), ncol = 3, byrow = TRUE)
question("reclassify into 5 classes",
  function() classify(b1, rcl, right = FALSE, include.lowest = TRUE),
  count_sum)
question("block means 10x10",
  function() aggregate(b1, fact = 10, fun = "mean", na.rm = TRUE),
  count_sum)
question("zonal statistics 10k zones",
  function() exact_extract(b1, zones, c("count", "sum", "mean", "min", "max"), progress = FALSE),
  function(ans) vapply(ans, function(column) sum(column, na.rm = TRUE), 0))
question("values at 1M points",
  function() extract(b1, points, method = "simple")[[1]],
  function(ans) c(sum(!is.na(ans)), sum(ans, na.rm = TRUE)))
cat(sprintf("terra %s, GDAL %s\n", version, gdal()))
