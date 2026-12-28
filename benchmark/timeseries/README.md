# MOLAP's time-series benchmark

MOLAP against pandas, Polars, DuckDB and data.table on six time-series questions about ticks: lags, windows of rows
and of time, an exponentially weighted mean, OHLCV bins and an as-of join. It follows the
[db-benchmark](../db-benchmark/README.md)'s protocol: each solution runs on its own, answers each question twice
(run 1, run 2), materialises its answer inside the timing, and writes its time and check values to a `time.csv` in
db-benchmark's format. Then db-benchmark's `report.py` (task `timeseries`) compares the check values and writes
`benchmark/results/timeseries/timeseries-<data>.json`.

```bash
benchmark/timeseries/run.sh                     # ROWS=1e7 by default; PUBLISH=1 writes the results into the repository
SOLUTIONS="molap polars" ROWS=1e6 benchmark/timeseries/run.sh
```

It needs uv (`pyproject.toml`: pandas, Polars and NumPy at the versions of the languages benchmark, DuckDB at
db-benchmark's), R with data.table, and a JDK. The options are in the header of `run.sh`.

## Data

`datagen.py` (seed 108) writes `build/timeseries-benchmark/data/T1_<rows>_ticks.csv` and `…_quotes.csv`:

- **ticks**: `id` (one of `S00` … `S99`, at random), `time` (milliseconds since 2026-01-05 00:00 UTC, ascending, 1 to
  518 ms apart: about 30 days for 10 million rows), `price` (a random walk in cents per series), `qty` (1 … 100).
- **quotes**: a fifth as many rows, `id`, `time` (five times further apart, over the same days), `bid` (a random walk).

All the times are different, so the libraries' handling of ties (which rows of the same time a window holds, which
quote of the same time a join takes) changes no result. Every series has ticks in every hour, so no library has
empty bins to fill or leave out. Each solution turns the times into its own type when it loads the data, which is not
timed. MOLAP uses `Instant`, pandas and Polars `datetime64[ms]`/`Datetime("ms")`, and DuckDB `TIMESTAMP`.
data.table keeps the milliseconds as numbers, the way a `POSIXct` is a number of seconds.

## Questions

All within each series (`id`), the rows of a series in time order. Check values in brackets.

| Question | What | MOLAP | pandas | Polars | DuckDB | data.table |
| --- | --- | --- | --- | --- | --- | --- |
| diff price by id | price less the previous price (sum, count) | `groupBy("id").diff` | `groupby.diff` | `diff().over` | `lag()` window | `shift` |
| rolling mean 100 rows by id | mean of the last 100 prices, null for the first 99 (sum, count) | `groupBy.rolling(100).mean` | `groupby.rolling(100).mean` | `rolling_mean(100).over` | `avg` over `ROWS 99 PRECEDING`, null below 100 | `frollmean` |
| rolling sum 1 hour by id | sum of qty over (t − 1 h, t] (sum, count) | `groupBy.rolling("time", 1.hours).sum` | `groupby.rolling("1h", on=)` | `rolling_sum_by("time", "1h").over` | `sum` over `RANGE 3599999 ms PRECEDING` | adaptive `frollsum`, window lengths by `findInterval` |
| ewm mean span 20 by id | exponentially weighted mean, adjusted (pandas' default) (sum) | `groupBy.ewm(span = 20).mean` | `groupby.ewm(span=20).mean` | `ewm_mean(span=20).over` | not supported | two recursive `stats::filter` |
| resample 1 hour ohlcv by id | first, highest, lowest and last price and summed qty per hour (sums of the five) | `groupBy.resample("time", hours(1)).aggregate` | `groupby([id, Grouper(freq="1h")]).agg` | `group_by_dynamic(every="1h", group_by=)` | `time_bucket`, `arg_min`/`arg_max` | `by = .(id, time - time %% 3600000)` |
| asof join quotes by id | each tick with the last bid of its series at or before it (sum, count of bids) | `mergeAsof(quotes, "time", "id")` | `merge_asof(by="id")` | `join_asof(by="id")` | `ASOF LEFT JOIN` | rolling join `roll = TRUE` |

How each library materialises its answer:

- **MOLAP**: the column a window adds is computed when first read, so it is read inside the timing. The bins are
  aggregated, and the as-of join (a view) is copied into a column store.
- **Polars**: frames with the new column, with eager evaluation.
- **pandas**: the grouped Series or frame.
- **DuckDB**: `CREATE OR REPLACE TABLE ans AS …`, as db-benchmark's DuckDB solution does.
- **data.table**: a new `data.table`.

DuckDB has no exponentially weighted mean: its window functions cannot carry a recursion, and the closed form overflows
over 100,000 rows. data.table has none either. Its solution uses base R's recursive filter, which runs in C, once for
the weighted prices and once for the weights, the way pandas computes its adjusted mean.

## Output

In `OUT`: `time.csv`, `<solution>.log`, `loads.csv` (the load average before and after each solution),
`environment.txt` and `report.md` (run 1 as a table). The JSON has db-benchmark's format, with task `timeseries` and
data `T1_<rows>`. A question a library cannot answer is listed under the question's `errors`.
