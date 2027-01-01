# molap 2027.1.0

* First release on CRAN: frames of MOLAP's C library (libmolap) read from CSV, JSON and Parquet, created from and
  converted to data frames (dates as `Date` and `POSIXct`), filtered, computed, sorted, grouped, joined, reshaped,
  described and queried with SQL, in functions that fit R's pipes.
* The libmolap of the platform (static; on Windows the DLL, installed with the package) is downloaded at installation, pinned to a version and checked against its
  SHA-256, unless `MOLAP_LIB` or pkg-config give one.
* At most two threads under `R CMD check`; `MOLAP_NUM_THREADS` sets the number of threads otherwise.
