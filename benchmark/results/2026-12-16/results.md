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
| build from columns | 116 | 17.21 | 23.28 | 26.03 | 12.50 | 12.86 | 1.35× | 1.51× | 0.73× |  |  |
| build from objects | 231 | 35.21 | 120 | 282 | 216 | 209 | 3.42× | 8.02× | 6.12× |  |  |
| sum of a column | 9.26 | 0.28 | 2.46 | 0.38 | 0.10 | 0.11 | 8.70× | 1.34× | 0.35× |  |  |
| sum of a column (both cached) | — | 0.00 | 0.00 | 0.38 | 0.11 | 0.11 | 8.00× | 630.33× | 180.33× | pandas caches nothing | Polars caches nothing |
| mean, min and max of a column | — | 0.30 | 5.07 | 1.66 | 0.43 | 0.51 | 17.15× | 5.60× | 1.46× |  |  |
| read every cell of a column (by key) | 7.66 | 4.93 | 0.94 | 50.01 | 50.29 | 50.76 | 0.19× | 10.14× | 10.20× | Python loop over the NumPy array | Python loop over the NumPy array |
| read every cell unboxed (MOLAP DoubleColumn) | — | 1.00 | 0.94 | — | — | — | 0.93× | — | — |  |  |
| read every cell unboxed (TypedColumn.getDouble) | — | 1.62 | 0.95 | — | — | — | 0.59× | — | — |  |  |
| read every cell (row-wise df[r][c]) | 7.62 | 14.32 | 14.93 | 6,161 | 754 | 739 | 1.04× | 430.36× | 52.66× | df.at[r, c] | df[r, c] |
| filter value > 0.5 (row predicate) | 26.23 | 19.76 | 39.37 | 1,916 | 185 | 205 | 1.99× | 96.93× | 9.34× | apply(axis=1) | map_rows |
| filter value > 0.5 (column predicate) | — | 0.91 | 38.14 | 5.95 | 1.65 | 2.25 | 41.78× | 6.52× | 1.81× |  |  |
| filter (column predicate), then copy | — | 2.26 | 38.32 | 6.26 | 1.28 | 2.27 | 16.96× | 2.77× | 0.57× |  | filter copies already |
| sort by value | 23.74 | 6.72 | 521 | 132 | 13.85 | 41.10 | 77.52× | 19.63× | 2.06× |  |  |
| sort by value, then copy (toColumnStore) | — | 8.40 | 532 | 120 | 13.43 | 42.51 | 63.37× | 14.28× | 1.60× |  | sort copies already |
| sort by category (strings) | 80.09 | 4.24 | 410 | 255 | 30.59 | 233 | 96.63× | 60.06× | 7.21× |  | stable |
| sort by category, value descending | 90.59 | 13.93 | 1,138 | 190 | 39.66 | 277 | 81.74× | 13.68× | 2.85× |  |  |
| group by category, sum value | 187 | 1.21 | 85.10 | 17.24 | 6.76 | 20.04 | 70.17× | 14.21× | 5.57× |  |  |
| group by category: sum, mean, count | — | 1.71 | 76.53 | 23.13 | 6.56 | 28.86 | 44.78× | 13.53× | 3.84× |  |  |
| group by category and qty, sum value | — | 6.23 | 1,075 | 38.78 | 9.49 | 51.26 | 172.50× | 6.22× | 1.52× |  |  |
| group by again (MOLAP views cached) | 0.06 | 0.00 | 70.80 | 17.06 | 6.29 | 20.82 | 708033.00× | 170592.00× | 62931.00× | pandas computes again | Polars computes again |
| distinct categories | — | 0.72 | 38.59 | 18.28 | 4.97 | 13.16 | 53.62× | 25.40× | 6.91× |  | keep first, in order (as MOLAP and pandas) |
| inner join on category (rows) | — | 1.12 | 137 | 49.99 | 5.60 | 21.73 | 122.09× | 44.62× | 5.00× |  |  |
| inner join on category, then copy | — | 2.03 | 141 | 52.28 | 5.71 | 22.25 | 69.29× | 25.77× | 2.81× |  | join copies already |
| inner join on category, sum a joined column | — | 3.43 | 142 | 49.43 | 5.95 | 22.81 | 41.50× | 14.40× | 1.73× |  |  |
| add value * qty (row lambda), sum it | — | 20.64 | 27.22 | 2,806 | 217 | 200 | 1.32× | 135.98× | 10.50× | apply(axis=1) | map_rows |
| add value * qty (column expression), sum it | — | 1.17 | 33.57 | 1.42 | 1.53 | 1.42 | 28.79× | 1.22× | 1.32× |  |  |
| describe | — | 30.17 | 285 | 55.22 | 6.48 | 22.74 | 9.45× | 1.83× | 0.21× |  |  |
| value counts of category | — | 12.63 | 25.40 | 13.44 | 12.63 | 12.69 | 2.01× | 1.06× | 1.00× |  |  |
| pivot counts category × qty | — | 9.88 | 712 | 39.93 | 18.45 | 118 | 72.06× | 4.04× | 1.87× |  |  |
| left join on category, sum a joined column | — | 3.20 | 162 | 51.30 | 6.53 | 20.92 | 50.71× | 16.06× | 2.04× |  |  |
| semi join (filterJoin) on half the categories | — | 2.80 | 61.48 | 27.93 | 3.76 | 21.79 | 21.97× | 9.98× | 1.34× |  |  |
| anti join (excludeJoin) on half the categories | — | 2.64 | 91.89 | 27.73 | 3.80 | 21.81 | 34.77× | 10.49× | 1.44× |  |  |
| join with a condition (10000 rows × 100 ranges) | — | 5.72 | 35.64 | 12.87 | 1.66 | 1.37 | 6.23× | 2.25× | 0.29× | cross merge + mask | join_where |
| join with a condition (10000 rows × 100 ranges, lambda) | — | 36.95 | 48.58 | — | — | — | 1.31× | — | — |  |  |
| sort by category ascending, value descending | — | 12.02 | 1,164 | 196 | 35.25 | 253 | 96.81× | 16.27× | 2.93× |  |  |
| update where value > 0.5, sum it | — | 0.89 | 53.14 | 1.83 | 1.18 | 1.15 | 60.01× | 2.07× | 1.33× |  | when/then/otherwise |
| update where value > 0.5 (lambda of the row and value), sum it | — | 12.49 | 48.45 | — | — | — | 3.88× | — | — |  |  |
| convert qty to Double, sum it | — | 0.62 | 9.28 | 0.99 | 1.07 | 1.01 | 14.88× | 1.58× | 1.72× |  |  |
| gather value and qty into rows | — | 9.86 | 261 | 14.39 | 8.80 | 8.90 | 26.53× | 1.46× | 0.89× |  | unpivot |
| median of a column | — | 2.07 | 126 | 8.70 | 1.04 | 2.40 | 60.85× | 4.21× | 0.50× |  |  |
| standard deviation of a column | — | 0.41 | 6.87 | 2.16 | 0.66 | 0.66 | 16.75× | 5.25× | 1.61× |  |  |
| group by category: median value | — | 3.02 | 205 | 26.72 | 5.99 | 16.53 | 67.82× | 8.84× | 1.98× |  |  |
| group by category: std value | — | 3.88 | 62.97 | 18.01 | 5.86 | 18.23 | 16.24× | 4.64× | 1.51× |  |  |
| group by category: first row of each | — | 2.21 | 56.81 | 26.32 | 6.53 | 12.95 | 25.75× | 11.93× | 2.96× |  |  |
| group by category: row of the smallest value | — | 3.42 | 129 | 16.67 | 7.93 | 26.05 | 37.81× | 4.88× | 2.32× |  | all().get(arg_min()) |
| pivot matches category × qty | — | 7.10 | 650 | 36.82 | 22.90 | 109 | 91.49× | 5.18× | 3.22× |  |  |
| group by category: sort within, first row | — | 12.93 | 349 | 191 | 9.78 | 25.88 | 26.95× | 14.75× | 0.76× | sort_values + drop_duplicates | all().sort_by().first() |
| sum across value and qty per row (rowSum) | — | 1.75 | 3,166 | 2.94 | 2.26 | 1.85 | 1806.83× | 1.68× | 1.29× |  |  |
| sum across value and qty per row (rowSum in a row lambda) | — | 26.72 | 3,158 | — | — | — | 118.20× | — | — |  |  |
| cumulative sum of value | — | 2.88 | 9.25 | 4.17 | 4.46 | 4.13 | 3.21× | 1.45× | 1.55× |  |  |
| correlation of value and qty | — | 4.71 | 59.43 | 8.21 | 5.85 | 5.75 | 12.61× | 1.74× | 1.24× |  |  |
| shuffle, then copy | — | 6.01 | 94.99 | 45.78 | 7.99 | 12.63 | 15.81× | 7.62× | 1.33× |  |  |
| concat with itself, then copy | — | 3.42 | 46.81 | 1.20 | 4.38 | 9.84 | 13.70× | 0.35× | 1.28× |  | rechunk=True (a copy) |
| parse 200000 decimals from strings | — | 7.72 | 15.58 | 35.26 | 3.69 | 3.54 | 2.02× | 4.57× | 0.48× |  |  |
| edit a cell, read filter + group + sort again | — | 16.22 | 391 | 69.00 | 20.10 | 30.84 | 24.08× | 4.25× | 1.24× |  |  |
| parse CSV (200000 rows, 6 MB) | — | 11.46 | 35.07 | 14.92 | 4.31 | 9.41 | 3.06× | 1.30× | 0.38× | C engine |  |
| write CSV (200000 rows) | — | 3.65 | 111 | 206 | 3.83 | 15.12 | 30.50× | 56.39× | 1.05× |  |  |
| write JSON (200000 rows) | — | 13.25 | 165 | 104 | 27.46 | 26.39 | 12.42× | 7.86× | 2.07× |  |  |
| read Parquet (1000000 rows) | — | 5.42 | 102 | 16.48 | 10.85 | 12.17 | 18.76× | 3.04× | 2.00× | pyarrow |  |
| write Parquet (1000000 rows) | — | 17.01 | — | 68.01 | 6.46 | 28.43 | — | 4.00× | 0.38× | pyarrow |  |
| many keys: group by user, sum value | — | 7.01 | 2,827 | 180 | 17.76 | 76.77 | 403.54× | 25.71× | 2.53× |  |  |
| many keys: distinct users | — | 3.91 | 184 | 73.23 | 28.82 | 76.07 | 47.14× | 18.75× | 7.38× |  |  |
| many keys: sort by user | — | 28.60 | 836 | 278 | 35.54 | 230 | 29.24× | 9.72× | 1.24× |  |  |
| many keys: inner join on user | — | 6.85 | 176 | 99.25 | 6.77 | 30.35 | 25.71× | 14.49× | 0.99× |  |  |
| retained heap (MB) | 72.00 | 19.00 | 54.00 | 37.00 | 29.00 | 29.00 | 2.84× | 1.95× | 1.53× | memory_usage(deep=True) | estimated_size() |
| parse CSV (200000 rows, pyarrow engine) | — | — | — | 4.71 | — | — | — | — | — | pandas only |  |

## Geospatial operations (ms, median; lower is better)

| Operation | MOLAP | GeoPandas | GeoPandas / MOLAP | How MOLAP does it | How GeoPandas does it |
|---|---:|---:|---:|---|---|
| read GeoJSON (50000 polygons) | 405 | 345 | 0.85× |  | pyogrio (GDAL) |
| read Shapefile (50000 polygons, LV95) | 16.76 | 79.85 | 4.76× |  | pyogrio (GDAL) |
| read Shapefile, convert to WGS84 | 162 | 243 | 1.50× |  | to_crs (PROJ) |
| reproject 50000 polygons LV95 to WGS84 | 13.62 | 166 | 12.20× | toCrs | to_crs (PROJ) |
| total area | 1.18 | 0.69 | 0.59× | JTS per row | vectorized (GEOS) |
| centroids | 5.15 | 14.67 | 2.85× | JTS per row | vectorized (GEOS) |
| bounds of all geometries | 1.81 | 0.70 | 0.39× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (no index) | 1.67 | 1.02 | 0.61× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (build STRtree + query) | 25.97 | 6.74 | 0.26× | JTS STRtree, hand-written | shapely STRtree |
| buffer 10 m, total area | 90.29 | 314 | 3.48× | buffer | vectorized (GEOS) |
| spatial join 200000 points within polygons | 33.35 | 53.61 | 1.61× | sjoin | sjoin (STRtree) |
| nearest join 20000 points to polygons | 35.74 | 136 | 3.81× | sjoinNearest | sjoin_nearest |
| dissolve 5000 polygons by canton (union) | 37.65 | 114 | 3.03× | dissolve | dissolve |
| overlay 5000 polygons with a grid of 400 cells (intersection) | 104 | 48.45 | 0.47× | overlay | overlay |
| clip 50000 polygons to a rectangle | 26.17 | 12.55 | 0.48× | clip | clip |
| write GeoJSON (50000 polygons) | 289 | 943 | 3.26× |  | to_json |
| read GeoParquet (50000 polygons) | 13.13 | 29.06 | 2.21× | readParquet | read_parquet (pyarrow) |
| write GeoParquet (50000 polygons) | 25.92 | 38.56 | 1.49× | writeParquet | to_parquet (pyarrow) |

