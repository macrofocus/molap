Environment:

- JVM 25.0.5.1 (OpenJDK 64-Bit Server VM), Mac OS X aarch64, 20 processors, max heap 8192 MB, rows 1000000
- Python 3.14.6, pandas 3.1.2, numpy 2.5.5, rows 1000000, Darwin arm64, 20 processors
- Python 3.14.6, polars 2.2.0 (1 threads), Darwin arm64, 20 processors, rows 1000000
- Python 3.14.6, polars 2.2.0 (20 threads), Darwin arm64, 20 processors, rows 1000000

## Tabular operations (ms, median; lower is better)

Ratios above 1 mean MOLAP's column store is faster. Polars on all cores, and on one thread (POLARS_MAX_THREADS=1).

| Operation | MOLAP legacy | MOLAP column store | Kotlin DataFrame | pandas | Polars | Polars 1 thread | KDF / MOLAP | pandas / MOLAP | Polars / MOLAP | pandas note | Polars note |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---|
| build from columns | 139 | 29.32 | 27.43 | 27.77 | 35.95 | 36.62 | 0.94× | 0.95× | 1.23× |  |  |
| build from objects | 258 | 48.78 | 134 | 299 | 509 | 506 | 2.75× | 6.12× | 10.43× |  |  |
| sum of a column | 8.70 | 1.03 | 4.86 | 0.39 | 0.11 | 0.11 | 4.74× | 0.38× | 0.11× |  |  |
| sum of a column (both cached) | — | 0.00 | 0.00 | 0.37 | 0.10 | 0.12 | 9.00× | 744.60× | 198.00× | pandas caches nothing | Polars caches nothing |
| mean, min and max of a column | — | 0.97 | 14.42 | 1.84 | 0.48 | 0.47 | 14.80× | 1.89× | 0.49× |  |  |
| read every cell of a column (by key) | 8.99 | 3.96 | 1.00 | 53.42 | 52.11 | 51.97 | 0.25× | 13.49× | 13.16× | Python loop over the NumPy array | Python loop over the NumPy array |
| read every cell unboxed (MOLAP DoubleColumn) | — | 0.99 | 0.98 | — | — | — | 0.99× | — | — |  |  |
| read every cell unboxed (TypedColumn.getDouble) | — | 1.66 | 1.01 | — | — | — | 0.61× | — | — |  |  |
| read every cell (row-wise df[r][c]) | 7.39 | 14.18 | 16.73 | 5,830 | 962 | 971 | 1.18× | 411.26× | 67.82× | df.at[r, c] | df[r, c] |
| filter value > 0.5 (row predicate) | 19.45 | 21.03 | 42.49 | 1,966 | 300 | 318 | 2.02× | 93.50× | 14.26× | apply(axis=1) | map_rows |
| filter value > 0.5 (column predicate) | — | 6.00 | 47.86 | 7.86 | 1.29 | 2.54 | 7.97× | 1.31× | 0.21× |  |  |
| filter (column predicate), then copy | — | 7.14 | 39.74 | 10.16 | 1.26 | 2.35 | 5.57× | 1.42× | 0.18× |  | filter copies already |
| sort by value | 37.15 | 22.13 | 617 | 126 | 13.21 | 45.97 | 27.90× | 5.69× | 0.60× |  |  |
| sort by value, then copy (toColumnStore) | — | 27.71 | 628 | 126 | 13.23 | 44.24 | 22.66× | 4.56× | 0.48× |  | sort copies already |
| sort by category (strings) | 28.18 | 4.20 | 424 | 249 | 30.69 | 329 | 100.97× | 59.15× | 7.30× |  | stable |
| sort by category, value descending | 103 | 27.11 | 1,197 | 195 | 38.89 | 281 | 44.16× | 7.19× | 1.43× |  |  |
| group by category, sum value | 166 | 3.63 | 104 | 20.70 | 10.38 | 22.08 | 28.80× | 5.71× | 2.86× |  |  |
| group by category: sum, mean, count | — | 3.74 | 106 | 25.37 | 9.28 | 30.33 | 28.44× | 6.78× | 2.48× |  |  |
| group by category and qty, sum value | — | 8.74 | 1,283 | 48.26 | 14.81 | 59.07 | 146.84× | 5.52× | 1.69× |  |  |
| group by again (MOLAP views cached) | 0.06 | 0.00 | 87.48 | 19.03 | 11.31 | 21.83 | 437376.00× | 95146.00× | 56544.50× | pandas computes again | Polars computes again |
| distinct categories | — | 1.09 | 38.95 | 19.67 | 10.18 | 13.63 | 35.67× | 18.01× | 9.32× |  | keep first, in order (as MOLAP and pandas) |
| inner join on category (rows) | — | 7.38 | 129 | 59.86 | 6.12 | 24.62 | 17.50× | 8.11× | 0.83× |  |  |
| inner join on category, then copy | — | 6.86 | 125 | 64.13 | 5.85 | 24.53 | 18.20× | 9.34× | 0.85× |  | join copies already |
| inner join on category, sum a joined column | — | 4.00 | 136 | 60.99 | 6.65 | 24.59 | 33.94× | 15.25× | 1.66× |  |  |
| add value * qty (row lambda), sum it | — | 26.26 | 31.70 | 2,800 | 338 | 329 | 1.21× | 106.64× | 12.86× | apply(axis=1) | map_rows |
| add value * qty (column expression), sum it | — | 2.08 | 31.94 | 2.12 | 1.84 | 1.59 | 15.33× | 1.02× | 0.88× |  |  |
| describe | — | 50.80 | 337 | 66.80 | 7.44 | 24.33 | 6.63× | 1.32× | 0.15× |  |  |
| value counts of category | — | 15.94 | 24.54 | 13.28 | 13.79 | 13.13 | 1.54× | 0.83× | 0.87× |  |  |
| pivot counts category × qty | — | 13.06 | 688 | 47.97 | 19.40 | 123 | 52.70× | 3.67× | 1.48× |  |  |
| left join on category, sum a joined column | — | 3.86 | 146 | 62.37 | 6.68 | 22.50 | 37.80× | 16.14× | 1.73× |  |  |
| semi join (filterJoin) on half the categories | — | 5.59 | 77.42 | 31.43 | 3.99 | 23.23 | 13.84× | 5.62× | 0.71× |  |  |
| anti join (excludeJoin) on half the categories | — | 5.17 | 81.09 | 31.35 | 3.89 | 22.76 | 15.68× | 6.06× | 0.75× |  |  |
| join with a condition (10000 rows × 100 ranges) | — | 9.64 | 35.70 | 17.16 | 1.82 | 2.05 | 3.70× | 1.78× | 0.19× | cross merge + mask | join_where |
| join with a condition (10000 rows × 100 ranges, lambda) | — | 29.18 | 63.12 | — | — | — | 2.16× | — | — |  |  |
| sort by category ascending, value descending | — | 26.06 | 1,264 | 203 | 40.57 | 290 | 48.51× | 7.79× | 1.56× |  |  |
| update where value > 0.5, sum it | — | 5.69 | 60.82 | 3.52 | 1.28 | 1.63 | 10.69× | 0.62× | 0.22× |  | when/then/otherwise |
| update where value > 0.5 (lambda of the row and value), sum it | — | 14.90 | 54.35 | — | — | — | 3.65× | — | — |  |  |
| convert qty to Double, sum it | — | 1.33 | 12.88 | 1.93 | 0.48 | 1.26 | 9.66× | 1.45× | 0.36× |  |  |
| gather value and qty into rows | — | 11.08 | 215 | 16.57 | 8.86 | 11.56 | 19.43× | 1.50× | 0.80× |  | unpivot |
| median of a column | — | 8.10 | 140 | 11.35 | 0.59 | 2.51 | 17.35× | 1.40× | 0.07× |  |  |
| standard deviation of a column | — | 2.04 | 10.73 | 5.13 | 0.67 | 0.72 | 5.26× | 2.52× | 0.33× |  |  |
| group by category: median value | — | 13.35 | 221 | 32.43 | 6.50 | 17.01 | 16.56× | 2.43× | 0.49× |  |  |
| group by category: std value | — | 4.59 | 90.59 | 20.53 | 5.91 | 19.11 | 19.76× | 4.48× | 1.29× |  |  |
| group by category: first row of each | — | 2.86 | 58.68 | 34.79 | 6.26 | 13.85 | 20.53× | 12.17× | 2.19× |  |  |
| group by category: row of the smallest value | — | 2.73 | 137 | 20.38 | 6.88 | 30.01 | 50.10× | 7.45× | 2.52× |  | all().get(arg_min()) |
| pivot matches category × qty | — | 10.75 | 654 | 48.80 | 19.79 | 128 | 60.83× | 4.54× | 1.84× |  |  |
| group by category: sort within, first row | — | 32.44 | 367 | 208 | 7.34 | 29.29 | 11.32× | 6.40× | 0.23× | sort_values + drop_duplicates | all().sort_by().first() |
| sum across value and qty per row (rowSum) | — | 5.73 | 3,233 | 7.63 | 2.29 | 2.53 | 564.67× | 1.33× | 0.40× |  |  |
| sum across value and qty per row (rowSum in a row lambda) | — | 25.67 | 3,200 | — | — | — | 124.63× | — | — |  |  |
| cumulative sum of value | — | 2.78 | 11.56 | 6.08 | 4.55 | 4.35 | 4.16× | 2.19× | 1.64× |  |  |
| correlation of value and qty | — | 4.90 | 80.06 | 10.67 | 5.95 | 7.25 | 16.33× | 2.18× | 1.21× |  |  |
| shuffle, then copy | — | 9.85 | 116 | 48.07 | 7.05 | 17.73 | 11.79× | 4.88× | 0.72× |  |  |
| concat with itself, then copy | — | 17.10 | 53.99 | 2.70 | 4.57 | 9.32 | 3.16× | 0.16× | 0.27× |  | rechunk=True (a copy) |
| parse 200000 decimals from strings | — | 7.89 | 15.40 | 37.92 | 3.59 | 3.67 | 1.95× | 4.81× | 0.46× |  |  |
| edit a cell, read filter + group + sort again | — | 29.01 | 386 | 80.56 | 17.68 | 36.34 | 13.32× | 2.78× | 0.61× |  |  |
| parse CSV (200000 rows, 6 MB) | — | 12.12 | 34.36 | 21.17 | 4.07 | 11.07 | 2.83× | 1.75× | 0.34× | C engine |  |
| write CSV (200000 rows) | — | 3.68 | 111 | 212 | 4.81 | 21.08 | 30.23× | 57.52× | 1.31× |  |  |
| write JSON (200000 rows) | — | 60.02 | 175 | 105 | 30.50 | 31.09 | 2.91× | 1.75× | 0.51× |  |  |
| many keys: group by user, sum value | — | 7.87 | 2,881 | 217 | 12.71 | 100 | 366.09× | 27.58× | 1.62× |  |  |
| many keys: distinct users | — | 6.61 | 234 | 81.72 | 25.24 | 81.60 | 35.43× | 12.36× | 3.82× |  |  |
| many keys: sort by user | — | 280 | 810 | 302 | 31.03 | 243 | 2.89× | 1.08× | 0.11× |  |  |
| many keys: inner join on user | — | 24.03 | 205 | 130 | 5.63 | 31.87 | 8.53× | 5.39× | 0.23× |  |  |
| retained heap (MB) | 72.00 | 18.00 | 54.00 | 37.00 | 29.00 | 29.00 | 3.00× | 2.06× | 1.61× | memory_usage(deep=True) | estimated_size() |
| parse CSV (200000 rows, pyarrow engine) | — | — | — | 5.07 | — | — | — | — | — | pandas only |  |

