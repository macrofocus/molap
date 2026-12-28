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
| build from columns | 96.05 | 15.09 | 25.68 | 27.21 | 11.72 | 11.67 | 1.70× | 1.80× | 0.78× |  |  |
| build from objects | 221 | 32.12 | 111 | 262 | 195 | 197 | 3.47× | 8.17× | 6.08× |  |  |
| sum of a column | 8.28 | 0.32 | 2.36 | 0.38 | 0.10 | 0.10 | 7.27× | 1.16× | 0.31× |  |  |
| sum of a column (both cached) | — | 0.00 | 0.00 | 0.38 | 0.10 | 0.10 | 9.40× | 750.00× | 199.20× | pandas caches nothing | Polars caches nothing |
| mean, min and max of a column | — | 0.22 | 4.86 | 1.67 | 0.44 | 0.44 | 21.72× | 7.43× | 1.95× |  |  |
| read every cell of a column (by key) | 7.48 | 4.86 | 0.95 | 48.61 | 51.00 | 48.79 | 0.19× | 10.00× | 10.49× | Python loop over the NumPy array | Python loop over the NumPy array |
| read every cell unboxed (MOLAP DoubleColumn) | — | 0.96 | 0.95 | — | — | — | 0.98× | — | — |  |  |
| read every cell unboxed (TypedColumn.getDouble) | — | 1.57 | 0.94 | — | — | — | 0.60× | — | — |  |  |
| read every cell (row-wise df[r][c]) | 8.40 | 12.59 | 12.96 | 5,867 | 699 | 706 | 1.03× | 465.84× | 55.50× | df.at[r, c] | df[r, c] |
| filter value > 0.5 (row predicate) | 26.12 | 19.69 | 41.40 | 1,873 | 188 | 183 | 2.10× | 95.11× | 9.56× | apply(axis=1) | map_rows |
| filter value > 0.5 (column predicate) | — | 0.82 | 36.58 | 5.96 | 1.35 | 1.92 | 44.50× | 7.25× | 1.64× |  |  |
| filter (column predicate), then copy | — | 1.94 | 36.37 | 6.28 | 1.19 | 1.92 | 18.74× | 3.23× | 0.61× |  | filter copies already |
| sort by value | 76.98 | 2.63 | 469 | 117 | 12.30 | 39.49 | 178.40× | 44.40× | 4.68× |  |  |
| sort by value, then copy (toColumnStore) | — | 4.16 | 469 | 118 | 12.11 | 39.69 | 112.63× | 28.35× | 2.91× |  | sort copies already |
| sort by category (strings) | 67.99 | 1.00 | 373 | 219 | 29.30 | 213 | 371.02× | 217.64× | 29.16× |  | stable |
| sort by category, value descending | 172 | 3.76 | 1,014 | 169 | 37.64 | 236 | 269.77× | 45.06× | 10.01× |  |  |
| group by category, sum value | 155 | 0.92 | 73.64 | 16.55 | 6.62 | 19.54 | 80.06× | 17.99× | 7.20× |  |  |
| group by category: sum, mean, count | — | 1.36 | 75.26 | 22.12 | 6.58 | 26.59 | 55.19× | 16.22× | 4.83× |  |  |
| group by category and qty, sum value | — | 9.38 | 1,060 | 36.80 | 9.09 | 45.03 | 113.03× | 3.92× | 0.97× |  |  |
| group by again (MOLAP views cached) | 0.02 | 0.00 | 65.12 | 16.39 | 6.23 | 19.08 | 325589.00× | 81962.50× | 31165.00× | pandas computes again | Polars computes again |
| distinct categories | — | 0.62 | 36.81 | 17.06 | 4.65 | 12.03 | 59.41× | 27.54× | 7.51× |  | keep first, in order (as MOLAP and pandas) |
| inner join on category (rows) | — | 1.09 | 154 | 47.12 | 6.07 | 20.30 | 141.02× | 43.25× | 5.57× |  |  |
| inner join on category, then copy | — | 1.74 | 153 | 48.49 | 5.27 | 20.29 | 87.65× | 27.85× | 3.03× |  | join copies already |
| inner join on category, sum a joined column | — | 1.25 | 148 | 47.47 | 5.58 | 20.24 | 118.58× | 38.09× | 4.48× |  |  |
| add value * qty (row lambda), sum it | — | 20.20 | 23.97 | 2,678 | 197 | 196 | 1.19× | 132.61× | 9.73× | apply(axis=1) | map_rows |
| add value * qty (column expression), sum it | — | 0.95 | 35.87 | 1.23 | 1.32 | 1.29 | 37.69× | 1.29× | 1.38× |  |  |
| describe | — | 4.53 | 262 | 50.46 | 7.16 | 20.84 | 57.89× | 11.14× | 1.58× |  |  |
| value counts of category | — | 2.02 | 24.49 | 12.48 | 11.57 | 11.53 | 12.14× | 6.19× | 5.73× |  |  |
| pivot counts category × qty | — | 2.19 | 682 | 36.79 | 16.55 | 115 | 311.91× | 16.83× | 7.57× |  |  |
| left join on category, sum a joined column | — | 1.17 | 150 | 47.50 | 6.02 | 18.91 | 127.66× | 40.53× | 5.13× |  |  |
| semi join (filterJoin) on half the categories | — | 0.80 | 95.29 | 26.10 | 3.68 | 20.91 | 119.41× | 32.71× | 4.61× |  |  |
| anti join (excludeJoin) on half the categories | — | 0.76 | 89.18 | 25.65 | 3.45 | 20.31 | 117.87× | 33.91× | 4.56× |  |  |
| join with a condition (10000 rows × 100 ranges) | — | 1.14 | 35.79 | 11.46 | 1.41 | 0.94 | 31.31× | 10.02× | 1.23× | cross merge + mask | join_where |
| join with a condition (10000 rows × 100 ranges, lambda) | — | 31.57 | 40.74 | — | — | — | 1.29× | — | — |  |  |
| sort by category ascending, value descending | — | 3.83 | 1,001 | 169 | 32.99 | 223 | 261.77× | 44.06× | 8.62× |  |  |
| update where value > 0.5, sum it | — | 0.70 | 46.01 | 1.69 | 1.13 | 1.13 | 65.30× | 2.40× | 1.60× |  | when/then/otherwise |
| update where value > 0.5 (lambda of the row and value), sum it | — | 16.03 | 47.03 | — | — | — | 2.93× | — | — |  |  |
| convert qty to Double, sum it | — | 0.53 | 9.65 | 0.91 | 0.37 | 0.97 | 18.19× | 1.71× | 0.70× |  |  |
| gather value and qty into rows | — | 2.24 | 235 | 12.81 | 7.21 | 8.63 | 104.64× | 5.71× | 3.22× |  | unpivot |
| median of a column | — | 1.30 | 131 | 8.42 | 0.71 | 2.44 | 100.92× | 6.48× | 0.54× |  |  |
| standard deviation of a column | — | 0.32 | 10.24 | 2.25 | 0.67 | 0.67 | 31.74× | 6.98× | 2.07× |  |  |
| group by category: median value | — | 2.62 | 189 | 26.30 | 5.07 | 14.86 | 72.38× | 10.05× | 1.94× |  |  |
| group by category: std value | — | 1.75 | 63.00 | 16.79 | 5.22 | 16.79 | 35.94× | 9.58× | 2.98× |  |  |
| group by category: first row of each | — | 0.75 | 56.60 | 25.31 | 5.29 | 12.01 | 75.05× | 33.55× | 7.02× |  |  |
| group by category: row of the smallest value | — | 2.58 | 119 | 16.62 | 5.92 | 24.27 | 46.07× | 6.44× | 2.30× |  | all().get(arg_min()) |
| pivot matches category × qty | — | 1.83 | 641 | 36.88 | 17.16 | 109 | 349.95× | 20.14× | 9.37× |  |  |
| group by category: sort within, first row | — | 2.01 | 314 | 169 | 6.00 | 24.37 | 156.15× | 84.19× | 2.98× | sort_values + drop_duplicates | all().sort_by().first() |
| sum across value and qty per row (rowSum) | — | 0.71 | 2,993 | 2.75 | 1.87 | 1.83 | 4198.10× | 3.85× | 2.62× |  |  |
| sum across value and qty per row (rowSum in a row lambda) | — | 29.51 | 3,171 | — | — | — | 107.45× | — | — |  |  |
| cumulative sum of value | — | 1.34 | 7.63 | 4.24 | 4.16 | 4.16 | 5.71× | 3.17× | 3.11× |  |  |
| correlation of value and qty | — | 1.18 | 70.95 | 8.24 | 5.37 | 5.74 | 59.96× | 6.96× | 4.53× |  |  |
| shuffle, then copy | — | 5.23 | 86.91 | 39.96 | 6.39 | 12.70 | 16.62× | 7.64× | 1.22× |  |  |
| concat with itself, then copy | — | 2.00 | 49.44 | 1.08 | 3.76 | 6.21 | 24.73× | 0.54× | 1.88× |  | rechunk=True (a copy) |
| parse 200000 decimals from strings | — | 1.39 | 15.59 | 35.20 | 3.44 | 3.43 | 11.20× | 25.28× | 2.47× |  |  |
| edit a cell, read filter + group + sort again | — | 14.89 | 356 | 65.73 | 15.13 | 29.89 | 23.93× | 4.41× | 1.02× |  |  |
| parse CSV (200000 rows, 6 MB) | — | 3.83 | 36.75 | 14.98 | 3.92 | 9.42 | 9.59× | 3.91× | 1.02× | C engine |  |
| write CSV (200000 rows) | — | 3.91 | 109 | 188 | 3.45 | 14.50 | 27.90× | 48.24× | 0.88× |  |  |
| write JSON (200000 rows) | — | 12.07 | 152 | 97.01 | 25.48 | 25.19 | 12.59× | 8.04× | 2.11× |  |  |
| read Parquet (1000000 rows) | — | 7.96 | 104 | 14.12 | 10.08 | 11.23 | 13.10× | 1.77× | 1.27× | pyarrow |  |
| write Parquet (1000000 rows) | — | 7.94 | — | 66.87 | 4.72 | 28.00 | — | 8.43× | 0.60× | pyarrow |  |
| many keys: group by user, sum value | — | 9.83 | 2,742 | 164 | 11.54 | 67.06 | 279.02× | 16.74× | 1.17× |  |  |
| many keys: distinct users | — | 4.75 | 151 | 65.80 | 24.37 | 63.62 | 31.88× | 13.85× | 5.13× |  |  |
| many keys: sort by user | — | 10.07 | 694 | 257 | 27.51 | 208 | 68.85× | 25.52× | 2.73× |  |  |
| many keys: inner join on user | — | 4.31 | 141 | 98.16 | 5.20 | 25.87 | 32.66× | 22.78× | 1.21× |  |  |
| retained heap (MB) | 72.00 | 19.00 | 54.00 | 37.00 | 29.00 | 29.00 | 2.84× | 1.95× | 1.53× | memory_usage(deep=True) | estimated_size() |
| parse CSV (200000 rows, pyarrow engine) | — | — | — | 4.82 | — | — | — | — | — | pandas only |  |

## Geospatial operations (ms, median; lower is better)

| Operation | MOLAP | GeoPandas | GeoPandas / MOLAP | How MOLAP does it | How GeoPandas does it |
|---|---:|---:|---:|---|---|
| read GeoJSON (50000 polygons) | 399 | 335 | 0.84× |  | pyogrio (GDAL) |
| read Shapefile (50000 polygons, LV95) | 16.65 | 75.61 | 4.54× |  | pyogrio (GDAL) |
| read Shapefile, convert to WGS84 | 160 | 230 | 1.44× |  | to_crs (PROJ) |
| reproject 50000 polygons LV95 to WGS84 | 13.24 | 154 | 11.59× | toCrs | to_crs (PROJ) |
| total area | 1.17 | 0.64 | 0.54× | JTS per row | vectorized (GEOS) |
| centroids | 4.80 | 14.51 | 3.02× | JTS per row | vectorized (GEOS) |
| bounds of all geometries | 1.94 | 0.68 | 0.35× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (no index) | 1.63 | 1.01 | 0.62× | JTS per row | vectorized (GEOS) |
| intersects a query rectangle (build STRtree + query) | 14.19 | 6.60 | 0.47× | JTS STRtree, hand-written | shapely STRtree |
| buffer 10 m, total area | 84.71 | 298 | 3.52× | buffer | vectorized (GEOS) |
| spatial join 200000 points within polygons | 37.97 | 43.46 | 1.14× | sjoin | sjoin (STRtree) |
| nearest join 20000 points to polygons | 43.44 | 110 | 2.53× | sjoinNearest | sjoin_nearest |
| dissolve 5000 polygons by canton (union) | 33.86 | 113 | 3.33× | dissolve | dissolve |
| overlay 5000 polygons with a grid of 400 cells (intersection) | 74.89 | 45.09 | 0.60× | overlay | overlay |
| clip 50000 polygons to a rectangle | 32.74 | 11.85 | 0.36× | clip | clip |
| write GeoJSON (50000 polygons) | 295 | 890 | 3.02× |  | to_json |
| read GeoParquet (50000 polygons) | 18.74 | 28.67 | 1.53× | readParquet | read_parquet (pyarrow) |
| write GeoParquet (50000 polygons) | 22.00 | 36.34 | 1.65× | writeParquet | to_parquet (pyarrow) |

