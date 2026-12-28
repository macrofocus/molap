# MOLAP vs Kotlin DataFrame vs pandas/GeoPandas (and the db-benchmark, PostGIS)

2026-11-20

## Summary

MOLAP is the best of the three for live, interactive analytics embedded in an app; pandas/GeoPandas is the broadest for analysis; Kotlin DataFrame is the most type-safe for JVM notebooks and scripts.

- **MOLAP** (Macrofocus, Kotlin Multiplatform): event-driven views, an OLAP cube with cached drill-down, crossfilter-style dimensions and an expression language. Runs on the JVM, JS, Wasm and Apple native.
- **Kotlin DataFrame** (JetBrains, 1.0.0 in this repo): immutable, typed, hierarchical frames for the JVM, built around Kotlin Notebook.
- **pandas / GeoPandas** (Python): the reference for breadth, from time series and reshaping to I/O and a full GIS stack (GDAL, PROJ, GEOS).

MOLAP's facts come from reading its source in this repo. The other two are described from knowledge of their APIs, not from running them, except in the benchmark.

Two more JVM libraries are compared in [Other JVM libraries](#other-jvm-libraries-deephaven-and-dflib): **Deephaven**, the closest to MOLAP's live views, and **DFLib**, the most active pure-Java data frame. Neither is in the benchmark.

## Architecture

The three differ most in how data is keyed and whether a frame reacts to changes: only MOLAP's views follow their source.

| Aspect | MOLAP | Kotlin DataFrame | pandas / GeoPandas |
| --- | --- | --- | --- |
| Platforms | JVM, JS, Wasm, Apple native (some I/O JVM-only) | JVM only | CPython |
| Data model | `DataFrame<Row, Column, Value>`: rows and columns keyed by any type | Named, ordered columns; rows by position | Labelled `Index` / `MultiIndex` on both axes |
| Storage | Several back ends: row-major `SimpleDataFrame` (boxed), `ColumnStoreDataFrame`, list/map-backed, JDBC, Parquet and GeoJSON frames | Columnar, typed columns | NumPy arrays, or Arrow dtypes |
| Mutability | Mostly views: filter, reindex, remap and subset don't copy; `MutableDataFrame` exists | Immutable; each operation returns a new frame | Mutable; Copy-on-Write by default in pandas 3 |
| Reactivity | Listeners on frames and dimensions; views update with their source | None | None |
| Nested data | Values can be anything; no nested columns | Column groups and frame columns | Object columns, `json_normalize` |
| Typing | Typed `ColumnKey<C, T>`; KSP `@ColumnSchema` generates schema objects and row-to-interface mapping | Compiler plugin and `@DataSchema` generate typed accessors; rich column DSL | Dynamic, dtypes checked at run time |
| Parallelism | CSV, expressions, sorts, group-bys, joins, pivots and spatial operations on several threads, on the JVM and in the C library; one thread in JavaScript and Wasm | Mostly single-threaded | Single-threaded (GIL); Dask, Modin or Polars to scale |

## Transformations

All three cover the everyday verbs; pandas and MOLAP both cover windows, resampling, exponential weighting and date offsets; Kotlin DataFrame has little of either.

| Operation | MOLAP | Kotlin DataFrame | pandas |
| --- | --- | --- | --- |
| Select, remove, rename, move | Yes, with a selector DSL, `moveAfter`, `sortColumnsByName` | Yes, richest selector DSL (by type, nested) | Yes |
| Computed columns | Lambdas, typed `addComputed`, and a string expression language (math, string, `RGB`/`HSB`/`COLORINTERP`) | `add`, `convert`, `update` | `assign`, `eval`, `query` |
| Filter, head, sample, chunk | Yes, plus `filterDouble`, `takeWhile`, `xs` | Yes | Yes (`loc`, `iloc`, masks) |
| Sort | Multi-key `sortBy {}` DSL, `sortWith` | Yes | Yes |
| Joins | Inner, left, right, full, semi (`filterJoin`), anti (`excludeJoin`), predicate (`joinWith`), as-of (`mergeAsof`: backward, forward, nearest, tolerance, by) | Same set, incl. `joinWith` | `merge`, `join`, `merge_asof`, `merge_ordered` |
| Missing values | `fillNulls`, `fillNaNs`, `fillNA`, `dropNulls`, `dropNA` | Same family | `fillna`, `dropna`, `interpolate`, `ffill`, `bfill` |
| Type conversion | `convert`, `parse` with auto-converters (dates, instants, geometry), `inferType`, `convertTo(schema)` | `convert`, `parse`, `convertTo<T>` | `astype`, `to_datetime`, `to_numeric` |
| Reshape | `pivot`, `pivotCounts`, `gather`, `explode`, `implode`, `split`, `merge`, `transpose` | Same, plus `flatten`, `group`, `ungroup` | `pivot_table`, `melt`, `stack`, `unstack`, `crosstab`, `get_dummies` |
| Windows, time series | `shift`, `diff`, `rolling` (sum, mean, min, max, std, variance, median, quantile, count, apply; centred, `minPeriods`), `resample` (LocalDate, LocalDateTime, Instant, DateTimeTz; ms to years, time zones, empty bins filled), `ewm` (mean, variance, std; alpha, span, com, half-life, adjust), all also within groups; date offsets (business days with holidays, month, quarter and year ends and starts, weekdays: `offset`, `rollForward`, `rollBack`, `isOnOffset`, `businessDaysBetween`, `DateOffset.range`); `cumSum`, `rank` | `cumSum`, `diff`, `prev()`/`next()` on rows | `rolling`, `expanding`, `ewm`, `resample`, `shift`, `pct_change`, time zones |
| String and date helpers | Expression functions (`UPPER`, `LPAD`, `SUBSTRING`), `DateTimeTz` | Kotlin stdlib in lambdas | `.str`, `.dt`, `.cat` accessors |
| Categorical type | Through dimensions, not a dtype | No | `category` dtype |

## Aggregation and analysis

Aggregation is MOLAP's strongest area: it alone has an OLAP cube and crossfilter-style subsets, while pandas has the widest statistics.

| Capability | MOLAP | Kotlin DataFrame | pandas |
| --- | --- | --- | --- |
| Group-by and aggregate | `groupBy().aggregate { sum, mean, min, max, median, std, first, count, countDistinct, percentile }`, `sortByCount`, iteration over groups | `groupBy().aggregate {}`, very flexible, nested results | `groupby().agg / transform / apply / filter`, named aggregation |
| OLAP cube | `InMemoryCube`, cuboids (apex, drilled), pivot, cuboid and order queries, dice, roll-up and drill-down; results cached | No | No (`pivot_table` with margins comes closest) |
| Crossfilter subsets | `SubsetDataFrame` with categorical, ordinal, binning, multi-binning and distribution dimensions, incremental reducers | No | No |
| Descriptive statistics | `describe`, `valueCounts`, `percentile`, `corr`, `rank`, quartiles, variance (incl. by population) | `describe`, `corr`, `std`, `median`, `percentile`; cached statistics | Most complete: `quantile`, `cov`, `skew`, `kurt`, `mode`, `cut`, `qcut` |
| Hierarchies | `hierarchy(id, parent)`: any aggregation of `groupBy` over each row and all below it, levels, paths, as live columns; quantities multiplied through lists of parts with several parents (new in 2027.1.0, experimental) | No | No (a loop of joins, or NetworkX) |
| Networks and graphs | `networkOf`: nodes and links with checked keys; degree, components, PageRank, betweenness, closeness, cores, clustering and communities (Leiden, Louvain) as live columns, shortest and critical paths, links between groups of nodes, filters, GraphML, GEXF, Pajek and GML files (new in 2027.1.0, experimental); no flows or drawing | No | No (NetworkX instead, with hundreds of algorithms) |

## I/O

MOLAP leads on database connectivity and on formats that run in the browser; pandas reads the most formats overall.

| Format | MOLAP | Kotlin DataFrame | pandas |
| --- | --- | --- | --- |
| CSV, TSV | Own tokenizer, multi-line headers, multiplatform | Yes (Deephaven-based parser) | Yes (C or pyarrow engine) |
| JSON | Yes | Yes, nested into column groups | Yes |
| Excel | xls, xlsx, ods read; xlsx write; pure Kotlin, also on Wasm | xls, xlsx via Apache POI (JVM) | Via openpyxl, xlrd, odf |
| Parquet | Pure-Kotlin reader and writer in common code, plus a JVM module; GeoParquet | Read, through Arrow | Read and write (pyarrow, fastparquet) |
| Arrow, Feather | Yes (JVM) | Yes | Yes |
| SQL | JDBC frames for about 15 vendors (PostgreSQL/PostGIS, MySQL, SQL Server, Oracle, DB2, SQLite, DuckDB, ClickHouse, Snowflake, BigQuery, Redshift, Databricks, Trino, Hive), SSH tunnels, keychain secrets; PostgreSQL and QuestDB write | JDBC read for the major databases | Read and write via SQLAlchemy |
| Other | Zarr, SPSS `.sav`, PSS/E power-system cases, HTML export | OpenAPI schemas, HTML | HDF5, Stata, SAS, SPSS, ORC, XML, HTML tables, pickle |
| Notebooks | Jupyter integration module | First-class in Kotlin Notebook | First-class |
| Interop | Kotlin lists and objects, Arrow | From Kotlin lists and objects | NumPy, Arrow, Polars |

## Geospatial

GeoPandas still reads more formats (all of GDAL) and knows every coordinate system (PROJ); MOLAP now has the core spatial operations on frames and reprojection between the systems most met, as live views, and runs them in the browser without GDAL or PROJ.

| Capability | MOLAP (`geojson`, `parquet`, `postgresql`) | Kotlin DataFrame (`dataframe-geo`, experimental) | GeoPandas |
| --- | --- | --- | --- |
| Geometry | JTS geometries as cell values; WKB and WKT; geometry auto-conversion | JTS via GeoTools | Shapely 2 (GEOS), vectorized `GeoSeries` |
| Formats | GeoJSON read and write, Shapefile (own reader), GeoParquet, PostGIS | GeoJSON, Shapefile (GeoTools) | Everything GDAL reads (GPKG, FlatGeobuf, KML, File GDB), GeoParquet, GeoArrow, PostGIS |
| Coordinate systems | `CoordinateSystem` (WKT or `EPSG:` codes of a built-in table: WGS 84 and ETRS89 with their UTM zones, Web and World Mercator, LV95, LV03, British National Grid, Lambert-93, LAEA Europe, RD New, Gauss-Krüger, Conus Albers) and `toCrs` between any two: transverse Mercator/UTM, Lambert conformal conic, Mercator, Albers, LAEA, oblique stereographic, Swiss oblique Mercator, forward and inverse, seven-parameter datum shifts or grids of shifts, NTv2 or PROJ's GeoTIFF (CHENyx06, OSTN15, BETA2007…, given as files), heights above geoids (EGM96, chgeo2004, GEOID18…: PROJ's vertical grids, GeoTIFF or GTX), coordinates of epochs moved by velocity grids (NKG_RF17vel, NAD83v70VG…) or deformation models (NZGD2000: steps, piecewise and exponential relaxations of earthquakes), within 2 mm of PROJ | GeoTools CRS and reprojection | Full PROJ via pyproj: `to_crs` to any CRS |
| Spatial operations on frames | `sjoin` (intersects, contains, within, covers, covered by, touches, crosses, overlaps, dwithin; inner, left, right, full), `sjoinNearest` (ties, max distance, distance column), `overlay` (intersection, union, identity, symmetric difference, difference), `clip`, `dissolve` and `buffer`, live views; other JTS operations row by row in lambdas | Minimal | `sjoin`, `sjoin_nearest`, `overlay`, `dissolve`, `clip`, `buffer`, `centroid`, `distance`, STRtree index |
| Rasters | `molap-raster`: GeoTIFF (Cloud Optimized ones by HTTP ranges) and Zarr in common code, NetCDF on the JVM; map algebra, classes, zonal statistics weighted by the share of each cell, values at points, blocks, resampling, rasterizing, series along time | None | None: rasterio, rioxarray, xarray and exactextract beside it, with every format of GDAL and more operations (focal filters, terrain, mosaics) |
| Mapping | Through Macrofocus's own map views | Kandy | `plot()`, `explore()` (folium) |

## Performance

On 1 million rows, MOLAP's column store beats Kotlin DataFrame on almost every operation and pandas on sorts, group-bys and joins; pandas wins on vectorized arithmetic and reshaping.

![Time per operation at 1 million rows](tabular-times.png)

*`benchmark/run.sh` · 1,000,000 rows, 1,000 categories · Apple M-series, 18 cores, JDK 25, Python 3.13, pandas 3.1.1 · 2026-11-20*

The 14 November baseline (MOLAP 5× slower at group-by, 7× at CSV) measured the row-major `SimpleDataFrame`. The column store reverses it: group-by 2.6 ms against 50 ms, CSV 9 ms against 21 ms. MOLAP's string columns are dictionary-encoded when built, which explains its lead on string sorts, distinct values and joins; pandas 3 uses Arrow strings, not `category`. Memory for the frame: MOLAP column store 18 MB, pandas 37 MB, Kotlin DataFrame 54 MB, MOLAP legacy 73 MB.

Row lambdas are where pandas falls behind: a row-wise filter takes 1,129 ms with `apply(axis=1)` against 17 ms in MOLAP.

Rerun on 2026-12-07 (Apple M1 Ultra, 20 cores, JetBrains Runtime 25.0.5.1, Python 3.14.6, pandas 3.1.2, Polars 2.2.0; raw results in `results/2026-12-07/`, MOLAP the median of three runs), after the kernels that closed MOLAP's losses to pandas and Polars: MOLAP is faster than pandas on 45 of the 50 vectorised operations (3.6× on their geometric mean), than Polars on one thread on 31 (1.9×), and slower than Polars on 20 cores on 30 (Polars 1.4×). Median 72 → 8.1 ms (pandas 11.4), describe 212 → 51 (pandas 67, Kotlin DataFrame 337), gather 65 → 11 (pandas 17), `rowSum` over named columns 34 → 5.7 (pandas 7.6), `update(...).whereDouble { }` 16 → 5.7 (pandas 3.5), `addComputed` 7.5 → 2.1 (pandas 2.1), parsing CSV 17.6 → 12.1 ms (pandas 21) and writing it 36 → 3.7 (pandas 212), a range join `joinWhere` 26 → 9.6 (pandas 17). pandas still leads on a sum (0.39 against 1.03 ms), the update (3.5 against 5.7), concat (2.7 against 17), building from columns (28 against 29) and value counts (13 against 16 in these runs; `valueCounts` now reads the value of each group from its first row rather than boxing the whole column, 4.4 → 2.0 ms measured alone).

### Geospatial (50,000 polygons, 200,000 points)

MOLAP is faster than GeoPandas on the spatial operations of frames on one thread too (as in a browser), but for the buffer and the dissolve, whose time goes into JTS's algorithms; on the JVM its rows are computed in parallel (18 cores here; GeoPandas runs on one). It reads Shapefiles and writes GeoJSON 3 to 5 times faster; GeoPandas still reads GeoJSON faster. MOLAP times after 25 warm-up runs, on one thread (`GEO_BENCHMARK_PROCESSORS=1`) and on 18.

| Operation | MOLAP, 1 thread (ms) | MOLAP, 18 threads (ms) | GeoPandas (ms) | MOLAP method |
| --- | --- | --- | --- | --- |
| Read GeoJSON | 276 | 236 | 205 | Built in |
| Read Shapefile (LV95) | 9.8 | 11.6 | 45 | Built in |
| Read Shapefile, convert to WGS84 | 81 | 83 | 131 | Built in (`.prj`) |
| Reproject 50,000 polygons LV95 to WGS84 | 75 | 6.3 | 86 | `toCrs` |
| Total area | 0.25 | 0.34 | 0.35 | JTS per row |
| Centroids | 2.9 | 3.1 | 8.5 | JTS per row |
| Intersects a rectangle (STRtree) | 14 | 15 | 4.5 | Hand-written JTS STRtree |
| Buffer 10 m, total area | 230 | 32 | 184 | `buffer` (16 segments a quarter, as GeoPandas) |
| Spatial join, points within polygons | 17 | 5.5 | 31 | `sjoin` (grid of envelopes, prepared polygons) |
| Nearest join, 20,000 points to polygons | 12 | 3.2 | 80 | `sjoinNearest` (growing boxes in the grid) |
| Dissolve 5,000 polygons by canton | 104 | 11 | 75 | `dissolve` (the groups in parallel) |
| Overlay 5,000 polygons with a grid of 400 cells | 24 | 5.3 | 30 | `overlay` (the rows cut in parallel) |
| Clip 50,000 polygons to a rectangle | 2.4 | 2.8 | 8.0 | `clip` |
| Write GeoJSON | 172 | 160 | 545 | Built in |

On one thread, reprojection takes half the time it did (151 ms): the geodetic latitude of a geocentric point iterated on its tangent, without trigonometry until the end and stopped once converged, and the inverses of the Swiss oblique Mercator and the oblique stereographic iterated on the sine of the latitude (two logarithms a step). The spatial join (87 ms) and the nearest join (141 ms) look into a grid of the envelopes rather than an R-tree, and test a point against a polygon of few vertices by counting crossings rather than indexing its edges.

### PostGIS (2026-12-15)

`postgis_benchmark.py` times the same operations in PostGIS 3.7 (PostgreSQL 19 of Postgres.app, the private server of `db-benchmark/postgres/pg.sh`): reading a file is loading it into a table (`shp2pgsql`, `ogr2ogr`), the GiST index is built inside the timing of the rectangle query, results that are geometries become tables. Rerun the same day for MOLAP and GeoPandas with a load average of about 10 from other work on the 20 cores, so their times are up to twice those above; `results/languages/postgis.json` and `geopandas.json` hold that run.

| Operation | MOLAP, 1 thread (ms) | MOLAP, 20 threads (ms) | PostGIS (ms) | GeoPandas (ms) |
| --- | --- | --- | --- | --- |
| Read GeoJSON | 510 | 415 | 686 | 357 |
| Read Shapefile (LV95) | 16 | 17 | 303 | 82 |
| Read Shapefile, convert to WGS84 | 164 | 162 | 588 | 246 |
| Reproject 50,000 polygons LV95 to WGS84 | 160 | 15 | 117 | 161 |
| Total area | 0.80 | 1.2 | 64 | 0.67 |
| Centroids | 6.4 | 5.3 | 33 | 16 |
| Intersects a rectangle (STRtree / GiST) | 32 | 28 | 80 | 7.4 |
| Buffer 10 m, total area | 451 | 105 | 877 | 322 |
| Spatial join, points within polygons | 43 | 21 | 1,321 | 64 |
| Nearest join, 20,000 points to polygons | 44 | 38 | 605 | 180 |
| Dissolve 5,000 polygons by canton | 210 | 41 | 136 | 128 |
| Overlay 5,000 polygons with a grid of 400 cells | 74 | 140 | 55 | 54 |
| Clip 50,000 polygons to a rectangle | 14 | 29 | 40 | 14 |
| Write GeoJSON | 306 | 290 | 162 | 1,002 |

PostGIS pays for SQL on tables: per-row functions run through the executor, the spatial join probes the GiST index once per point (10 µs each). It is faster than MOLAP on one thread at the dissolve, the overlay and writing GeoJSON (`ST_AsGeoJSON` and `json_agg` in C).

### Memory of a table (2026-12-27)

`memory/run.sh` measures what the million rows of `dataset.csv` take in each library, alone in a process holding several copies of the table: what the copies add, divided by their number (the heap after a full collection on the JVM, the USS of the process for Python). Results in `results/memory/memory.json`, in MB of 1,048,576 bytes.

| Library | Read from CSV | With MOLAP's types | Compressed |
|---|---|---|---|
| MOLAP | 19.0 | 19.0 | |
| DuckDB 2.0.1 | 35.5 | 19.5 | 9.5 |
| pandas 3.1.2 | 39.1 | 17.9 | |
| Polars 2.2.0 | 39.7 | 21.1 | |
| Kotlin DataFrame 1.0.0 | 106.0 | | |

MOLAP's types: integers of 32 bits and the text as a dictionary (category, Categorical, ENUM), which it takes by itself; the others read integers of 64 bits and a text per row unless told. pandas codes 1,000 categories in 16 bits, MOLAP in 32. Built from columns whose texts are shared, Kotlin DataFrame takes 53.4 MB (56 bytes a row: an `Integer` of 16, a `Double` of 24, four references), as `DataFrameComparisonBenchmark` has always measured; read from CSV each row has a `String` of its own (48 bytes). With `-XX:+UseCompactObjectHeaders`, 45.8 and 98.4 MB; MOLAP does not change. JProfiler on heap dumps gives the same retained sizes. Polars' `estimated_size()` leaves out the views of its strings (29.5 MB).

### Rasters against PostGIS, terra and xarray (2026-12-23)

`raster/run.sh` (`raster/README.md`) times molap-raster against PostGIS raster, terra (R, with exactextractr for the zones) and rioxarray/xarray (Python, with exactextract) on a GeoTIFF of 6,000 by 4,000 cells of two bands in Swiss LV95, 10,000 zones and a million points, in the db-benchmark's way (each question twice, its answer materialised, loading not timed; MOLAP, terra and xarray in memory, PostGIS in tiles of 200 by 200). Run 1 in seconds; the check values of all four agree on every question (`results/raster/`).

| Question | MOLAP | PostGIS | terra | rioxarray/xarray |
| --- | ---: | ---: | ---: | ---: |
| Summary statistics | 0.06 | 0.21 | 0.19 | 0.13 |
| Map algebra (b2 − b1) / (b2 + b1) | 0.05 | 16.6 | 0.24 | 0.03 |
| Reclassify into 5 classes | 0.06 | 0.74 | 0.12 | 0.13 |
| Block means 10 × 10 | 0.08 | 2.51 | 0.06 | 0.06 |
| Zonal statistics, 10,000 zones | 0.43 | 2.39 | 1.04 | 1.26 |
| Values at 1,000,000 points | 0.12 | 17.9 | 0.04 | 0.42 |
| **Total** | **0.79** | **40.4** | **1.69** | **2.03** |

MOLAP is 1st of 4, 2.1 times as fast as terra and 2.6 times as fast as xarray in all: the fastest on three questions, behind xarray on map algebra (0.03 s, NumPy's loops), xarray and terra on the block means and terra on the points (0.04 s). Its run 1 is mostly the JIT compiling its loops on their first use, and moves from one run to the next: 0.64 to 0.92 s in ten runs of MOLAP alone the same day, the same with the code of 2026-12-21 (published then at 0.66 s). In run 2 MOLAP is the fastest on all six (the points 4 ms, terra 30; map algebra 10 ms, xarray 27; the zones 51 ms, terra 1.09 s). PostGIS pays for SQL on tiles: its expression map algebra evaluates an SQL expression per cell, its `ST_Value` runs through the executor per point (19 µs each). PostGIS's `ST_Rescale` has no average (it takes the nearest cell for `Average`), so its block means cut the tiles into tiles of 10 by 10 cells. Python's exactextract is given the band as a GDAL dataset in memory; on the xarray itself it takes 9 s.

The first run of this benchmark (the same day) had MOLAP 3rd of 4, 5.50 s in all: no statistics of a whole raster (those of a polygon over the grid, which first listed the coverage of its 24 million cells, 1.04 s), map algebra calling the parsed expression per cell (1.97 s), classes through a function per cell (0.57 s), the blocks, zones and points on one thread, and a point located by a binary search on the centers (0.49 s). molap-raster now reads a raster held in memory where its values are (no copy of a window) and computes in parallel the statistics of a whole raster (`statistics`, new), the blocks, the zones (their coverage in arrays of primitives) and the points (an equally spaced axis by a division); an arithmetic expression of `combine` (+ − × ÷ of inputs and numbers) is compiled to loops over blocks of 2,048 cells, run in parallel, and `classify` (new) puts the cells into classes by intervals (terra's `classify`, PostGIS's `ST_Reclass`) in parallel.

## db-benchmark (2026-12-23)

The [db-benchmark](https://duckdblabs.github.io/db-benchmark/) of data frame libraries and analytical databases, run on this machine with its own data and scripts, MOLAP and PostgreSQL added (`db-benchmark/README.md`). Totals of run 1 in seconds, 10 million rows (0.5 GB); the load average before and after each solution is in the notes of the raw results (`results/db-benchmark/`).

| | MOLAP | PostgreSQL | pandas | Polars | DuckDB | DataFusion | chDB | Spark | Dask | data.table | dplyr | collapse |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| groupby, 10 questions | 0.88 | 15.7 | 5.87 | 0.73 | 0.35 | 0.50 | 0.79 | 18.8 (9) | 15.9 | 2.38 | 64.0 | 1.27 |
| join, 5 questions | 0.51 | 23.7 | 4.00 | 10.6 | 0.39 | 0.59 | 0.74 | 12.8 | 2.20 | 1.83 | 3.98 | 0.86 |

MOLAP is 5th of 12 on the group-bys and 2nd on the joins. The totals of MOLAP alone in run 1 moved the same morning between 0.79 and 0.90 s on the group-bys and between 0.45 and 0.55 s on the joins, so that it changes places with DataFusion on the joins from one run to the next. Run 1, by which db-benchmark ranks, includes the JIT compiling MOLAP's kernels on their first use; in run 2, the same work warm, MOLAP is the fastest on 7 of the 10 group-bys, 2nd on 2 and 6th on the sum by one key of 100 values (22 ms, DuckDB 4), and the fastest on all 5 joins. The check values agree but for chDB's median (approximate).

## Every benchmark again, on macOS and Linux (2026-12-25)

After the changes for x86 with many threads (loops compiled within their first use, group numbering without passes over all the rows, CSV read and written in pieces). MOLAP's totals in seconds, those published before and those of this run; every library's are in `results/comparison.md` (Mac); the Linux figures of this section are those of two Xeon Gold 6146 (24 cores), since replaced by those of the next section.

| | Mac, run 1 | Mac, run 2 | Linux x86, run 1 | Linux x86, run 2 |
| --- | ---: | ---: | ---: | ---: |
| Group by, 10 questions | 0.42 → 0.37 | 0.15 → 0.15 | 0.90 → 0.81 | 0.32 → 0.31 |
| Join, 5 questions | 0.21 → 0.19 | 0.10 → 0.11 | 0.56 → 0.49 | 0.29 → 0.26 |
| Time series | 0.97 → 0.54 | 0.42 → 0.16 | 2.68 → 1.70 | 1.57 → 0.53 |
| Rasters | 0.65 → 0.28 | 0.08 → 0.07 | 1.52 → 0.53 | 0.20 → 0.14 |

The geometric mean of the 56 operations of the Kotlin comparison goes from 2.68 to 2.37 ms on the Mac and from 6.75 to 5.77 ms on Linux; the twelve operations through the C library from Rust from 3.13 to 2.68 ms and from 8.12 to 6.11 ms.

- Slower in this run on the Mac: the group by of a text and an int column (5.1 to 8.4 ms) and the filter then group by from some languages. Run in turn with the code before, the group by takes 5.7 ms rather than 6.5 (medians of five starts), the filter then group by through the C library 5.0 rather than 5.5 (of eight): single operations of a few milliseconds move that much from one run to the next.
- On Linux, single operations of the C library move by up to 2× between starts (the sort by value from Python and C#: 37 ms here, 16 ms in twelve starts of either version). Where the library reuses memory its garbage collector has freed, one thread clears it first; new memory is touched by all of them. The group by of one column meets this more often than before (3.5 against 2.2 ms, the median of twelve starts).
- The figures of R on Linux published before were those of an older libmolap, linked statically.

## The x86 results from another server (2026-12-25)

The results on Linux x86, here and on the website, are now those of a server with two Xeon Gold 6348 (56 cores, 112 threads, 2021) rather than two Xeon Gold 6146 (24 cores, 48 threads, 2017): every library measured again there with the same scripts, PostgreSQL 18.7 instead of 19. The server was chosen after both had been measured, and MOLAP compares better on it overall. Totals in seconds, MOLAP's and the fastest other library's:

| | 6146, run 1 | 6348, run 1 | 6146, run 2 | 6348, run 2 |
| --- | ---: | ---: | ---: | ---: |
| Group by, 10 questions | 0.81, DuckDB 0.57 | 0.60, DuckDB 0.43 | 0.31, DuckDB 0.56 | 0.22, DuckDB 0.46 |
| Join, 5 questions | 0.49, DuckDB 0.46 | 0.44, DuckDB 0.34 | 0.26, DuckDB 0.44 | 0.12, DuckDB 0.32 |
| Time series | 1.70, Polars 3.57 | 1.56, Polars 2.15 | 0.53, Polars 3.10 | 0.30, Polars 2.07 |
| Rasters | 0.53, rioxarray/xarray 5.12 | 0.55, rioxarray/xarray 3.98 | 0.14, rioxarray/xarray 5.02 | 0.10, rioxarray/xarray 3.90 |

- MOLAP's place is the same in the four suites on both servers. Warm (run 2) its lead is larger on the 6348; the first time (run 1) it is smaller on the joins, the time series and the rasters: the other libraries gain more from the newer processors than the compilation of MOLAP's code does.
- Across the languages MOLAP's ratio to the other library is larger on the 6348 in 19 of 20 comparisons (from Python to Polars 1.66 to 1.76, from Kotlin to Polars 1.76 to 2.28). Four operations that it led go to the other library: writing CSV from Elixir, the total area against GeoPandas, the sum of two columns per row against Polars, and adding a column by a lambda of the row against Kotlin DataFrame.
- libmolap before this day could hang on that many threads (the lock of Kotlin/Native's `lazy`); these results are with the fix.

## The time series again (2026-12-26)

The first run of the time windows was slow on many threads: all of them were let into a loop taken for compiled that was not, and slowed each other down (`parallel.jvm.kt`, `watchedClosely`). With that corrected, every library measured again on both machines, the other suites as they were. Totals in seconds of the six questions:

| | Before, run 1 | Now, run 1 | Before, run 2 | Now, run 2 |
| --- | ---: | ---: | ---: | ---: |
| MOLAP, two Xeon Gold 6348 | 1.56 | 1.17 | 0.30 | 0.23 |
| Polars, there | 2.15 | 2.19 | 2.07 | 2.30 |
| MOLAP, M1 Ultra | 0.54 | 0.52 | 0.16 | 0.18 |
| Polars, there | 1.32 | 1.42 | 1.30 | 1.39 |

- On the five questions DuckDB answers (it has no exponentially weighted mean), on the Xeons, run 1: MOLAP 1.40 before and 1.07 now, DuckDB 1.40 and 1.34.
- The sum over the last hour gains most: 0.73 to 0.36 s there. One start each: in eight starts of the old and the new code in turn, the medians of run 1 were 1.50 and 0.96 s, those of run 2 0.30 and 0.34 s (within what they vary, 0.22 to 0.55 s).
- On the M1 Ultra the differences are those from one start to the next.

### Running it

One script runs all four benchmarks on the same data and writes `build/dataframe-benchmark/results.md` with every operation (60 tabular, 12 geo).

```bash
benchmark/run.sh            # SKIP_SLOW=1, SKIP_GEO=1, DATAFRAME_BENCHMARK_ROWS=…
```

- `DataFrameComparisonBenchmark` (molap-benchmark-kotlin-dataframe) times MOLAP and Kotlin DataFrame, and writes the rows to `dataset.csv` so pandas times the same values.
- `python_benchmark.py` (run with `uv`) times pandas and GeoPandas, and generates the geodata.
- `GeoComparisonBenchmark` (molap-geojson) times MOLAP on that geodata.
- `report.py` lines the results up by operation name.

## Other JVM libraries: Deephaven and DFLib

2026-12-11. Deephaven is the only other library whose tables follow their source, but it is a server that clients connect to, where MOLAP is a library embedded in the application and runs in the browser. DFLib is a plain in-memory data frame, close to Kotlin DataFrame in scope but written in Java.

Both are described from their READMEs, licences and release notes ([deephaven-core](https://github.com/deephaven/deephaven-core), [Deephaven Enterprise](https://deephaven.io/enterprise/docs/enterprise-overview/), [DFLib](https://github.com/dflib/dflib), [DFLib releases](https://github.com/dflib/dflib/releases)) and from knowledge of their APIs, not from running them.

| Aspect | MOLAP | Deephaven Community Core | DFLib |
| --- | --- | --- | --- |
| Kind | Library embedded in the application | Server (an engine with a web UI) that clients connect to; also embeddable in a JVM or Python process | Library embedded in the application |
| Platforms | JVM, JS, Wasm, Apple native | Server on the JVM (Java 17 to 25); clients in Python, Java, JavaScript, Go, R and C++ | JVM only (Java 21 from 2.0.0-M7) |
| Licence | Apache 2.0 | Deephaven Community License 1.0: source-available, not OSI open source, internal use; other uses need a commercial licence. Some parts are Apache 2.0 | Apache 2.0 |
| Maker | Macrofocus | Deephaven Data Labs, with a paid Enterprise edition | Andrus Adamchik and contributors; no commercial offer |
| Version | 2027.0.0, a pre-release of 2027.1.0 | Released continuously | 1.3.0 stable, 2.0.0-M7 milestone |
| Storage | Column store, row-major and backed frames (JDBC, Parquet, GeoJSON) | Column-oriented tables | Columns (`Series`), with a bitset `BooleanSeries` |
| Mutability | Mostly views; `MutableDataFrame` | Tables are derived from tables and recomputed by the engine | Immutable; each operation returns a new frame |
| Reactivity | Listeners on frames and dimensions; views update with their source, in process | **Ticking tables**: an update graph propagates added, removed and modified rows incrementally through every derived table; Barrage over Arrow Flight streams the changes to clients | None |
| Aggregation | `groupBy`, OLAP cube with cached drill-down, crossfilter subsets | `aggBy` and friends, updated incrementally; rollup and tree tables in the UI | `group` with aggregations, pivot |
| Time series | `rolling`, `resample`, `ewm`, `mergeAsof`, date offsets | As-of joins, rolling and cumulative operations, also incremental; built for market data | Window functions over partitions (`shift`, cumulative sums, row numbers) |
| Expressions | Lambdas, typed `addComputed`, string expression language | Formulas as strings, compiled to Java; Python functions | `Exp` DSL (`$int("a").gt(5)`), lambdas |
| Parallelism | CSV, expressions, sorts, group-bys, joins, pivots and spatial operations on several threads, on the JVM and in the C library; one thread in JavaScript and Wasm | Engine-managed, across the update graph | Parallel evaluation of columns (2.0.0-M5) |
| I/O | CSV, JSON, Excel, Parquet, Arrow, Zarr, JDBC for about 15 vendors, GeoJSON, Shapefile | CSV (the same parser Kotlin DataFrame uses), Parquet, Kafka, Iceberg, Arrow Flight; JDBC | CSV, Excel, JDBC, Avro, Parquet, JSON |
| Geospatial | Spatial operations on frames, reprojection | None built in | None |
| Notebooks and charts | Jupyter module; Macrofocus's views | Web UI with grids and plots, Jupyter widgets | Jupyter (its own JJava kernel), ECharts |

What this means for MOLAP:

- **Against Deephaven**, MOLAP's case is that it needs no server: the same live views run inside a desktop application, a Compose app or a browser tab, and the cube and crossfilter subsets are there for interactive exploration rather than for ticking market data. Deephaven is stronger where data arrives as a stream (Kafka) and many clients watch the same tables.
- **Against DFLib**, MOLAP has reactivity, the cube, time series, geospatial and the browser; DFLib is the simpler choice for plain Java code that needs a data frame and nothing more.

## Strengths and gaps

MOLAP now covers what pandas and GeoPandas are most used for; its edge is live, cached analytics that run everywhere Kotlin does.

| Library | Strengths | Gaps |
| --- | --- | --- |
| MOLAP | Event-driven views; OLAP cube with cached drill-down; crossfilter dimensions; expression language; widest database connectivity; pure-Kotlin Parquet, Excel and Zarr in the browser | Fewer file formats than GDAL and fewer coordinate systems than PROJ (no EPSG database, no download of grids); boxed row-major legacy frames use more memory |
| Kotlin DataFrame | Type safety (compiler plugin, column DSL); nested data; Kotlin Notebook | JVM only; not reactive; no OLAP; weak time series; geo still experimental |
| Deephaven | Incremental updates through every derived table; streaming to many clients (Barrage over Arrow Flight); Kafka and Iceberg; clients in six languages | A server to run; source-available, not open source; no geospatial; not in the browser or on native |
| DFLib | Plain Java, immutable, simple API; Apache 2.0; Jupyter and ECharts | JVM only; not reactive; no OLAP, no geospatial; 2.0 still in milestones |
| pandas / GeoPandas | Breadth: time series, reshaping, statistics, accessors, I/O, full GIS stack, the Python ecosystem | Dynamic typing; single-threaded; Python only, so not embeddable in a Kotlin app or the browser; row lambdas are 100 to 200 times slower than vectorized code |

What MOLAP still lacks against them is breadth rather than features: GDAL's formats, PROJ's database of systems, the NumPy and SciPy ecosystem (`shift`, `diff`, `rolling`, `resample`, `ewm`, `mergeAsof`, date offsets, `sjoin`, `sjoinNearest`, `overlay`, `clip`, `dissolve`, `buffer` and `toCrs` exist since 2026-11-20).
