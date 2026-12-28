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
| build from columns | 95.30 | 16.64 | 20.71 | 25.92 | 11.62 | 19.59 | 1.24× | 1.56× | 0.70× |  |  |
| build from objects | 220 | 31.20 | 107 | 261 | 196 | 289 | 3.43× | 8.38× | 6.28× |  |  |
| sum of a column | 9.07 | 0.24 | 2.34 | 0.38 | 0.10 | 0.10 | 9.67× | 1.57× | 0.41× |  |  |
| sum of a column (both cached) | — | 0.00 | 0.00 | 0.38 | 0.10 | 0.10 | 7.33× | 625.83× | 163.33× | pandas caches nothing | Polars caches nothing |
| mean, min and max of a column | — | 0.25 | 4.89 | 1.66 | 0.43 | 0.43 | 19.57× | 6.64× | 1.72× |  |  |
| read every cell of a column (by key) | 6.55 | 3.78 | 0.94 | 48.49 | 47.80 | 47.77 | 0.25× | 12.83× | 12.65× | Python loop over the NumPy array | Python loop over the NumPy array |
| read every cell unboxed (MOLAP DoubleColumn) | — | 0.97 | 0.94 | — | — | — | 0.97× | — | — |  |  |
| read every cell unboxed (TypedColumn.getDouble) | — | 1.57 | 0.95 | — | — | — | 0.60× | — | — |  |  |
| read every cell (row-wise df[r][c]) | 6.58 | 14.76 | 14.21 | 5,778 | 707 | 747 | 0.96× | 391.56× | 47.93× | df.at[r, c] | df[r, c] |
| filter value > 0.5 (row predicate) | 15.75 | 19.58 | 43.00 | 1,787 | 182 | 235 | 2.20× | 91.27× | 9.28× | apply(axis=1) | map_rows |
| filter value > 0.5 (column predicate) | — | 0.91 | 38.64 | 5.90 | 1.22 | 1.92 | 42.41× | 6.48× | 1.34× |  |  |
| filter (column predicate), then copy | — | 2.10 | 37.80 | 6.25 | 1.20 | 1.91 | 17.97× | 2.97× | 0.57× |  | filter copies already |
| sort by value | 81.27 | 6.61 | 469 | 116 | 12.33 | 39.28 | 70.96× | 17.56× | 1.87× |  |  |
| sort by value, then copy (toColumnStore) | — | 8.29 | 466 | 117 | 12.12 | 39.15 | 56.20× | 14.16× | 1.46× |  | sort copies already |
| sort by category (strings) | 94.03 | 12.06 | 366 | 217 | 28.77 | 213 | 30.37× | 18.01× | 2.39× |  | stable |
| sort by category, value descending | 176 | 11.55 | 994 | 168 | 37.30 | 235 | 86.08× | 14.56× | 3.23× |  |  |
| group by category, sum value | 159 | 1.34 | 69.99 | 16.53 | 6.07 | 18.95 | 52.12× | 12.31× | 4.52× |  |  |
| group by category: sum, mean, count | — | 1.57 | 73.37 | 21.45 | 6.62 | 26.35 | 46.83× | 13.69× | 4.22× |  |  |
| group by category and qty, sum value | — | 6.42 | 983 | 36.62 | 8.48 | 44.93 | 153.09× | 5.70× | 1.32× |  |  |
| group by again (MOLAP views cached) | 0.06 | 0.00 | 65.12 | 16.43 | 6.34 | 19.02 | 325617.00× | 82143.00× | 31701.00× | pandas computes again | Polars computes again |
| distinct categories | — | 0.73 | 35.42 | 17.04 | 4.57 | 11.86 | 48.75× | 23.45× | 6.28× |  | keep first, in order (as MOLAP and pandas) |
| inner join on category (rows) | — | 1.07 | 146 | 46.87 | 6.02 | 20.29 | 137.10× | 43.92× | 5.64× |  |  |
| inner join on category, then copy | — | 1.89 | 143 | 48.18 | 5.70 | 20.24 | 75.69× | 25.54× | 3.02× |  | join copies already |
| inner join on category, sum a joined column | — | 1.32 | 145 | 47.58 | 5.87 | 20.43 | 109.50× | 35.99× | 4.44× |  |  |
| add value * qty (row lambda), sum it | — | 20.19 | 24.81 | 2,632 | 196 | 249 | 1.23× | 130.36× | 9.72× | apply(axis=1) | map_rows |
| add value * qty (column expression), sum it | — | 1.06 | 33.98 | 1.22 | 1.36 | 1.25 | 31.94× | 1.15× | 1.28× |  |  |
| describe | — | 8.96 | 264 | 50.26 | 6.87 | 20.77 | 29.44× | 5.61× | 0.77× |  |  |
| value counts of category | — | 11.76 | 22.89 | 12.36 | 11.44 | 11.46 | 1.95× | 1.05× | 0.97× |  |  |
| pivot counts category × qty | — | 11.61 | 661 | 36.62 | 17.53 | 108 | 56.98× | 3.15× | 1.51× |  |  |
| left join on category, sum a joined column | — | 1.36 | 163 | 47.16 | 5.99 | 18.75 | 119.35× | 34.56× | 4.39× |  |  |
| semi join (filterJoin) on half the categories | — | 2.82 | 91.82 | 25.83 | 3.72 | 21.18 | 32.61× | 9.17× | 1.32× |  |  |
| anti join (excludeJoin) on half the categories | — | 1.27 | 90.47 | 25.39 | 3.85 | 20.26 | 71.34× | 20.02× | 3.04× |  |  |
| join with a condition (10000 rows × 100 ranges) | — | 1.79 | 36.30 | 11.37 | 1.36 | 0.92 | 20.27× | 6.35× | 0.76× | cross merge + mask | join_where |
| join with a condition (10000 rows × 100 ranges, lambda) | — | 30.75 | 42.07 | — | — | — | 1.37× | — | — |  |  |
| sort by category ascending, value descending | — | 12.00 | 1,005 | 168 | 33.05 | 223 | 83.71× | 13.99× | 2.75× |  |  |
| update where value > 0.5, sum it | — | 0.78 | 53.39 | 1.69 | 1.13 | 1.12 | 68.42× | 2.16× | 1.45× |  | when/then/otherwise |
| update where value > 0.5 (lambda of the row and value), sum it | — | 14.23 | 49.48 | — | — | — | 3.48× | — | — |  |  |
| convert qty to Double, sum it | — | 0.50 | 10.42 | 0.90 | 0.99 | 0.96 | 20.76× | 1.80× | 1.98× |  |  |
| gather value and qty into rows | — | 9.83 | 253 | 12.72 | 8.22 | 8.80 | 25.70× | 1.29× | 0.84× |  | unpivot |
| median of a column | — | 1.16 | 113 | 8.39 | 0.61 | 2.37 | 98.15× | 7.26× | 0.53× |  |  |
| standard deviation of a column | — | 0.29 | 10.81 | 2.23 | 0.66 | 0.66 | 37.61× | 7.74× | 2.30× |  |  |
| group by category: median value | — | 3.25 | 190 | 26.18 | 5.46 | 14.65 | 58.35× | 8.04× | 1.68× |  |  |
| group by category: std value | — | 3.19 | 63.14 | 17.01 | 4.91 | 16.69 | 19.78× | 5.33× | 1.54× |  |  |
| group by category: first row of each | — | 2.13 | 56.90 | 25.15 | 5.82 | 11.87 | 26.70× | 11.80× | 2.73× |  |  |
| group by category: row of the smallest value | — | 2.57 | 119 | 16.64 | 6.10 | 23.95 | 46.26× | 6.46× | 2.37× |  | all().get(arg_min()) |
| pivot matches category × qty | — | 6.57 | 631 | 36.56 | 17.43 | 110 | 96.04× | 5.56× | 2.65× |  |  |
| group by category: sort within, first row | — | 7.14 | 314 | 169 | 5.86 | 24.21 | 43.97× | 23.62× | 0.82× | sort_values + drop_duplicates | all().sort_by().first() |
| sum across value and qty per row (rowSum) | — | 1.81 | 3,236 | 2.76 | 1.86 | 1.81 | 1792.20× | 1.53× | 1.03× |  |  |
| sum across value and qty per row (rowSum in a row lambda) | — | 29.36 | 3,252 | — | — | — | 110.77× | — | — |  |  |
| cumulative sum of value | — | 1.94 | 8.59 | 4.21 | 4.12 | 3.67 | 4.44× | 2.17× | 2.13× |  |  |
| correlation of value and qty | — | 4.77 | 47.09 | 8.23 | 5.30 | 5.78 | 9.87× | 1.73× | 1.11× |  |  |
| shuffle, then copy | — | 5.50 | 87.34 | 39.54 | 6.30 | 11.21 | 15.87× | 7.18× | 1.14× |  |  |
| concat with itself, then copy | — | 2.40 | 47.96 | 1.08 | 3.99 | 7.05 | 20.01× | 0.45× | 1.66× |  | rechunk=True (a copy) |
| parse 200000 decimals from strings | — | 1.41 | 15.53 | 36.98 | 3.43 | 3.43 | 10.98× | 26.15× | 2.43× |  |  |
| edit a cell, read filter + group + sort again | — | 14.69 | 350 | 65.25 | 14.47 | 31.70 | 23.81× | 4.44× | 0.99× |  |  |
| parse CSV (200000 rows, 6 MB) | — | 5.70 | 34.90 | 15.02 | 3.84 | 9.45 | 6.12× | 2.63× | 0.67× | C engine |  |
| write CSV (200000 rows) | — | 3.48 | 111 | 188 | 3.46 | 15.57 | 31.96× | 54.09× | 1.00× |  |  |
| write JSON (200000 rows) | — | 12.65 | 155 | 96.53 | 25.11 | 27.57 | 12.27× | 7.63× | 1.99× |  |  |
| read Parquet (1000000 rows) | — | 6.54 | 98.24 | 15.66 | 10.38 | 12.08 | 15.01× | 2.39× | 1.59× | pyarrow |  |
| write Parquet (1000000 rows) | — | 9.73 | — | 67.88 | 4.47 | 27.69 | — | 6.98× | 0.46× | pyarrow |  |
| many keys: group by user, sum value | — | 8.52 | 2,752 | 163 | 11.68 | 66.17 | 323.15× | 19.19× | 1.37× |  |  |
| many keys: distinct users | — | 3.61 | 165 | 65.46 | 23.48 | 63.17 | 45.64× | 18.11× | 6.50× |  |  |
| many keys: sort by user | — | 26.37 | 698 | 257 | 27.36 | 208 | 26.46× | 9.76× | 1.04× |  |  |
| many keys: inner join on user | — | 4.34 | 144 | 97.49 | 4.91 | 28.17 | 33.23× | 22.44× | 1.13× |  |  |
| retained heap (MB) | 72.00 | 18.00 | 54.00 | 37.00 | 29.00 | 29.00 | 3.00× | 2.06× | 1.61× | memory_usage(deep=True) | estimated_size() |
| parse CSV (200000 rows, pyarrow engine) | — | — | — | 4.76 | — | — | — | — | — | pandas only |  |

## Geospatial operations (ms, median; lower is better)

| Operation | MOLAP | GeoPandas | GeoPandas / MOLAP | How MOLAP does it | How GeoPandas does it |
|---|---:|---:|---:|---|---|
| read GeoJSON (50000 polygons) | 400 | 334 | 0.83× |  | pyogrio (GDAL) |
| read Shapefile (50000 polygons, LV95) | 16.54 | 75.28 | 4.55× |  | pyogrio (GDAL) |
| read Shapefile, convert to WGS84 | 156 | 229 | 1.47× |  | to_crs (PROJ) |
| reproject 50000 polygons LV95 to WGS84 | 13.35 | 152 | 11.38× | toCrs | to_crs (PROJ) |
| total area | 1.10 | 0.63 | 0.57× | JTS per row | vectorized (GEOS) |
| centroids | 4.79 | 14.35 | 2.99× | JTS per row | vectorized (GEOS) |
| bounds of all geometries | 1.97 | 0.70 | 0.35× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (no index) | 1.67 | 1.00 | 0.60× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (build STRtree + query) | 23.04 | 6.56 | 0.28× | JTS STRtree, hand-written | shapely STRtree |
| buffer 10 m, total area | 90.51 | 296 | 3.28× | buffer | vectorized (GEOS) |
| spatial join 200000 points within polygons | 38.67 | 43.59 | 1.13× | sjoin | sjoin (STRtree) |
| nearest join 20000 points to polygons | 40.01 | 109 | 2.72× | sjoinNearest | sjoin_nearest |
| dissolve 5000 polygons by canton (union) | 36.79 | 112 | 3.05× | dissolve | dissolve |
| overlay 5000 polygons with a grid of 400 cells (intersection) | 48.26 | 44.78 | 0.93× | overlay | overlay |
| clip 50000 polygons to a rectangle | 28.90 | 11.78 | 0.41× | clip | clip |
| write GeoJSON (50000 polygons) | 276 | 892 | 3.23× |  | to_json |
| read GeoParquet (50000 polygons) | 14.14 | 28.61 | 2.02× | readParquet | read_parquet (pyarrow) |
| write GeoParquet (50000 polygons) | 24.43 | 36.42 | 1.49× | writeParquet | to_parquet (pyarrow) |

