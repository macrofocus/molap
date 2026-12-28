# molap

Data frames of [MOLAP](https://www.molap.org), the data frame library of Macrofocus, in Rust: a safe binding over its
C library, libmolap. Reading CSV, JSON and Parquet, filters and computed columns in MOLAP's expression language,
sorting, grouping, joins, reshaping, statistics and SQL.

```rust
let sales = molap::DataFrame::read_csv("sales.csv")?;
let big = sales.filter("units >= 5")?.with_column("revenue", "units * price")?;
println!("{}", big.sql("SELECT city, SUM(revenue) AS revenue FROM self GROUP BY city")?);
```

libmolap is linked by the crate `molap-sys`: statically, from the archive of the target it downloads at build time
(macOS arm64, Linux x86_64 and aarch64, Windows x86_64 with MinGW), pinned and checked by SHA-256; or from
`MOLAP_LIB_DIR`. With MSVC, `molap.dll` is copied beside the programs and must ship with them.

Documentation: <https://www.molap.org/documentation/>
