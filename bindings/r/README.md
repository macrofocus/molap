# molap

Data frames of [MOLAP](https://www.molap.org), the data frame library of Macrofocus, in R, through its C library
(libmolap): reading CSV, JSON and Parquet, filters and computed columns in MOLAP's expression language, sorting,
grouping, joins, reshaping, statistics and SQL, in functions that fit R's pipe, with conversion to and from data frames.

```r
install.packages("remotes")
remotes::install_github("macrofocus/molap", subdir = "bindings/r")
```

```r
library(molap)

sales <- molap_read_csv("sales.csv")
sales |>
  molap_filter("units >= 5") |>
  molap_with_column("revenue", "units * price")
sales |> molap_sql("SELECT city, SUM(units) AS units FROM self GROUP BY city ORDER BY units DESC")
```

If GitHub refuses the request (it limits the anonymous ones of a network):

```r
remotes::install_url("https://github.com/macrofocus/molap/archive/HEAD.tar.gz", subdir = "bindings/r")
```

R 4.1 or later, and a C compiler (Xcode's command line tools on macOS, Rtools on Windows, gcc on Linux). The installation
downloads libmolap from www.molap.org and checks it against the SHA-256 in `tools/libmolap.sha256`: for macOS on Apple
silicon, Linux (x86_64 and aarch64, with glibc, not Alpine) and Windows (x86_64). Elsewhere, `MOLAP_LIB` gives the path of a
libmolap and `MOLAP_INCLUDE` the folder of `molap.h`.

The package is not on CRAN.

Documentation: <https://www.molap.org/documentation/r/> · Source and issues: <https://github.com/macrofocus/molap> ·
Apache License 2.0
