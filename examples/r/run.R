# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Runs the examples of the website, each file a page of the guide and each example a test, in a folder of their own
# holding sales.csv (the table of sales of the Kotlin examples):
#   Rscript examples/r/run.R        (with the package molap installed, see bindings/r)
library(testthat)
library(molap)

args <- commandArgs(trailingOnly = FALSE)
script <- sub("^--file=", "", args[grep("^--file=", args)])
here <- normalizePath(dirname(if (length(script)) script else "."))
sales <- file.path(here, "..", "kotlin", "src", "test", "resources", "sales.csv")

# test_file runs a file in its own folder: the files are copied next to sales.csv
work <- tempfile("molap-examples-")
dir.create(work)
invisible(file.copy(sales, file.path(work, "sales.csv")))
files <- setdiff(list.files(here, pattern = "\\.R$"), "run.R")
invisible(file.copy(file.path(here, files), work))
failed <- FALSE
for (f in files) {
  results <- as.data.frame(test_file(file.path(work, f), reporter = "summary", stop_on_failure = FALSE))
  failed <- failed || any(results$failed > 0) || any(results$error)
}
unlink(work, recursive = TRUE)
if (failed) quit(status = 1)
