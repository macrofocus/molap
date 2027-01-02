Release notes
=============

## 2027.1.1 (not released yet)

- Dates and times of different types are compared, in SQL and in the expressions of `filter`, `add` and calculated columns: an
  `Instant` with a date and time without a zone or a date, and each with an ISO text, those without a zone in UTC; in SQL also as
  the keys of joins. Such a comparison gave no rows, or with `<>` all of them, without an error. `at > '2027-01-01 05:00'` is
  enough where `TO_DATETIME(at) > TO_DATETIME('2027-01-01 05:00')` was needed. A text that is no date or time is now an error, as
  in `day > 'yesterday'`, and in SQL `DATE '2027-02-30'`; a calculated column keeps the error and gives nulls where a
  row needs the comparison. `GREATEST` and `LEAST` of several types give values of one, `NULLIF` finds times of two types equal,
  in SQL too. Filters and calculated columns that were saved with such a comparison show other, right rows.
- The functions of dates and times also read a text with an offset that has a blank before the time or no seconds, as
  `2027-01-01 05:00Z`.
- `ExpressionParser.parse(expression, schema)` also checks the texts of an expression that are compared with dates.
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
- Python and .NET: the packages are on PyPI (`pip install molap`) and NuGet (`dotnet add package Molap`), with the C library
  for macOS on Apple silicon, Linux (x86_64 and aarch64) and Windows (x86_64), and tested on each. Python 3.11 or later,
  .NET 10 or later. Neither looks for the library in the current directory any more. They are
  of version 2027.1.0, with a C library that already has the corrections below; the libmolap 2027.1.0 that the bindings of
  the other languages download has them from 2027.1.1 on.
- The C library no longer gives made-up values: a column read as another type (`molap_column_f64`, `_i32`, `_i64`, `_bool`)
  was NaN, 0 or false, or the low bits of a larger number, and is now an error, as is a null filled with an integer too large
  for the column. Whole numbers are read from any column of numbers that they fit.
- `molap_head`, `molap_tail` and `molap_slice` take more rows than fit 32 bits, whose low bits alone counted.
- A negative number of rows is an error; it gave a frame of height -1, or rows that were not there.
- `readJson` reads the integers too large for a `Long` as `Double`, as `readCsv` does: 18446744073709551623 was 7.
- The C library reads unsigned 64-bit integers of Parquet that are too large for an `i64` as `f64`; they were negative.
- Expressions and SQL nested more than 200 levels deep are an error; they ended the program once the stack was full.
- A column without any value can be filled with a value of any type, whose type it then has.
- A column of bytes read as text is in hexadecimal, as in CSV and JSON; it was the address of an object.
- A column of 2 GiB of text or more (`molap_column_str`) no longer crashes the program, and the Python binding reads it.
- Two columns of the same name, from a rename, a join or a melt, are an error at once rather than a frame that fails later.
- A column built with a type keeps it when all its values are null, or when there are none.
- `molap_to_csv`, and `molap_column_name`, are an error for text with the character NUL, which ended the result (`molap_write_csv_file` writes it).
- On Windows, files are found whatever the characters of their path.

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
