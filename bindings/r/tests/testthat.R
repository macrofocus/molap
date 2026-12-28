# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# At most two threads, as the CRAN policy asks of checks (read by libmolap at its first parallel operation)
if (!nzchar(Sys.getenv("MOLAP_NUM_THREADS"))) Sys.setenv(MOLAP_NUM_THREADS = "2")

library(testthat)
library(molap)

test_check("molap")
