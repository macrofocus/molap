# MOLAP's raster benchmark

MOLAP (molap-raster) against PostGIS, terra (R, with exactextractr) and rioxarray/xarray (Python, with exactextract) on
six questions about a raster: its summary statistics, map algebra, a reclassification, block means, the statistics of
zones and the values at points. It follows the
[db-benchmark](../db-benchmark/README.md)'s protocol, as the [time-series benchmark](../timeseries/README.md) does:
each solution runs on its own, answers each question twice (run 1, run 2), materialises its answer inside the timing,
and writes its time and check values to a `time.csv` in db-benchmark's format. Then db-benchmark's `report.py` (task
`raster`) compares the check values and writes `benchmark/results/raster/raster-<data>.json`, which the MOLAP
website draws (`/benchmarks/#raster`).

```bash
benchmark/raster/run.sh                         # CELLS=2.4e7 by default; PUBLISH=1 writes the results into the repository
SOLUTIONS=molap CELLS=9.6e7 benchmark/raster/run.sh
```

It needs uv (`pyproject.toml`: NumPy and rasterio for the data, psycopg for PostGIS, xarray, rioxarray, exactextract
and GeoPandas for the Python solution), R with terra, sf and exactextractr, a JDK, and PostgreSQL with PostGIS and
`raster2pgsql` (Postgres.app has them all; on Linux the packages of PostgreSQL and PostGIS). PostGIS runs on
the private server of the db-benchmark (`../db-benchmark/postgres/pg.sh`, port 5499, 16 GB of shared buffers, parallel
queries on up to 16 workers), which `run.sh` initialises and starts, in a database `raster` of its own. The options are
in the header of `run.sh`.

## Data

`datagen.py` (seed 108) writes into `build/raster-benchmark/data`, for the data `R1_<cells>`:

- `R1_<cells>.tif`: a GeoTIFF of two bands of 32-bit floats on a grid of Swiss LV95 (EPSG:2056) over 360 by 240 km,
  6,000 by 4,000 cells of 60 m for 2.4e7 (9,000 by 6,000 of 40 m for 5.4e7, 12,000 by 8,000 of 30 m for 9.6e7), tiled
  by 256 by 256, uncompressed. Band 1 is a smooth field from 0 to 100 (waves and noise); band 2 a field from 20 to 100
  that falls where band 1 rises. Sixty round lakes (11 % of the cells) have no value (NoData -9999) in both bands.
- `R1_<cells>_zones.csv`: 10,000 rectangles of 5 to 100 cells on a side, at random, some over the lakes, some
  overlapping. Their edges are those of cells: PostGIS takes the cells whose center is inside a zone (`ST_Clip`), MOLAP,
  exactextractr and exactextract every cell by the share of it a zone covers, which then gives the same cells.
- `R1_<cells>_points.csv`: 1,000,000 points at random inside the grid, written in full, none on the edge of a cell. On
  an edge, PostGIS's `ST_Value` takes the cell to the west (north), MOLAP the one to the east (south), as
  `ST_WorldToRasterCoord` does: with the points rounded to the millimetre, 31 of a million fell on an edge.

Loading is not timed. MOLAP reads the GeoTIFF (its own reader) and holds both bands in memory (`MemoryRaster`, NoData as
NaN). terra reads it with `rast` and `toMemory` (doubles in memory); the Python solution with
`rioxarray.open_rasterio(masked=True)`, as 64-bit floats, loaded. PostGIS loads it with `raster2pgsql -t 200x200 -k -I -C`: tiles of 200 by 200 cells (a multiple of the blocks of
q4), the tiles without a value kept, a GiST index on their envelopes, the constraints of a raster column. The zones
and points become tables of geometries with GiST indexes, then `VACUUM ANALYZE`.

## Questions

Of band 1 unless said otherwise. Check values in brackets: the same for both.

| Question | What | MOLAP | PostGIS | terra | rioxarray/xarray |
| --- | --- | --- | --- | --- | --- |
| summary statistics | count, sum, mean, standard deviation (of the population), minimum and maximum of the cells with a value (all six) | `statistics` (whole, as `zonal` of the grid's extent) | `ST_SummaryStatsAgg` | `global(…, na.rm = TRUE)` | `count`, `sum`, `mean`, `std`, `min`, `max` |
| map algebra normalized difference | (b2 − b1) / (b2 + b1), no value where either has none (count, sum) | `combine` with the expression, read whole (`window`) | `ST_MapAlgebra` of two rasters with the expression, 64-bit floats | `(b2 - b1) / (b2 + b1)` | `(b2 - b1) / (b2 + b1)` |
| reclassify into 5 classes | 1 to 5 for [0, 20), [20, 40), … [80, 100] (count, sum) | `classify(breaks = 0, 20, …, 100)`, read whole | `ST_Reclass`, 8-bit classes | `classify(right = FALSE, include.lowest = TRUE)` | `np.digitize` through `apply_ufunc`, `where` |
| block means 10x10 | the mean of each block of 10 by 10 cells, of the cells with a value (count, sum) | `aggregate(factor = 10, MEAN)` | `ST_SummaryStats` of `ST_Tile(rast, 10, 10)` | `aggregate(fact = 10, mean, na.rm = TRUE)` | `coarsen(y = 10, x = 10).mean()` |
| zonal statistics 10k zones | count, sum, mean, minimum and maximum of each zone (their sums over the zones) | `zonal`, the zones in the grid's coordinates | `ST_SummaryStatsAgg(ST_Clip(…))` grouped by zone, the tiles joined by `ST_Intersects` | `exactextractr::exact_extract` | `exactextract.exact_extract` |
| values at 1M points | the value of the cell holding each point (count, sum) | `valuesAt`, nearest, the points in the grid's coordinates | `ST_Value(rast, 1, point)`, the tiles joined by `ST_Intersects` | `extract(method = "simple")` | `sel(x, y, method = "nearest")`, pointwise |

How each materialises its answer: MOLAP's map algebra and classes are rasters computed when read, read whole into an
array; its statistics and values are arrays. PostGIS creates a table (`CREATE UNLOGGED TABLE ans AS …`), as the
db-benchmark's PostgreSQL solution does. terra's and xarray's answers are rasters in memory, data frames or arrays,
computed when made. The rows out are the cells of a raster, the blocks, the zones or the points.

exactextract (Python) is given band 1 as a GDAL dataset in memory (rasterio's `MemoryFile`, made when loading), which it
reads in C++. Given the xarray itself, it reads it window by window through Python and takes 9 s rather than 1.3 s.

What PostGIS needs said:

- `ST_Rescale` takes the algorithms `Average`, `Sum`, `Med` and `Mode` without complaint, and gives the nearest cell
  for each (PostGIS 3.7.0, GDAL 3.13): the block means cut each tile into tiles of 10 by 10 cells instead.
- A tile that only touches a zone along an edge is left out of the join (`NOT ST_Touches(ST_Envelope(rast), zone)`):
  `ST_Clip` would take a row or column of its cells along that edge, 4,866 cells too many over the 10,000 zones.

MOLAP's zones and points are given in the coordinates of the grid (`crs = grid.crs`), not in longitudes and latitudes,
so that their edges and positions are exact there, as in PostGIS.

## Output

In `OUT`: `time.csv`, `<solution>.log`, `loads.csv` (the load average before and after each solution),
`environment.txt` and `report.md` (run 1 as a table). The JSON has db-benchmark's format, with task `raster` and data
`R1_<cells>`. A solution whose check values differ from those most solutions agree on is listed under `chk_mismatch`
(of two solutions, both when they differ).
