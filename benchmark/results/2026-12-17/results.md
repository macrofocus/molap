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
| build from columns | 97.57 | 17.01 | 21.32 | 26.09 | 11.70 | 11.73 | 1.25× | 1.53× | 0.69× |  |  |
| build from objects | 212 | 31.39 | 111 | 262 | 226 | 196 | 3.52× | 8.33× | 7.20× |  |  |
| sum of a column | 9.27 | 0.25 | 2.33 | 0.40 | 0.10 | 0.10 | 9.32× | 1.59× | 0.40× |  |  |
| sum of a column (both cached) | — | 0.00 | 0.00 | 0.38 | 0.10 | 0.10 | 9.40× | 760.40× | 202.40× | pandas caches nothing | Polars caches nothing |
| mean, min and max of a column | — | 0.21 | 4.83 | 1.68 | 0.44 | 0.44 | 22.73× | 7.92× | 2.06× |  |  |
| read every cell of a column (by key) | 7.82 | 4.89 | 0.94 | 48.51 | 48.51 | 47.93 | 0.19× | 9.91× | 9.92× | Python loop over the NumPy array | Python loop over the NumPy array |
| read every cell unboxed (MOLAP DoubleColumn) | — | 0.93 | 0.94 | — | — | — | 1.00× | — | — |  |  |
| read every cell unboxed (TypedColumn.getDouble) | — | 1.57 | 0.93 | — | — | — | 0.59× | — | — |  |  |
| read every cell (row-wise df[r][c]) | 7.34 | 14.43 | 15.09 | 5,722 | 722 | 694 | 1.05× | 396.53× | 50.04× | df.at[r, c] | df[r, c] |
| filter value > 0.5 (row predicate) | 25.31 | 19.78 | 40.36 | 1,798 | 197 | 183 | 2.04× | 90.93× | 9.97× | apply(axis=1) | map_rows |
| filter value > 0.5 (column predicate) | — | 1.07 | 37.30 | 5.94 | 1.24 | 1.95 | 34.94× | 5.56× | 1.16× |  |  |
| filter (column predicate), then copy | — | 2.41 | 37.80 | 6.26 | 1.20 | 1.97 | 15.66× | 2.59× | 0.50× |  | filter copies already |
| sort by value | 67.85 | 7.14 | 474 | 117 | 12.42 | 38.14 | 66.36× | 16.43× | 1.74× |  |  |
| sort by value, then copy (toColumnStore) | — | 8.60 | 474 | 118 | 12.28 | 39.50 | 55.10× | 13.77× | 1.43× |  | sort copies already |
| sort by category (strings) | 91.67 | 4.53 | 372 | 220 | 28.93 | 215 | 82.28× | 48.54× | 6.39× |  | stable |
| sort by category, value descending | 157 | 12.51 | 1,092 | 171 | 36.67 | 236 | 87.29× | 13.65× | 2.93× |  |  |
| group by category, sum value | 159 | 1.36 | 74.47 | 16.51 | 5.96 | 19.54 | 54.69× | 12.13× | 4.37× |  |  |
| group by category: sum, mean, count | — | 1.62 | 74.98 | 21.57 | 6.39 | 26.78 | 46.30× | 13.32× | 3.94× |  |  |
| group by category and qty, sum value | — | 6.35 | 1,044 | 36.78 | 8.89 | 46.21 | 164.51× | 5.79× | 1.40× |  |  |
| group by again (MOLAP views cached) | 0.06 | 0.00 | 68.16 | 16.59 | 6.03 | 19.35 | 340817.00× | 82935.50× | 30134.00× | pandas computes again | Polars computes again |
| distinct categories | — | 0.74 | 35.84 | 17.05 | 4.23 | 12.47 | 48.68× | 23.16× | 5.75× |  | keep first, in order (as MOLAP and pandas) |
| inner join on category (rows) | — | 1.10 | 139 | 47.95 | 5.67 | 21.03 | 125.70× | 43.40× | 5.13× |  |  |
| inner join on category, then copy | — | 1.91 | 142 | 49.35 | 5.51 | 21.06 | 74.60× | 25.85× | 2.89× |  | join copies already |
| inner join on category, sum a joined column | — | 1.26 | 140 | 48.32 | 5.79 | 21.42 | 111.31× | 38.39× | 4.60× |  |  |
| add value * qty (row lambda), sum it | — | 23.48 | 24.88 | 2,594 | 217 | 203 | 1.06× | 110.46× | 9.25× | apply(axis=1) | map_rows |
| add value * qty (column expression), sum it | — | 1.05 | 29.65 | 1.25 | 1.34 | 1.27 | 28.21× | 1.19× | 1.28× |  |  |
| describe | — | 5.99 | 294 | 50.50 | 6.50 | 21.00 | 49.14× | 8.43× | 1.09× |  |  |
| value counts of category | — | 12.33 | 24.26 | 12.39 | 11.66 | 11.87 | 1.97× | 1.01× | 0.95× |  |  |
| pivot counts category × qty | — | 12.76 | 688 | 37.44 | 15.90 | 111 | 53.91× | 2.93× | 1.25× |  |  |
| left join on category, sum a joined column | — | 1.25 | 153 | 51.76 | 6.84 | 19.62 | 122.86× | 41.48× | 5.48× |  |  |
| semi join (filterJoin) on half the categories | — | 3.88 | 126 | 26.09 | 3.44 | 20.98 | 32.59× | 6.73× | 0.89× |  |  |
| anti join (excludeJoin) on half the categories | — | 1.19 | 90.61 | 25.48 | 3.52 | 21.29 | 76.30× | 21.46× | 2.97× |  |  |
| join with a condition (10000 rows × 100 ranges) | — | 1.43 | 35.17 | 11.43 | 1.27 | 0.93 | 24.58× | 7.99× | 0.89× | cross merge + mask | join_where |
| join with a condition (10000 rows × 100 ranges, lambda) | — | 31.35 | 36.37 | — | — | — | 1.16× | — | — |  |  |
| sort by category ascending, value descending | — | 11.73 | 1,133 | 169 | 32.49 | 225 | 96.57× | 14.44× | 2.77× |  |  |
| update where value > 0.5, sum it | — | 0.81 | 47.57 | 1.69 | 1.20 | 1.15 | 58.56× | 2.09× | 1.48× |  | when/then/otherwise |
| update where value > 0.5 (lambda of the row and value), sum it | — | 14.95 | 48.67 | — | — | — | 3.25× | — | — |  |  |
| convert qty to Double, sum it | — | 0.52 | 11.77 | 0.90 | 0.37 | 0.97 | 22.65× | 1.74× | 0.72× |  |  |
| gather value and qty into rows | — | 14.89 | 277 | 12.83 | 7.53 | 9.34 | 18.58× | 0.86× | 0.51× |  | unpivot |
| median of a column | — | 1.20 | 126 | 8.39 | 0.45 | 2.41 | 104.71× | 6.97× | 0.37× |  |  |
| standard deviation of a column | — | 0.30 | 11.14 | 2.23 | 0.66 | 0.66 | 37.51× | 7.51× | 2.22× |  |  |
| group by category: median value | — | 3.37 | 197 | 26.29 | 5.14 | 15.28 | 58.42× | 7.81× | 1.53× |  |  |
| group by category: std value | — | 3.68 | 68.57 | 16.97 | 4.82 | 17.25 | 18.65× | 4.62× | 1.31× |  |  |
| group by category: first row of each | — | 2.17 | 60.44 | 25.28 | 5.01 | 12.58 | 27.82× | 11.64× | 2.31× |  |  |
| group by category: row of the smallest value | — | 2.40 | 128 | 16.70 | 5.83 | 24.40 | 53.11× | 6.95× | 2.43× |  | all().get(arg_min()) |
| pivot matches category × qty | — | 7.30 | 674 | 36.78 | 17.04 | 111 | 92.24× | 5.04× | 2.33× |  |  |
| group by category: sort within, first row | — | 5.62 | 329 | 170 | 6.02 | 24.36 | 58.56× | 30.34× | 1.07× | sort_values + drop_duplicates | all().sort_by().first() |
| sum across value and qty per row (rowSum) | — | 2.32 | 3,206 | 2.79 | 1.91 | 1.93 | 1379.80× | 1.20× | 0.82× |  |  |
| sum across value and qty per row (rowSum in a row lambda) | — | 27.32 | 3,162 | — | — | — | 115.74× | — | — |  |  |
| cumulative sum of value | — | 1.94 | 7.61 | 4.21 | 4.17 | 4.18 | 3.92× | 2.17× | 2.15× |  |  |
| correlation of value and qty | — | 4.79 | 48.05 | 8.22 | 5.47 | 6.04 | 10.04× | 1.72× | 1.14× |  |  |
| shuffle, then copy | — | 5.48 | 87.91 | 40.54 | 6.32 | 12.58 | 16.04× | 7.40× | 1.15× |  |  |
| concat with itself, then copy | — | 18.05 | 83.25 | 1.08 | 3.87 | 6.52 | 4.61× | 0.06× | 0.21× |  | rechunk=True (a copy) |
| parse 200000 decimals from strings | — | 1.59 | 15.72 | 35.12 | 3.44 | 3.44 | 9.91× | 22.14× | 2.17× |  |  |
| edit a cell, read filter + group + sort again | — | 12.94 | 352 | 65.94 | 14.71 | 31.50 | 27.24× | 5.10× | 1.14× |  |  |
| parse CSV (200000 rows, 6 MB) | — | 4.21 | 34.04 | 15.17 | 3.93 | 9.47 | 8.09× | 3.61× | 0.93× | C engine |  |
| write CSV (200000 rows) | — | 4.57 | 109 | 188 | 3.51 | 14.59 | 23.79× | 41.11× | 0.77× |  |  |
| write JSON (200000 rows) | — | 13.84 | 158 | 97.98 | 25.71 | 25.43 | 11.45× | 7.08× | 1.86× |  |  |
| read Parquet (1000000 rows) | — | 7.80 | 110 | 16.04 | 10.27 | 12.34 | 14.06× | 2.06× | 1.32× | pyarrow |  |
| write Parquet (1000000 rows) | — | 10.31 | — | 68.85 | 4.85 | 27.88 | — | 6.68× | 0.47× | pyarrow |  |
| many keys: group by user, sum value | — | 8.82 | 2,727 | 165 | 10.72 | 70.06 | 309.12× | 18.74× | 1.22× |  |  |
| many keys: distinct users | — | 4.00 | 147 | 66.62 | 23.73 | 66.40 | 36.70× | 16.67× | 5.94× |  |  |
| many keys: sort by user | — | 26.13 | 726 | 260 | 28.19 | 209 | 27.77× | 9.95× | 1.08× |  |  |
| many keys: inner join on user | — | 4.84 | 142 | 100 | 4.92 | 26.86 | 29.27× | 20.76× | 1.02× |  |  |
| retained heap (MB) | 72.00 | 19.00 | 54.00 | 37.00 | 29.00 | 29.00 | 2.84× | 1.95× | 1.53× | memory_usage(deep=True) | estimated_size() |
| parse CSV (200000 rows, pyarrow engine) | — | — | — | 4.98 | — | — | — | — | — | pandas only |  |

## Geospatial operations (ms, median; lower is better)

| Operation | MOLAP | GeoPandas | GeoPandas / MOLAP | How MOLAP does it | How GeoPandas does it |
|---|---:|---:|---:|---|---|
| read GeoJSON (50000 polygons) | 403 | 345 | 0.86× |  | pyogrio (GDAL) |
| read Shapefile (50000 polygons, LV95) | 16.91 | 78.77 | 4.66× |  | pyogrio (GDAL) |
| read Shapefile, convert to WGS84 | 165 | 235 | 1.43× |  | to_crs (PROJ) |
| reproject 50000 polygons LV95 to WGS84 | 11.42 | 156 | 13.69× | toCrs | to_crs (PROJ) |
| total area | 1.25 | 0.67 | 0.54× | JTS per row | vectorized (GEOS) |
| centroids | 5.28 | 14.76 | 2.79× | JTS per row | vectorized (GEOS) |
| bounds of all geometries | 1.69 | 0.70 | 0.42× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (no index) | 1.77 | 1.06 | 0.60× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (build STRtree + query) | 26.32 | 7.56 | 0.29× | JTS STRtree, hand-written | shapely STRtree |
| buffer 10 m, total area | 93.85 | 309 | 3.29× | buffer | vectorized (GEOS) |
| spatial join 200000 points within polygons | 21.33 | 54.92 | 2.57× | sjoin | sjoin (STRtree) |
| nearest join 20000 points to polygons | 38.32 | 154 | 4.01× | sjoinNearest | sjoin_nearest |
| dissolve 5000 polygons by canton (union) | 38.83 | 122 | 3.13× | dissolve | dissolve |
| overlay 5000 polygons with a grid of 400 cells (intersection) | 61.61 | 48.79 | 0.79× | overlay | overlay |
| clip 50000 polygons to a rectangle | 31.16 | 14.72 | 0.47× | clip | clip |
| write GeoJSON (50000 polygons) | 289 | 939 | 3.25× |  | to_json |
| read GeoParquet (50000 polygons) | 14.89 | 31.14 | 2.09× | readParquet | read_parquet (pyarrow) |
| write GeoParquet (50000 polygons) | 23.37 | 38.24 | 1.64× | writeParquet | to_parquet (pyarrow) |

