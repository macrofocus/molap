# MOLAP in every language: the common benchmark

Each language binding of MOLAP (`bindings/<language>`, over the C library `api/include/molap.h`, or the
JavaScript package, or MOLAP itself on the JVM) is timed against the popular data frame library of its language on the
same data and the same operations (Kotlin/Wasm, which has no library of its own, against DuckDB-Wasm and against MOLAP's Kotlin/JS: `wasm`, below), so that the results line up across languages on the website
(`benchmark/results/languages/<language>-<library>.json`).

## Data

- `build/dataframe-benchmark/dataset.csv`: 1,000,000 rows, `id` (int), `category` (`cat-0` … `cat-999`, string),
  `value` (double in [0, 1)), `qty` (int in [1, 50]). Written by `benchmark/run.sh` (the JVM benchmark); if
  missing, `python3 benchmark/languages/make_dataset.py` writes the same file.
- The table of categories for the join, built in memory: 1,000 rows, `category` = `cat-<i>`, `region` = `region-<i % 10>`
  (string), `weight` = `i / 1000.0` (double).

## Operations

Names exactly as below. Every result is materialised (MOLAP's views with `collect`, lazy APIs collected) and its
size or a checksum checked against MOLAP's, so that no library is timed doing less.

| Name | What |
| --- | --- |
| Read CSV | Read `dataset.csv` into a frame (types inferred) |
| Filter | Rows with `value > 0.5`, materialised |
| Computed column | `value * qty` as a new column `amount`, materialised |
| Sort by value | All rows sorted by `value` ascending, materialised |
| Sort by category | All rows sorted by `category` ascending (stable), materialised |
| Group by, sum | Per `category`: the sum of `value` |
| Group by, 3 aggregates | Per `category`: sum of `value`, mean of `qty`, count of rows |
| Join | Inner join with the categories on `category`, materialised |
| Filter, group by | Rows with `value > 0.5`, then per `category` the sum of `qty` |
| Unique | The distinct values of `category` |
| Value counts | The number of rows per `category` |
| Write CSV | The frame written as CSV to a temporary file |

## Timing

- Each operation 2 warm-up runs, then 5 timed runs; report the median in milliseconds (wall clock), from the language
  itself (the cost of crossing into the C library is part of MOLAP's time).
- Libraries on their defaults (all cores where they use them); say so in `notes`.
- Record the machine, the versions of the language, MOLAP and the other library.

## Running them all

On a Mac, this script and those of the other benchmarks (`benchmark/run.sh`, db-benchmark, time series, raster) run
through `benchmark/quiet-mac.sh`: the analysis of Photos is paused and the backups that Time Machine starts are
cancelled until the end of the run; the indexing of Spotlight too, if `sudo` asks for no password (`sudo -v` first).
`QUIET=0` leaves them; `quiet-mac.sh resume` continues them after a run that was killed.

`benchmark/languages/run-all.sh` builds libmolap, the npm package and the harnesses, installs the Python libraries
(pinned) with MOLAP's binding in `build/language-benchmark/pyenv` and MOLAP's R package in `build/language-benchmark/rlib`,
then runs each language one after the other (`LANGS="rust python"` for some, `SKIP_SETUP=1` to keep what is built),
recording the load average before and after each in `build/language-benchmark/loads.csv`.
`wasm` (`./gradlew :molap-benchmark-wasm:bench`) compiles one Kotlin program, through `org.molap.api.Frame`, to Kotlin/JS
and to Kotlin/Wasm, runs both on Node.js with DuckDB-Wasm between them (`wasm/duckdb/bench.mjs`, its synchronous build, in
SQL), checks that the three give the same values and writes `wasm-duckdb.json` and `wasm-kotlin-js.json`, Kotlin/Wasm as
MOLAP in both (`molap-api` has a `wasmJs` target for it).
`python3 benchmark/compare.py` then lines up every file, with the Kotlin, geospatial and db-benchmark results, in
`benchmark/results/comparison.md` (MOLAP on each platform, every library ranked by the geometric mean of its times).
The JavaScript libraries are timed in five starts of Node.js, the median of each time kept (`javascript/starts.mjs`): about
one start in six on the Mac is 25 % slower from its first operation to its last, with the same code.
The Kotlin files come from `benchmark/run.sh` through `benchmark/kotlin_json.py`, the geospatial ones through
`geo_json.py`, which run.sh calls itself.

## Output

`benchmark/results/languages/<language>-<library>.json` (lower case, e.g. `python-polars.json`):

```json
{
  "language": "Python",
  "library": "Polars",
  "machine": "Apple M1 Ultra, 20 cores, macOS 26",
  "date": "2026-12-07",
  "rows": 1000000,
  "title": "Python: MOLAP vs Polars",
  "source": "benchmark/languages/python (python bench.py)",
  "notes": "…versions, threads…",
  "operations": [{ "name": "Read CSV", "molap_ms": 120.0, "other_ms": 95.0 }]
}
```

The benchmarks page of the MOLAP website (`www/www-molap`, `Benchmarks.kt`) draws a chart for each file of
`benchmark/results/languages` and counts, in its summary, on how many operations MOLAP is faster or slower
(by more than 5 %), with the load average when the notes give one ("Load average …: 3.9"). The results on Linux are in the
same folders under `benchmark/results/linux-x86_64` (`compare.py benchmark/results/linux-x86_64`) and have
their own page, `/benchmarks/linux/`: run there, then copied, without Swift, whose library is Apple's. The sentence of
each chart, with its counts and factors, is written from the results (`Results.verdict`). A new file needs its name in
the list of `Benchmarks.kt` and a section of `MolapSite.kt`. Optional numeric fields of an operation (such as
`molap_parallel_ms` or `polars_one_thread_ms`) are shown in the table under its chart. `kotlin-dataframe.json` comes
from the benchmark of `benchmark/kotlin-dataframe`, `geopandas.json` from `benchmark/COMPARISON.md`.
