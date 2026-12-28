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
| build from columns | 145 | 32.79 | 26.68 | 28.61 | 12.63 | 35.73 | 0.81× | 0.87× | 0.39× |  |  |
| build from objects | 250 | 47.48 | 146 | 292 | 248 | 507 | 3.08× | 6.15× | 5.22× |  |  |
| sum of a column | 8.79 | 1.07 | 2.36 | 0.35 | 0.10 | 0.11 | 2.21× | 0.33× | 0.10× |  |  |
| sum of a column (both cached) | — | 0.00 | 0.00 | 0.35 | 0.11 | 0.11 | 9.60× | 691.80× | 224.60× | pandas caches nothing | Polars caches nothing |
| mean, min and max of a column | — | 0.96 | 4.98 | 1.73 | 0.49 | 0.44 | 5.18× | 1.80× | 0.51× |  |  |
| read every cell of a column (by key) | 6.20 | 4.36 | 0.95 | 51.27 | 51.39 | 50.93 | 0.22× | 11.77× | 11.79× | Python loop over the NumPy array | Python loop over the NumPy array |
| read every cell unboxed (MOLAP DoubleColumn) | — | 0.96 | 0.97 | — | — | — | 1.01× | — | — |  |  |
| read every cell unboxed (TypedColumn.getDouble) | — | 1.67 | 0.99 | — | — | — | 0.59× | — | — |  |  |
| read every cell (row-wise df[r][c]) | 6.38 | 13.40 | 15.88 | 6,122 | 792 | 975 | 1.19× | 456.95× | 59.12× | df.at[r, c] | df[r, c] |
| filter value > 0.5 (row predicate) | 15.36 | 19.19 | 44.03 | 2,012 | 206 | 294 | 2.29× | 104.81× | 10.73× | apply(axis=1) | map_rows |
| filter value > 0.5 (column predicate) | — | 5.30 | 46.48 | 8.48 | 1.65 | 2.10 | 8.77× | 1.60× | 0.31× |  |  |
| filter (column predicate), then copy | — | 6.79 | 37.46 | 9.64 | 1.33 | 2.13 | 5.52× | 1.42× | 0.20× |  | filter copies already |
| sort by value | 50.92 | 19.92 | 570 | 139 | 13.58 | 41.80 | 28.60× | 6.96× | 0.68× |  |  |
| sort by value, then copy (toColumnStore) | — | 22.58 | 583 | 137 | 13.64 | 42.17 | 25.83× | 6.06× | 0.60× |  | sort copies already |
| sort by category (strings) | 34.21 | 4.29 | 421 | 250 | 32.46 | 241 | 98.21× | 58.24× | 7.57× |  | stable |
| sort by category, value descending | 75.73 | 25.89 | 1,217 | 194 | 38.76 | 280 | 47.02× | 7.49× | 1.50× |  |  |
| group by category, sum value | 186 | 1.75 | 79.39 | 19.50 | 7.22 | 21.36 | 45.25× | 11.12× | 4.12× |  |  |
| group by category: sum, mean, count | — | 1.72 | 83.84 | 24.90 | 7.69 | 29.70 | 48.79× | 14.49× | 4.48× |  |  |
| group by category and qty, sum value | — | 7.15 | 1,244 | 49.00 | 10.28 | 55.08 | 174.13× | 6.86× | 1.44× |  |  |
| group by again (MOLAP views cached) | 0.06 | 0.00 | 79.09 | 19.56 | 7.28 | 21.55 | 790895.00× | 195615.00× | 72828.00× | pandas computes again | Polars computes again |
| distinct categories | — | 0.77 | 38.57 | 19.34 | 4.97 | 13.97 | 50.08× | 25.11× | 6.46× |  | keep first, in order (as MOLAP and pandas) |
| inner join on category (rows) | — | 1.15 | 150 | 59.15 | 5.95 | 23.33 | 130.54× | 51.55× | 5.18× |  |  |
| inner join on category, then copy | — | 2.25 | 145 | 64.64 | 5.93 | 22.96 | 64.56× | 28.69× | 2.63× |  | join copies already |
| inner join on category, sum a joined column | — | 2.33 | 143 | 58.25 | 5.98 | 23.18 | 61.25× | 24.99× | 2.57× |  |  |
| add value * qty (row lambda), sum it | — | 18.93 | 24.05 | 2,855 | 230 | 324 | 1.27× | 150.86× | 12.14× | apply(axis=1) | map_rows |
| add value * qty (column expression), sum it | — | 1.95 | 37.12 | 2.12 | 1.41 | 1.32 | 19.08× | 1.09× | 0.73× |  |  |
| describe | — | 95.22 | 301 | 66.21 | 7.08 | 22.89 | 3.16× | 0.70× | 0.07× |  |  |
| value counts of category | — | 12.20 | 24.00 | 12.86 | 12.54 | 12.91 | 1.97× | 1.05× | 1.03× |  |  |
| pivot counts category × qty | — | 6.92 | 665 | 48.97 | 18.71 | 123 | 96.09× | 7.08× | 2.71× |  |  |
| left join on category, sum a joined column | — | 2.10 | 147 | 60.73 | 6.46 | 20.43 | 70.16× | 28.98× | 3.08× |  |  |
| semi join (filterJoin) on half the categories | — | 4.86 | 83.28 | 29.43 | 3.87 | 22.15 | 17.13× | 6.05× | 0.80× |  |  |
| anti join (excludeJoin) on half the categories | — | 4.90 | 96.21 | 29.53 | 4.01 | 22.79 | 19.63× | 6.03× | 0.82× |  |  |
| join with a condition (10000 rows × 100 ranges) | — | 10.79 | 35.41 | 17.11 | 1.36 | 0.98 | 3.28× | 1.59× | 0.13× | cross merge + mask | join_where |
| join with a condition (10000 rows × 100 ranges, lambda) | — | 29.29 | 35.41 | — | — | — | 1.21× | — | — |  |  |
| sort by category ascending, value descending | — | 27.34 | 1,246 | 194 | 35.27 | 262 | 45.59× | 7.08× | 1.29× |  |  |
| update where value > 0.5, sum it | — | 5.70 | 47.27 | 2.98 | 1.29 | 0.68 | 8.30× | 0.52× | 0.23× |  | when/then/otherwise |
| update where value > 0.5 (lambda of the row and value), sum it | — | 15.45 | 43.98 | — | — | — | 2.85× | — | — |  |  |
| convert qty to Double, sum it | — | 1.33 | 8.43 | 1.56 | 1.31 | 0.42 | 6.34× | 1.17× | 0.99× |  |  |
| gather value and qty into rows | — | 14.22 | 232 | 16.47 | 9.49 | 9.36 | 16.31× | 1.16× | 0.67× |  | unpivot |
| median of a column | — | 7.41 | 131 | 10.75 | 0.65 | 2.08 | 17.68× | 1.45× | 0.09× |  |  |
| standard deviation of a column | — | 2.03 | 5.94 | 5.97 | 0.67 | 0.69 | 2.93× | 2.94× | 0.33× |  |  |
| group by category: median value | — | 4.82 | 249 | 31.56 | 5.92 | 16.99 | 51.65× | 6.54× | 1.23× |  |  |
| group by category: std value | — | 3.85 | 71.22 | 19.86 | 5.95 | 19.44 | 18.50× | 5.16× | 1.55× |  |  |
| group by category: first row of each | — | 4.14 | 65.71 | 35.19 | 5.37 | 14.28 | 15.86× | 8.50× | 1.30× |  |  |
| group by category: row of the smallest value | — | 2.37 | 143 | 19.61 | 6.57 | 28.04 | 60.29× | 8.28× | 2.78× |  | all().get(arg_min()) |
| pivot matches category × qty | — | 6.50 | 633 | 50.21 | 19.36 | 122 | 97.35× | 7.73× | 2.98× |  |  |
| group by category: sort within, first row | — | 7.74 | 364 | 201 | 6.90 | 27.36 | 47.08× | 26.00× | 0.89× | sort_values + drop_duplicates | all().sort_by().first() |
| sum across value and qty per row (rowSum) | — | 4.33 | 3,082 | 7.78 | 2.14 | 2.26 | 712.14× | 1.80× | 0.50× |  |  |
| sum across value and qty per row (rowSum in a row lambda) | — | 32.76 | 3,129 | — | — | — | 95.52× | — | — |  |  |
| cumulative sum of value | — | 2.79 | 9.15 | 6.36 | 4.83 | 4.38 | 3.28× | 2.28× | 1.73× |  |  |
| correlation of value and qty | — | 4.71 | 69.70 | 12.24 | 5.54 | 6.34 | 14.81× | 2.60× | 1.18× |  |  |
| shuffle, then copy | — | 5.74 | 101 | 52.06 | 6.74 | 14.86 | 17.62× | 9.07× | 1.17× |  |  |
| concat with itself, then copy | — | 17.38 | 114 | 2.80 | 4.64 | 7.81 | 6.57× | 0.16× | 0.27× |  | rechunk=True (a copy) |
| parse 200000 decimals from strings | — | 7.97 | 15.97 | 38.60 | 3.61 | 3.59 | 2.01× | 4.85× | 0.45× |  |  |
| edit a cell, read filter + group + sort again | — | 28.94 | 395 | 83.16 | 16.52 | 32.00 | 13.65× | 2.87× | 0.57× |  |  |
| parse CSV (200000 rows, 6 MB) | — | 12.19 | 33.26 | 19.92 | 4.22 | 10.11 | 2.73× | 1.63× | 0.35× | C engine |  |
| write CSV (200000 rows) | — | 3.64 | 87.83 | 215 | 4.66 | 18.20 | 24.11× | 58.97× | 1.28× |  |  |
| write JSON (200000 rows) | — | 67.80 | 172 | 103 | 29.65 | 30.50 | 2.53× | 1.51× | 0.44× |  |  |
| many keys: group by user, sum value | — | 7.66 | 2,763 | 209 | 12.36 | 89.12 | 360.92× | 27.27× | 1.62× |  |  |
| many keys: distinct users | — | 6.39 | 249 | 92.97 | 25.09 | 80.77 | 38.92× | 14.56× | 3.93× |  |  |
| many keys: sort by user | — | 263 | 805 | 300 | 28.60 | 303 | 3.06× | 1.14× | 0.11× |  |  |
| many keys: inner join on user | — | 18.76 | 202 | 133 | 5.25 | 29.58 | 10.79× | 7.09× | 0.28× |  |  |
| retained heap (MB) | 72.00 | 19.00 | 54.00 | 37.00 | 29.00 | 29.00 | 2.84× | 1.95× | 1.53× | memory_usage(deep=True) | estimated_size() |
| parse CSV (200000 rows, pyarrow engine) | — | — | — | 5.40 | — | — | — | — | — | pandas only |  |

## Geospatial operations (ms, median; lower is better)

| Operation | MOLAP | GeoPandas | GeoPandas / MOLAP | How MOLAP does it | How GeoPandas does it |
|---|---:|---:|---:|---|---|
| read GeoJSON (50000 polygons) | 418 | 408 | 0.98× |  | pyogrio (GDAL) |
| read Shapefile (50000 polygons, LV95) | 21.18 | 93.62 | 4.42× |  | pyogrio (GDAL) |
| read Shapefile, convert to WGS84 | 171 | 263 | 1.54× |  | to_crs (PROJ) |
| reproject 50000 polygons LV95 to WGS84 | 14.02 | 166 | 11.86× | toCrs | to_crs (PROJ) |
| total area | 1.15 | 0.69 | 0.60× | JTS per row | vectorized (GEOS) |
| centroids | 4.81 | 16.94 | 3.52× | JTS per row | vectorized (GEOS) |
| bounds of all geometries | 2.04 | 0.83 | 0.41× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (no index) | 1.75 | 1.08 | 0.62× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (build STRtree + query) | 26.79 | 8.15 | 0.30× | JTS STRtree, hand-written | shapely STRtree |
| buffer 10 m, total area | 109 | 346 | 3.18× | buffer | vectorized (GEOS) |
| spatial join 200000 points within polygons | 17.98 | 58.46 | 3.25× | sjoin | sjoin (STRtree) |
| nearest join 20000 points to polygons | 42.78 | 160 | 3.75× | sjoinNearest | sjoin_nearest |
| dissolve 5000 polygons by canton (union) | 55.38 | 141 | 2.55× | dissolve | dissolve |
| overlay 5000 polygons with a grid of 400 cells (intersection) | 72.39 | 55.66 | 0.77× | overlay | overlay |
| clip 50000 polygons to a rectangle | 31.22 | 14.48 | 0.46× | clip | clip |
| write GeoJSON (50000 polygons) | 287 | 978 | 3.41× |  | to_json |

