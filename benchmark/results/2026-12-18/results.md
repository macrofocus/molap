Environment:

- Python 3.14.6, pandas 3.1.2, numpy 2.5.5, geopandas 1.2.1, shapely 2.2.0 (GEOS 3.14.1), Darwin arm64, 20 processors
- JVM 25.0.5.1 (OpenJDK 64-Bit Server VM), Mac OS X aarch64, 20 processors, max heap 8192 MB, rows 1000000
- Python 3.14.6, pandas 3.1.2, numpy 2.5.5, rows 1000000, Darwin arm64, 20 processors
- Python 3.14.6, polars 2.2.0 (1 threads), Darwin arm64, 20 processors, rows 1000000
- Python 3.14.6, polars 2.2.0 (20 threads), Darwin arm64, 20 processors, rows 1000000
- PostgreSQL 19.0 (Postgres.app), PostGIS 3.7.0, Darwin arm64, 20 processors

## Tabular operations (ms, median; lower is better)

Ratios above 1 mean MOLAP's column store is faster. Polars on all cores, and on one thread (POLARS_MAX_THREADS=1).

| Operation | MOLAP legacy | MOLAP column store | Kotlin DataFrame | pandas | Polars | Polars 1 thread | KDF / MOLAP | pandas / MOLAP | Polars / MOLAP | pandas note | Polars note |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---|
| build from columns | 114 | 17.38 | 22.17 | 29.81 | 11.67 | 11.77 | 1.28× | 1.72× | 0.67× |  |  |
| build from objects | 229 | 34.28 | 113 | 276 | 197 | 201 | 3.31× | 8.06× | 5.73× |  |  |
| sum of a column | 9.21 | 0.25 | 2.42 | 0.35 | 0.10 | 0.10 | 9.84× | 1.42× | 0.40× |  |  |
| sum of a column (both cached) | — | 0.00 | 0.00 | 0.35 | 0.10 | 0.10 | 9.60× | 692.40× | 198.60× | pandas caches nothing | Polars caches nothing |
| mean, min and max of a column | — | 16.35 | 5.22 | 1.52 | 0.43 | 0.43 | 0.32× | 0.09× | 0.03× |  |  |
| read every cell of a column (by key) | 7.80 | 3.58 | 1.12 | 48.60 | 47.75 | 48.39 | 0.31× | 13.59× | 13.35× | Python loop over the NumPy array | Python loop over the NumPy array |
| read every cell unboxed (MOLAP DoubleColumn) | — | 1.12 | 1.02 | — | — | — | 0.91× | — | — |  |  |
| read every cell unboxed (TypedColumn.getDouble) | — | 1.93 | 0.94 | — | — | — | 0.49× | — | — |  |  |
| read every cell (row-wise df[r][c]) | 8.19 | 14.56 | 13.61 | 5,857 | 701 | 722 | 0.93× | 402.16× | 48.11× | df.at[r, c] | df[r, c] |
| filter value > 0.5 (row predicate) | 26.54 | 19.67 | 41.66 | 1,833 | 184 | 195 | 2.12× | 93.18× | 9.34× | apply(axis=1) | map_rows |
| filter value > 0.5 (column predicate) | — | 0.92 | 37.34 | 6.17 | 1.22 | 1.95 | 40.74× | 6.73× | 1.33× |  |  |
| filter (column predicate), then copy | — | 2.43 | 37.47 | 6.72 | 1.10 | 1.97 | 15.42× | 2.77× | 0.45× |  | filter copies already |
| sort by value | 48.54 | 7.45 | 534 | 115 | 12.32 | 42.91 | 71.62× | 15.39× | 1.65× |  |  |
| sort by value, then copy (toColumnStore) | — | 8.73 | 471 | 116 | 12.64 | 41.50 | 54.03× | 13.29× | 1.45× |  | sort copies already |
| sort by category (strings) | 78.76 | 4.19 | 381 | 217 | 28.80 | 232 | 90.89× | 51.83× | 6.87× |  | stable |
| sort by category, value descending | 153 | 12.72 | 1,041 | 166 | 36.47 | 254 | 81.87× | 13.03× | 2.87× |  |  |
| group by category, sum value | 156 | 1.27 | 76.88 | 16.55 | 6.08 | 19.75 | 60.77× | 13.08× | 4.81× |  |  |
| group by category: sum, mean, count | — | 1.73 | 74.20 | 21.51 | 6.26 | 26.48 | 42.79× | 12.40× | 3.61× |  |  |
| group by category and qty, sum value | — | 8.04 | 1,043 | 36.69 | 9.17 | 45.23 | 129.75× | 4.56× | 1.14× |  |  |
| group by again (MOLAP views cached) | 0.07 | 0.00 | 71.87 | 16.54 | 5.94 | 20.27 | 718732.00× | 165365.00× | 59435.00× | pandas computes again | Polars computes again |
| distinct categories | — | 0.72 | 37.77 | 17.55 | 4.44 | 13.69 | 52.60× | 24.44× | 6.19× |  | keep first, in order (as MOLAP and pandas) |
| inner join on category (rows) | — | 1.11 | 151 | 47.89 | 5.83 | 20.85 | 135.29× | 43.00× | 5.24× |  |  |
| inner join on category, then copy | — | 1.92 | 157 | 48.40 | 5.27 | 20.71 | 81.97× | 25.26× | 2.75× |  | join copies already |
| inner join on category, sum a joined column | — | 1.23 | 147 | 48.49 | 5.71 | 20.68 | 118.89× | 39.29× | 4.63× |  |  |
| add value * qty (row lambda), sum it | — | 21.87 | 24.78 | 2,731 | 194 | 201 | 1.13× | 124.84× | 8.88× | apply(axis=1) | map_rows |
| add value * qty (column expression), sum it | — | 1.36 | 33.34 | 1.37 | 1.31 | 1.35 | 24.51× | 1.00× | 0.97× |  |  |
| describe | — | 6.03 | 295 | 56.64 | 6.64 | 21.24 | 48.95× | 9.39× | 1.10× |  |  |
| value counts of category | — | 12.99 | 23.72 | 14.42 | 11.50 | 11.73 | 1.83× | 1.11× | 0.89× |  |  |
| pivot counts category × qty | — | 12.27 | 719 | 41.56 | 16.25 | 112 | 58.63× | 3.39× | 1.32× |  |  |
| left join on category, sum a joined column | — | 1.41 | 147 | 53.37 | 6.12 | 19.65 | 104.31× | 37.94× | 4.35× |  |  |
| semi join (filterJoin) on half the categories | — | 1.50 | 87.32 | 28.68 | 3.53 | 21.28 | 58.24× | 19.13× | 2.35× |  |  |
| anti join (excludeJoin) on half the categories | — | 1.47 | 90.47 | 28.96 | 3.36 | 21.86 | 61.47× | 19.68× | 2.28× |  |  |
| join with a condition (10000 rows × 100 ranges) | — | 1.83 | 35.77 | 12.46 | 1.29 | 0.90 | 19.55× | 6.81× | 0.70× | cross merge + mask | join_where |
| join with a condition (10000 rows × 100 ranges, lambda) | — | 30.98 | 47.22 | — | — | — | 1.52× | — | — |  |  |
| sort by category ascending, value descending | — | 11.54 | 1,097 | 183 | 32.21 | 227 | 95.03× | 15.86× | 2.79× |  |  |
| update where value > 0.5, sum it | — | 0.78 | 49.11 | 1.75 | 1.10 | 1.12 | 62.89× | 2.24× | 1.40× |  | when/then/otherwise |
| update where value > 0.5 (lambda of the row and value), sum it | — | 15.59 | 51.30 | — | — | — | 3.29× | — | — |  |  |
| convert qty to Double, sum it | — | 0.52 | 9.69 | 0.91 | 0.97 | 0.98 | 18.67× | 1.75× | 1.87× |  |  |
| gather value and qty into rows | — | 9.47 | 284 | 14.22 | 8.18 | 8.52 | 29.92× | 1.50× | 0.86× |  | unpivot |
| median of a column | — | 1.28 | 140 | 9.48 | 0.60 | 2.38 | 109.23× | 7.41× | 0.47× |  |  |
| standard deviation of a column | — | 0.31 | 11.79 | 2.16 | 0.71 | 0.67 | 38.64× | 7.06× | 2.33× |  |  |
| group by category: median value | — | 3.65 | 214 | 28.54 | 5.09 | 14.59 | 58.74× | 7.83× | 1.40× |  |  |
| group by category: std value | — | 4.25 | 63.03 | 17.21 | 5.41 | 17.26 | 14.82× | 4.05× | 1.27× |  |  |
| group by category: first row of each | — | 2.55 | 56.56 | 25.78 | 5.39 | 11.98 | 22.19× | 10.11× | 2.12× |  |  |
| group by category: row of the smallest value | — | 2.41 | 119 | 16.79 | 5.80 | 23.94 | 49.41× | 6.96× | 2.40× |  | all().get(arg_min()) |
| pivot matches category × qty | — | 6.39 | 648 | 37.23 | 17.77 | 109 | 101.33× | 5.83× | 2.78× |  |  |
| group by category: sort within, first row | — | 5.38 | 314 | 169 | 6.17 | 24.28 | 58.41× | 31.38× | 1.15× | sort_values + drop_duplicates | all().sort_by().first() |
| sum across value and qty per row (rowSum) | — | 2.45 | 3,105 | 2.78 | 1.87 | 1.85 | 1269.73× | 1.14× | 0.76× |  |  |
| sum across value and qty per row (rowSum in a row lambda) | — | 29.23 | 3,307 | — | — | — | 113.12× | — | — |  |  |
| cumulative sum of value | — | 1.91 | 7.74 | 4.22 | 4.19 | 4.16 | 4.05× | 2.20× | 2.19× |  |  |
| correlation of value and qty | — | 4.58 | 46.89 | 8.25 | 5.32 | 5.76 | 10.24× | 1.80× | 1.16× |  |  |
| shuffle, then copy | — | 5.57 | 90.64 | 38.76 | 6.41 | 11.99 | 16.28× | 6.96× | 1.15× |  |  |
| concat with itself, then copy | — | 18.43 | 109 | 1.08 | 3.96 | 6.21 | 5.93× | 0.06× | 0.21× |  | rechunk=True (a copy) |
| parse 200000 decimals from strings | — | 1.55 | 15.90 | 35.31 | 3.42 | 3.54 | 10.25× | 22.76× | 2.21× |  |  |
| edit a cell, read filter + group + sort again | — | 24.75 | 398 | 65.63 | 15.26 | 30.56 | 16.07× | 2.65× | 0.62× |  |  |
| parse CSV (200000 rows, 6 MB) | — | 6.19 | 34.25 | 15.36 | 3.85 | 9.34 | 5.53× | 2.48× | 0.62× | C engine |  |
| write CSV (200000 rows) | — | 3.96 | 120 | 188 | 3.50 | 14.45 | 30.22× | 47.62× | 0.88× |  |  |
| write JSON (200000 rows) | — | 12.02 | 157 | 96.07 | 26.18 | 25.00 | 13.04× | 7.99× | 2.18× |  |  |
| read Parquet (1000000 rows) | — | 6.40 | 103 | 15.90 | 10.65 | 12.20 | 16.17× | 2.49× | 1.66× | pyarrow |  |
| write Parquet (1000000 rows) | — | 10.10 | — | 67.96 | 4.73 | 27.67 | — | 6.73× | 0.47× | pyarrow |  |
| many keys: group by user, sum value | — | 7.89 | 2,869 | 175 | 11.47 | 66.72 | 363.57× | 22.13× | 1.45× |  |  |
| many keys: distinct users | — | 3.90 | 151 | 65.51 | 23.55 | 64.28 | 38.83× | 16.81× | 6.04× |  |  |
| many keys: sort by user | — | 28.17 | 727 | 257 | 28.11 | 207 | 25.80× | 9.12× | 1.00× |  |  |
| many keys: inner join on user | — | 5.14 | 163 | 98.23 | 4.59 | 26.07 | 31.62× | 19.11× | 0.89× |  |  |
| retained heap (MB) | 72.00 | 19.00 | 54.00 | 37.00 | 29.00 | 29.00 | 2.84× | 1.95× | 1.53× | memory_usage(deep=True) | estimated_size() |
| parse CSV (200000 rows, pyarrow engine) | — | — | — | 4.63 | — | — | — | — | — | pandas only |  |

## Geospatial operations (ms, median; lower is better)

| Operation | MOLAP | GeoPandas | GeoPandas / MOLAP | How MOLAP does it | How GeoPandas does it |
|---|---:|---:|---:|---|---|
| read GeoJSON (50000 polygons) | 413 | 357 | 0.86× |  | pyogrio (GDAL) |
| read Shapefile (50000 polygons, LV95) | 17.32 | 80.45 | 4.64× |  | pyogrio (GDAL) |
| read Shapefile, convert to WGS84 | 176 | 244 | 1.39× |  | to_crs (PROJ) |
| reproject 50000 polygons LV95 to WGS84 | 13.50 | 163 | 12.05× | toCrs | to_crs (PROJ) |
| total area | 1.29 | 0.63 | 0.49× | JTS per row | vectorized (GEOS) |
| centroids | 5.59 | 15.16 | 2.71× | JTS per row | vectorized (GEOS) |
| bounds of all geometries | 1.71 | 0.74 | 0.43× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (no index) | 1.77 | 1.07 | 0.61× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (build STRtree + query) | 24.48 | 6.99 | 0.29× | JTS STRtree, hand-written | shapely STRtree |
| buffer 10 m, total area | 102 | 316 | 3.09× | buffer | vectorized (GEOS) |
| spatial join 200000 points within polygons | 22.92 | 47.34 | 2.07× | sjoin | sjoin (STRtree) |
| nearest join 20000 points to polygons | 43.03 | 120 | 2.78× | sjoinNearest | sjoin_nearest |
| dissolve 5000 polygons by canton (union) | 56.34 | 122 | 2.16× | dissolve | dissolve |
| overlay 5000 polygons with a grid of 400 cells (intersection) | 66.00 | 48.64 | 0.74× | overlay | overlay |
| clip 50000 polygons to a rectangle | 32.77 | 13.19 | 0.40× | clip | clip |
| write GeoJSON (50000 polygons) | 295 | 968 | 3.28× |  | to_json |
| read GeoParquet (50000 polygons) | 21.04 | 30.12 | 1.43× | readParquet | read_parquet (pyarrow) |
| write GeoParquet (50000 polygons) | 22.93 | 39.22 | 1.71× | writeParquet | to_parquet (pyarrow) |

