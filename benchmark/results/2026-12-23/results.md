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
| build from columns | 98.04 | 15.42 | 24.56 | 27.24 | 11.79 | 19.00 | 1.59× | 1.77× | 0.76× |  |  |
| build from objects | 229 | 32.59 | 96.40 | 263 | 229 | 292 | 2.96× | 8.08× | 7.03× |  |  |
| sum of a column | 9.23 | 0.35 | 2.35 | 0.38 | 0.10 | 0.11 | 6.68× | 1.08× | 0.30× |  |  |
| sum of a column (both cached) | — | 0.00 | 0.00 | 0.38 | 0.10 | 0.10 | 7.83× | 630.00× | 172.83× | pandas caches nothing | Polars caches nothing |
| mean, min and max of a column | — | 0.20 | 4.91 | 1.67 | 0.44 | 0.44 | 24.70× | 8.40× | 2.23× |  |  |
| read every cell of a column (by key) | 7.85 | 4.80 | 0.94 | 48.07 | 48.62 | 48.61 | 0.20× | 10.01× | 10.12× | Python loop over the NumPy array | Python loop over the NumPy array |
| read every cell unboxed (MOLAP DoubleColumn) | — | 0.97 | 0.94 | — | — | — | 0.97× | — | — |  |  |
| read every cell unboxed (TypedColumn.getDouble) | — | 1.60 | 0.94 | — | — | — | 0.59× | — | — |  |  |
| read every cell (row-wise df[r][c]) | 8.34 | 14.59 | 14.58 | 5,792 | 722 | 743 | 1.00× | 396.88× | 49.49× | df.at[r, c] | df[r, c] |
| filter value > 0.5 (row predicate) | 26.07 | 19.85 | 38.35 | 1,800 | 201 | 236 | 1.93× | 90.68× | 10.11× | apply(axis=1) | map_rows |
| filter value > 0.5 (column predicate) | — | 0.92 | 36.89 | 5.98 | 1.22 | 1.96 | 39.94× | 6.47× | 1.32× |  |  |
| filter (column predicate), then copy | — | 2.09 | 36.74 | 6.28 | 1.15 | 1.95 | 17.57× | 3.01× | 0.55× |  | filter copies already |
| sort by value | 83.51 | 2.84 | 457 | 117 | 12.79 | 39.41 | 161.06× | 41.30× | 4.51× |  |  |
| sort by value, then copy (toColumnStore) | — | 4.24 | 458 | 118 | 12.41 | 39.28 | 108.00× | 27.83× | 2.93× |  | sort copies already |
| sort by category (strings) | 85.88 | 1.22 | 376 | 219 | 29.64 | 216 | 306.98× | 178.63× | 24.20× |  | stable |
| sort by category, value descending | 171 | 3.80 | 997 | 169 | 37.34 | 237 | 262.41× | 44.52× | 9.82× |  |  |
| group by category, sum value | 148 | 1.26 | 79.60 | 16.54 | 7.06 | 19.38 | 63.41× | 13.18× | 5.62× |  |  |
| group by category: sum, mean, count | — | 1.65 | 77.35 | 21.69 | 7.34 | 26.88 | 46.88× | 13.15× | 4.45× |  |  |
| group by category and qty, sum value | — | 4.78 | 1,006 | 37.67 | 9.60 | 45.62 | 210.54× | 7.88× | 2.01× |  |  |
| group by again (MOLAP views cached) | 0.02 | 0.00 | 69.67 | 16.47 | 5.83 | 19.53 | 348354.00× | 82332.50× | 29127.00× | pandas computes again | Polars computes again |
| distinct categories | — | 0.79 | 35.72 | 17.25 | 4.45 | 12.55 | 45.00× | 21.73× | 5.60× |  | keep first, in order (as MOLAP and pandas) |
| inner join on category (rows) | — | 1.18 | 144 | 48.50 | 5.78 | 19.87 | 122.13× | 41.08× | 4.90× |  |  |
| inner join on category, then copy | — | 1.83 | 144 | 49.65 | 5.99 | 19.82 | 78.74× | 27.19× | 3.28× |  | join copies already |
| inner join on category, sum a joined column | — | 1.26 | 144 | 49.42 | 5.79 | 20.78 | 114.40× | 39.18× | 4.59× |  |  |
| add value * qty (row lambda), sum it | — | 26.27 | 27.24 | 2,576 | 218 | 254 | 1.04× | 98.05× | 8.30× | apply(axis=1) | map_rows |
| add value * qty (column expression), sum it | — | 1.08 | 35.89 | 1.24 | 1.35 | 1.27 | 33.29× | 1.15× | 1.25× |  |  |
| describe | — | 8.67 | 258 | 50.51 | 6.81 | 20.99 | 29.73× | 5.83× | 0.79× |  |  |
| value counts of category | — | 1.52 | 24.47 | 12.42 | 11.63 | 11.76 | 16.08× | 8.16× | 7.64× |  |  |
| pivot counts category × qty | — | 2.36 | 673 | 37.82 | 16.84 | 110 | 285.44× | 16.05× | 7.15× |  |  |
| left join on category, sum a joined column | — | 1.30 | 163 | 48.03 | 6.52 | 19.48 | 125.25× | 36.88× | 5.00× |  |  |
| semi join (filterJoin) on half the categories | — | 1.41 | 88.02 | 26.05 | 4.00 | 22.06 | 62.51× | 18.50× | 2.84× |  |  |
| anti join (excludeJoin) on half the categories | — | 1.24 | 92.74 | 25.72 | 3.90 | 21.05 | 74.99× | 20.80× | 3.16× |  |  |
| join with a condition (10000 rows × 100 ranges) | — | 1.24 | 35.74 | 11.41 | 1.34 | 0.90 | 28.81× | 9.20× | 1.08× | cross merge + mask | join_where |
| join with a condition (10000 rows × 100 ranges, lambda) | — | 35.94 | 36.01 | — | — | — | 1.00× | — | — |  |  |
| sort by category ascending, value descending | — | 3.74 | 1,002 | 169 | 33.43 | 225 | 268.12× | 45.15× | 8.94× |  |  |
| update where value > 0.5, sum it | — | 0.78 | 52.10 | 1.70 | 1.12 | 1.13 | 66.52× | 2.17× | 1.43× |  | when/then/otherwise |
| update where value > 0.5 (lambda of the row and value), sum it | — | 16.53 | 46.44 | — | — | — | 2.81× | — | — |  |  |
| convert qty to Double, sum it | — | 0.54 | 9.75 | 0.90 | 0.97 | 0.97 | 18.12× | 1.68× | 1.80× |  |  |
| gather value and qty into rows | — | 2.57 | 212 | 12.80 | 8.86 | 9.19 | 82.50× | 4.98× | 3.44× |  | unpivot |
| median of a column | — | 1.14 | 113 | 8.43 | 0.72 | 2.41 | 99.23× | 7.40× | 0.63× |  |  |
| standard deviation of a column | — | 0.26 | 5.68 | 2.25 | 0.66 | 0.67 | 22.03× | 8.72× | 2.58× |  |  |
| group by category: median value | — | 4.00 | 191 | 26.27 | 5.20 | 15.24 | 47.67× | 6.56× | 1.30× |  |  |
| group by category: std value | — | 4.06 | 62.50 | 16.91 | 5.33 | 17.02 | 15.39× | 4.17× | 1.31× |  |  |
| group by category: first row of each | — | 0.87 | 56.37 | 25.28 | 5.41 | 12.42 | 65.07× | 29.18× | 6.24× |  |  |
| group by category: row of the smallest value | — | 2.83 | 119 | 16.58 | 5.90 | 24.50 | 42.24× | 5.87× | 2.09× |  | all().get(arg_min()) |
| pivot matches category × qty | — | 2.12 | 634 | 37.96 | 17.46 | 110 | 299.45× | 17.93× | 8.25× |  |  |
| group by category: sort within, first row | — | 2.19 | 313 | 170 | 5.86 | 24.82 | 143.35× | 77.81× | 2.68× | sort_values + drop_duplicates | all().sort_by().first() |
| sum across value and qty per row (rowSum) | — | 2.25 | 3,182 | 2.76 | 1.88 | 2.02 | 1415.08× | 1.23× | 0.84× |  |  |
| sum across value and qty per row (rowSum in a row lambda) | — | 28.90 | 3,132 | — | — | — | 108.36× | — | — |  |  |
| cumulative sum of value | — | 1.95 | 7.69 | 4.24 | 4.16 | 4.19 | 3.94× | 2.17× | 2.13× |  |  |
| correlation of value and qty | — | 4.52 | 71.32 | 8.23 | 5.35 | 6.34 | 15.79× | 1.82× | 1.18× |  |  |
| shuffle, then copy | — | 5.62 | 87.65 | 40.15 | 6.39 | 12.36 | 15.60× | 7.15× | 1.14× |  |  |
| concat with itself, then copy | — | 1.94 | 50.21 | 1.09 | 3.84 | 6.50 | 25.88× | 0.56× | 1.98× |  | rechunk=True (a copy) |
| parse 200000 decimals from strings | — | 1.74 | 16.20 | 34.55 | 3.45 | 3.45 | 9.33× | 19.89× | 1.98× |  |  |
| edit a cell, read filter + group + sort again | — | 13.72 | 351 | 66.34 | 15.35 | 31.21 | 25.55× | 4.83× | 1.12× |  |  |
| parse CSV (200000 rows, 6 MB) | — | 4.50 | 33.59 | 15.03 | 3.95 | 9.35 | 7.47× | 3.34× | 0.88× | C engine |  |
| write CSV (200000 rows) | — | 3.25 | 112 | 188 | 3.59 | 15.65 | 34.65× | 58.06× | 1.11× |  |  |
| write JSON (200000 rows) | — | 14.22 | 157 | 97.44 | 25.58 | 27.89 | 11.01× | 6.85× | 1.80× |  |  |
| read Parquet (1000000 rows) | — | 5.66 | 105 | 14.19 | 10.51 | 11.71 | 18.48× | 2.51× | 1.86× | pyarrow |  |
| write Parquet (1000000 rows) | — | 7.22 | — | 66.82 | 4.89 | 27.99 | — | 9.25× | 0.68× | pyarrow |  |
| many keys: group by user, sum value | — | 12.05 | 2,754 | 164 | 11.63 | 69.08 | 228.49× | 13.61× | 0.97× |  |  |
| many keys: distinct users | — | 3.97 | 149 | 65.78 | 23.39 | 65.22 | 37.54× | 16.59× | 5.90× |  |  |
| many keys: sort by user | — | 8.94 | 686 | 257 | 27.77 | 211 | 76.71× | 28.74× | 3.11× |  |  |
| many keys: inner join on user | — | 5.12 | 149 | 100 | 5.14 | 25.90 | 29.20× | 19.60× | 1.00× |  |  |
| retained heap (MB) | 71.00 | 19.00 | 54.00 | 37.00 | 29.00 | 29.00 | 2.84× | 1.95× | 1.53× | memory_usage(deep=True) | estimated_size() |
| parse CSV (200000 rows, pyarrow engine) | — | — | — | 4.85 | — | — | — | — | — | pandas only |  |

## Geospatial operations (ms, median; lower is better)

| Operation | MOLAP | GeoPandas | GeoPandas / MOLAP | How MOLAP does it | How GeoPandas does it |
|---|---:|---:|---:|---|---|
| read GeoJSON (50000 polygons) | 397 | 337 | 0.85× |  | pyogrio (GDAL) |
| read Shapefile (50000 polygons, LV95) | 16.56 | 76.49 | 4.62× |  | pyogrio (GDAL) |
| read Shapefile, convert to WGS84 | 160 | 231 | 1.44× |  | to_crs (PROJ) |
| reproject 50000 polygons LV95 to WGS84 | 14.16 | 153 | 10.82× | toCrs | to_crs (PROJ) |
| total area | 1.09 | 0.61 | 0.56× | JTS per row | vectorized (GEOS) |
| centroids | 4.84 | 14.26 | 2.94× | JTS per row | vectorized (GEOS) |
| bounds of all geometries | 2.11 | 0.70 | 0.33× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (no index) | 1.67 | 1.01 | 0.61× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (build STRtree + query) | 13.20 | 6.59 | 0.50× | JTS STRtree, hand-written | shapely STRtree |
| buffer 10 m, total area | 83.52 | 298 | 3.56× | buffer | vectorized (GEOS) |
| spatial join 200000 points within polygons | 38.62 | 44.20 | 1.14× | sjoin | sjoin (STRtree) |
| nearest join 20000 points to polygons | 42.91 | 110 | 2.56× | sjoinNearest | sjoin_nearest |
| dissolve 5000 polygons by canton (union) | 29.68 | 113 | 3.80× | dissolve | dissolve |
| overlay 5000 polygons with a grid of 400 cells (intersection) | 65.54 | 44.89 | 0.68× | overlay | overlay |
| clip 50000 polygons to a rectangle | 30.28 | 11.82 | 0.39× | clip | clip |
| write GeoJSON (50000 polygons) | 292 | 892 | 3.06× |  | to_json |
| read GeoParquet (50000 polygons) | 16.11 | 29.05 | 1.80× | readParquet | read_parquet (pyarrow) |
| write GeoParquet (50000 polygons) | 22.44 | 36.63 | 1.63× | writeParquet | to_parquet (pyarrow) |

