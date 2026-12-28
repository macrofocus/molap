# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Downloads the static libmolap of a platform for the installation of the package, and checks its SHA-256 against
# tools/libmolap.sha256; run by configure (and configure.win) as
#   Rscript tools/libmolap.R <platform> <destination folder>
# <platform> is darwin-arm64, linux-x86_64, linux-aarch64 or windows-x86_64. The archive is unpacked into the
# destination (lib/libmolap.a, include/molap.h). It comes from https://www.molap.org/installers/libmolap/<version>/,
# or from MOLAP_DOWNLOAD_URL (a folder of the archives: https or file). Exits with status 1, saying why, if the
# platform has no archive, the download fails or the archive is not the one listed; configure then fails with what
# to do instead.
args <- commandArgs(trailingOnly = TRUE)
platform <- args[1]
destination <- args[2]
fail <- function(...) {
  message("configure: ", ...)
  quit(save = "no", status = 1)
}
sums <- read.table("tools/libmolap.sha256", col.names = c("sha256", "file"), stringsAsFactors = FALSE)
file <- grep(paste0("^libmolap-.*-", platform, "\\.tar\\.gz$"), sums$file, value = TRUE)
if (length(file) != 1) fail("no static libmolap for ", platform, " is listed in tools/libmolap.sha256")
version <- sub("^libmolap-(.*)-[^-]+-[^-]+\\.tar\\.gz$", "\\1", file)
base <- Sys.getenv("MOLAP_DOWNLOAD_URL", paste0("https://www.molap.org/installers/libmolap/", version))
url <- paste0(sub("/$", "", base), "/", file)

archive <- tempfile(fileext = ".tar.gz")
on.exit(unlink(archive), add = TRUE)
options(timeout = max(600, getOption("timeout")))
message("configure: downloading ", url)
ok <- tryCatch(utils::download.file(url, archive, mode = "wb", quiet = TRUE) == 0, error = function(e) {
  message("configure: ", conditionMessage(e))
  FALSE
}, warning = function(w) {
  message("configure: ", conditionMessage(w))
  FALSE
})
if (!ok || !file.exists(archive)) fail("could not download ", url)

sha256 <- function(path) {
  if (exists("sha256sum", envir = asNamespace("tools"))) return(unname(get("sha256sum", asNamespace("tools"))(path)))
  for (tool in list(c("shasum", "-a", "256"), c("sha256sum"), c("openssl", "dgst", "-sha256", "-r"))) {
    if (nzchar(Sys.which(tool[1]))) {
      out <- tryCatch(system2(tool[1], c(tool[-1], shQuote(path)), stdout = TRUE), error = function(e) character())
      if (length(out)) return(sub("^([0-9a-fA-F]{64}).*$", "\\1", out[1]))
    }
  }
  NA_character_
}
actual <- tolower(sha256(archive))
expected <- tolower(sums$sha256[sums$file == file])
if (is.na(actual)) fail("no way to compute the SHA-256 of ", file, " (R >= 4.5, shasum, sha256sum or openssl)")
if (actual != expected) fail("the SHA-256 of ", file, " is ", actual, ", not ", expected, " (tools/libmolap.sha256)")

dir.create(destination, recursive = TRUE, showWarnings = FALSE)
unpacked <- tempfile()
on.exit(unlink(unpacked, recursive = TRUE), add = TRUE)
if (utils::untar(archive, exdir = unpacked) != 0) fail("could not unpack ", file)
root <- file.path(unpacked, sub("\\.tar\\.gz$", "", file))
for (folder in c("lib", "include")) {
  dir.create(file.path(destination, folder), showWarnings = FALSE)
  file.copy(list.files(file.path(root, folder), full.names = TRUE), file.path(destination, folder), overwrite = TRUE)
}
if (!file.exists(file.path(destination, "lib", "libmolap.a"))) fail(file, " holds no lib/libmolap.a")
message("configure: libmolap ", version, " for ", platform, " in ", destination)
