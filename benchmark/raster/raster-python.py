#!/usr/bin/env python3
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The Python solution of the raster benchmark (README.md): rioxarray and xarray over NumPy, exactextract for the zones.

    uv run --project benchmark/raster python benchmark/raster/raster-python.py <data name> <data dir> <time.csv>

The bands read into memory by rioxarray (NoData as NaN, as 64-bit floats, as MOLAP and terra hold them), the zones made a
GeoDataFrame and the points arrays, not timed. Each question answered twice (run 1, run 2), its answer computed (xarray
is eager on arrays in memory), and its time and check values appended to the time.csv in db-benchmark's format, as the
other solutions do. The zones by exactextract, which weighs each cell by the share of it a zone covers, as MOLAP does:
given band 1 as a GDAL dataset in memory (rasterio's MemoryFile, made when loading), which exactextract reads in C++;
given the xarray, it reads it window by window through Python, 5 times slower (9 s here).
"""

import gc
import os
import platform
import sys
import time
import timeit

import exactextract
import geopandas as gpd
import numpy as np
import pandas as pd
import rasterio
import rasterio.io
import rioxarray
import shapely
import xarray as xr

data_name, data_dir, time_csv = sys.argv[1:4]

HEADER = ["nodename", "batch", "timestamp", "task", "data", "in_rows", "question", "out_rows", "out_cols", "solution",
          "version", "git", "fun", "run", "time_sec", "mem_gb", "cache", "chk", "chk_time_sec", "comment", "on_disk",
          "machine_type"]
version = f"xarray {xr.__version__}, rioxarray {rioxarray.__version__}, exactextract {exactextract.__version__}"


def str_round(x):
    """As db-benchmark's helpers: floats rounded to 3 decimals, integers as they are."""
    x = x.item() if isinstance(x, np.generic) else x
    if isinstance(x, float) and x == round(x) and abs(x) < 2 ** 53:
        return str(int(x))
    return str(round(x, 3)) if isinstance(x, float) else str(x)


def write_log(question, in_rows, out_rows, out_cols, run, time_sec, chk, chk_time_sec):
    row = [platform.node(), os.environ.get("BATCH", ""), time.time(), "raster", data_name, in_rows, question, out_rows,
           out_cols, "python", version.replace(",", ";"), "", "xarray", run, round(time_sec, 3), "", "TRUE",
           ";".join(str_round(x) for x in chk), round(chk_time_sec, 3), "", "FALSE",
           os.environ.get("MACHINE_TYPE", "local")]
    append = os.path.isfile(time_csv) and os.path.getsize(time_csv) > 0
    with open(time_csv, "a" if append else "w") as f:
        if not append:
            f.write(",".join(HEADER) + "\n")
        f.write(",".join(str(x) for x in row) + "\n")


def shape(ans):
    """The rows and columns of an answer: the cells of an array, the rows of a frame."""
    if isinstance(ans, pd.DataFrame):
        return len(ans), len(ans.columns)
    if isinstance(ans, xr.Dataset):
        return 1, len(ans.data_vars)
    return int(ans.size), 1


def question(name, answer, check, in_rows):
    for run in (1, 2):
        gc.collect()
        start = timeit.default_timer()
        ans = answer()
        t = timeit.default_timer() - start
        start = timeit.default_timer()
        chk = check(ans)
        chk_t = timeit.default_timer() - start
        rows, columns = shape(ans)
        write_log(name, in_rows, rows, columns, run, t, chk, chk_t)
        print(f"{name}, run {run}: {t:.3f} s, {rows} rows, chk {';'.join(str_round(x) for x in chk)}", flush=True)
        del ans


def count_sum(a):
    """The number of values (not NaN) and their sum."""
    v = np.asarray(a)
    return [int(np.count_nonzero(~np.isnan(v))), float(np.nansum(v))]


start = timeit.default_timer()
tif = rioxarray.open_rasterio(os.path.join(data_dir, f"{data_name}.tif"), masked=True).astype(np.float64).load()
b1 = tif.sel(band=1, drop=True)
b2 = tif.sel(band=2, drop=True)
zones_df = pd.read_csv(os.path.join(data_dir, f"{data_name}_zones.csv"))
zones = gpd.GeoDataFrame({"id": zones_df["id"]}, geometry=shapely.box(zones_df["xmin"], zones_df["ymin"],
                                                                      zones_df["xmax"], zones_df["ymax"]), crs=2056)
points = pd.read_csv(os.path.join(data_dir, f"{data_name}_points.csv"))
px = xr.DataArray(points["x"].to_numpy(), dims="point")
py = xr.DataArray(points["y"].to_numpy(), dims="point")
cells = int(b1.size)
# Band 1 for exactextract: a GDAL dataset in memory, of the same 64-bit floats (NaN without a value)
memory = rasterio.io.MemoryFile()
with memory.open(driver="GTiff", width=b1.sizes["x"], height=b1.sizes["y"], count=1, dtype="float64", nodata=np.nan,
                 crs=b1.rio.crs, transform=b1.rio.transform(), tiled=True, blockxsize=256, blockysize=256) as written:
    written.write(b1.values, 1)
b1_gdal = memory.open()
print(f"read {data_name}: {b1.sizes['x']} x {b1.sizes['y']} cells, {len(zones)} zones, {len(points)} points in "
      f"{timeit.default_timer() - start:.1f} s", flush=True)

SUMMARY = ["count", "sum", "mean", "std", "min", "max"]
question("summary statistics",
         lambda: xr.Dataset({"count": b1.count(), "sum": b1.sum(), "mean": b1.mean(), "std": b1.std(),
                             "min": b1.min(), "max": b1.max()}),
         lambda ans: [ans[k].item() for k in SUMMARY], cells)
question("map algebra normalized difference", lambda: (b2 - b1) / (b2 + b1), count_sum, cells)
# The class of [0, 20) 1, … [80, 100] 5: np.digitize by the lower bounds; NaN stays NaN
question("reclassify into 5 classes",
         lambda: xr.where(b1.isnull(), np.nan, xr.apply_ufunc(np.digitize, b1, kwargs={"bins": [20, 40, 60, 80]}) + 1),
         count_sum, cells)
question("block means 10x10", lambda: b1.coarsen(y=10, x=10).mean(), count_sum, cells)
ZONAL = ["count", "sum", "mean", "min", "max"]
question("zonal statistics 10k zones",
         lambda: exactextract.exact_extract(b1_gdal, zones, ZONAL, output="pandas"),
         lambda ans: [float(ans[k].sum(skipna=True)) for k in ZONAL], cells)
# The cell holding each point: the nearest center, on a regular grid (no point on an edge)
question("values at 1M points", lambda: b1.sel(x=px, y=py, method="nearest"), count_sum, cells)
print(f"Python {platform.python_version()}, {version}, NumPy {np.__version__}")
