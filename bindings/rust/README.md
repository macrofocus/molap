# molap

Data frames in Rust: CSV, JSON and Parquet, filters and computed columns in an expression language, sorting, grouping,
joins, reshaping, statistics and SQL. A safe binding over the C library of [MOLAP](https://www.molap.org), the data frame
library of Macrofocus.

```sh
cargo add molap
```

```rust,no_run
let sales = molap::DataFrame::read_csv("sales.csv")?;
let big = sales.filter("units >= 5")?.with_column("revenue", "units * price")?;
println!("{}", big.sql("SELECT city, SUM(revenue) AS revenue FROM self GROUP BY city")?);
# Ok::<(), molap::Error>(())
```

- [The guide](https://www.molap.org/documentation/rust/), with examples of every operation
- [The source](https://github.com/macrofocus/molap), and where to report a problem

## What to know before using it

**MOLAP is written in Kotlin** and compiled to native code; there is no JVM. Its C library, libmolap, is not compiled by
cargo: the crate `molap-sys` downloads it already built when it is compiled first (7 to 11 MB, from www.molap.org, with
`curl` and `tar`), and checks it against the SHA-256 that is in the crate. To build without a network, or with a library
of your own, give the absolute path of the folder of `libmolap.a` (on Windows, of `molap.dll`) in `MOLAP_LIB_DIR`.

| Target | libmolap |
|---|---|
| macOS on Apple silicon | in the program |
| Linux x86_64 and aarch64 (glibc) | in the program |
| Windows x86_64 (MSVC and GNU) | `molap.dll`, which the build puts beside the program: ship it with the program |

On Windows, `cargo run` and `cargo test` find the DLL, but `cargo install` leaves it behind: copy `molap.dll`
beside the program, or into a folder of the `PATH`, from `target/release` of a build or from
[the archive of libmolap](https://www.molap.org/installers/libmolap/2027.1.0/libmolap-2027.1.0-windows-x86_64.tar.gz).

There is none for the other targets: macOS on Intel, Windows on ARM, musl (Alpine Linux), WebAssembly.

Rust 1.85 or later.

**The version is that of MOLAP**, by year: the API of this crate may change with the first number, so once a year at most.

## Licence

Apache 2.0. libmolap contains other open source software, whose notices are in `THIRD-PARTY-NOTICES.txt` and
`THIRD-PARTY-NOTICES-LIBRARIES.txt`: include them with a program you distribute.
