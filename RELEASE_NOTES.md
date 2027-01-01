Release notes
=============

## 2027.2.0 (not released yet)

- Rust: the crates `molap` and `molap-sys` are on crates.io (`cargo add molap`), for macOS (Apple silicon), Linux (x86_64,
  aarch64) and, which they did not build on, Windows (x86_64, MSVC and GNU). Dates fill nulls (`fill_null`), a column read as
  another type is an error rather than zeros, and a column without values keeps its type.
- R: the package installs from GitHub, `remotes::install_github("macrofocus/molap", subdir = "bindings/r")`, on macOS (Apple
  silicon), Linux (x86_64, aarch64) and, which it did not, on Windows (x86_64).
- The text columns of Parquet files are read several times faster where their values repeat: the distinct strings are
  taken from the dictionaries and the bytes of the file, each made a string once, in parallel on the JVM. They were made
  a string per row, then looked up one by one again when a column was grouped, joined or sorted.
- `readCsv` codes the strings of large texts faster, and `ColumnStoreDataFrame.readCsv(text, columns)` reads only the
  columns of these names.

## 2027.1.0 (1 January 2027)

The release that 2027.0.0 was the pre-release of.

- MOLAP is on maven.macrofocus.com only, no longer on Maven Central, which keeps 2027.0.0: add
  `maven("https://maven.macrofocus.com/releases")` to the repositories of the build.
- `readCsv` and `parse` read the integers too large for an `Int` as `Long` (`i64`), as `readJson` does. They were
  `Double`, which made identifiers of more than about 16 digits equal to others in groups and joins. Integers too large
  for a `Long` are still `Double`. Reported by [Subhash Gottumukkala](https://github.com/subhashhhhhh).
- Joins match keys of numbers of different types if they are exactly equal: `1` and `1.0`, an `Int` and a `Long` among
  several keys. The key column of a right or full join is of a type that holds the numbers of both sides, those of the
  right are no longer cut to the type of the left when the result is copied.
- `molap-raster` opens the datasets at a location whatever their format: `ArrayLocations` and `ZarrLocations`, with
  `ArraySelection` for what to read of them, written after a `#`. In a browser with Wasm, also the files and folders the
  user picked or dropped (`BrowserPickedFiles`, `BrowserZarrStores`), and `BrowserDataAccess` in `molap` for the headers
  and the cookies sent to a server of data.
- The geometries are those of [KTS](https://github.com/macrofocus/kts) 2027.1.0.

## 2027.0.0 (28 December 2026)

The first public version of MOLAP, and a pre-release of 2027.1.0, planned for 1 January 2027. It is complete and tested,
but its API may still change before 2027.1.0.

- The source is under the Apache License 2.0, and the artifacts are on Maven Central, group `org.molap`.
- The geometries are those of [KTS](https://github.com/macrofocus/kts) 2027.0.0.
- The package for JavaScript and TypeScript is on npm: `npm install @macrofocus/molap`.
- The bindings for Python, R, C#, Dart, Elixir, Rust and Swift are built from the repository. They are not on their
  registries yet.
