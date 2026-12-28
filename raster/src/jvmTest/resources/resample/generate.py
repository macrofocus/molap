# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
What ResampleTest compares resample with: rasters taken onto other grids by xarray (2026.x: sel(method="nearest"), the
cells beyond half a cell outside the raster masked; interp(method="linear")) and exactextract (0.3: the mean of the
cells under the outline of each cell of the grid, weighted by their shares and, on a raster of latitudes and longitudes,
their spherical areas), the points and outlines carried between coordinate systems by PROJ (rasterio 1.5, GDAL 3.13).
A virtual environment with the system's GDAL:

    /opt/homebrew/bin/python3 -m venv --system-site-packages venv
    venv/bin/pip install exactextract rasterio xarray zarr numcodecs pandas
    venv/bin/python -I generate.py

- expected.json: per case (a raster, a grid, its coordinate system), per resampling (NEAREST, BILINEAR, AVERAGE), the
  cells of the grid row by row from the north (null for NaN)

The rasters: t2m of ../zarr/climate_v3.zarr at its first time (latitudes and longitudes, 11 x 21 cells of 0.25 degree, a
missing value in its north-west corner), and the first band of ../geotiff/lv95.tif (Swiss LV95, 30 x 40 cells of 100 m,
its values decoded by its scale and offset).
"""
import json
import math
import os

import numpy as np
import rasterio
import rasterio.warp
import xarray as xr
from exactextract import exact_extract
from rasterio.transform import from_origin

HERE = os.path.dirname(os.path.abspath(__file__))

# The climate store at its first time, and as a GeoTIFF for exactextract
climate = xr.open_zarr(os.path.join(HERE, "..", "zarr", "climate_v3.zarr"))["t2m"].isel(time=0).load()
climate = climate.rename({"lon": "x", "lat": "y"})
climate_tif = os.path.join(HERE, "climate.tif")
with rasterio.open(climate_tif, "w", driver="GTiff", width=21, height=11, count=1, dtype="float64", crs="EPSG:4326",
                   transform=from_origin(5.625, 48.125, 0.25, 0.25), nodata=float("nan")) as out:
    out.write(climate.values.astype("float64"), 1)

# The first band of lv95.tif, its cells at their centers
lv95_tif = os.path.join(HERE, "..", "geotiff", "lv95.tif")
with rasterio.open(lv95_tif) as src:
    band = src.read(1).astype("float64")
    if src.nodata is not None:
        band[band == src.nodata] = np.nan
    # Its values decoded (scale 0.5, offset 100), as molap-raster reads them
    band = band * src.scales[0] + src.offsets[0]
    t = src.transform
    xs = np.array([t.c + t.a * (c + 0.5) for c in range(src.width)])
    ys = np.array([t.f + t.e * (r + 0.5) for r in range(src.height)])
lv95 = xr.DataArray(band, coords={"y": ys, "x": xs}, dims=("y", "x"))
# Its first band decoded, alone, for exactextract (which reads every band, as stored)
lv95_band = os.path.join(HERE, "lv95-band.tif")
with rasterio.open(lv95_band, "w", driver="GTiff", width=band.shape[1], height=band.shape[0], count=1, dtype="float64",
                   crs="EPSG:2056", transform=t, nodata=float("nan")) as out:
    out.write(band, 1)

SOURCES = {
    "climate": (climate, "EPSG:4326", climate_tif, 0.25, 0.25),
    "lv95": (lv95, "EPSG:2056", lv95_band, 100.0, 100.0),
}

# The grids: west, south, east, north, columns, rows, coordinate system
CASES = {
    # Finer, beyond the raster on every side; no center on a row or column of centers of the raster (where xarray takes
    # the cells on one side of it, with a weight of 0, and resample those on the other)
    "climate to lonlat": ("climate", (5.51, 45.31, 11.11, 48.31, 56, 30, "EPSG:4326")),
    # Cells of 5 km in Swiss LV95
    "climate to lv95": ("climate", (2500000.0, 1080000.0, 2800000.0, 1300000.0, 60, 44, "EPSG:2056")),
    # Finer than the raster, in latitudes and longitudes, beyond it
    "lv95 to lonlat": ("lv95", (7.436, 46.922, 7.494, 46.954, 116, 64, "EPSG:4326")),
    # Coarser: cells of about 400 m
    "lv95 to coarse lonlat": ("lv95", (7.43, 46.92, 7.50, 46.955, 14, 7, "EPSG:4326")),
}


def grid(west, south, east, north, columns, rows):
    dx = (east - west) / columns
    dy = (north - south) / rows
    return np.array([west + (i + 0.5) * dx for i in range(columns)]), np.array([north - (j + 0.5) * dy for j in range(rows)]), dx, dy


def listed(a):
    return [[None if math.isnan(v) else float(v) for v in row] for row in np.asarray(a, dtype=float)]


expected = {}
for case, (source, (west, south, east, north, columns, rows, crs)) in CASES.items():
    data, source_crs, path, step_x, step_y = SOURCES[source]
    cx, cy, dx, dy = grid(west, south, east, north, columns, rows)
    X, Y = np.meshgrid(cx, cy)
    # The centers of the cells in the coordinates of the raster
    if crs != source_crs:
        sx, sy = rasterio.warp.transform(crs, source_crs, X.ravel().tolist(), Y.ravel().tolist())
        sx = np.array(sx).reshape(X.shape)
        sy = np.array(sy).reshape(Y.shape)
    else:
        sx, sy = X, Y
    px = xr.DataArray(sx, dims=("r", "c"))
    py = xr.DataArray(sy, dims=("r", "c"))
    nearest = data.sel(x=px, y=py, method="nearest")
    off = (np.abs(nearest["x"].values - sx) > step_x / 2 + 1e-9) | (np.abs(nearest["y"].values - sy) > step_y / 2 + 1e-9)
    near = np.where(off, np.nan, nearest.values)
    linear = data.interp(x=px, y=py, method="linear").values

    # The outline of each cell in the coordinates of the raster
    features = []
    for j in range(rows):
        for i in range(columns):
            x0, x1 = west + i * dx, west + (i + 1) * dx
            y1, y0 = north - j * dy, north - (j + 1) * dy
            corners = [(x0, y1), (x1, y1), (x1, y0), (x0, y0)]
            if crs != source_crs:
                tx, ty = rasterio.warp.transform(crs, source_crs, [c[0] for c in corners], [c[1] for c in corners])
                corners = list(zip(tx, ty))
            ring = [list(c) for c in corners] + [list(corners[0])]
            features.append({"type": "Feature", "properties": {}, "geometry": {"type": "Polygon", "coordinates": [ring]}})
    statistic = "mean(coverage_weight=area_spherical_m2)" if source_crs == "EPSG:4326" else "mean"
    # A row per feature, in their order
    means = exact_extract(path, features, [statistic], output="pandas")
    average = np.array(means.iloc[:, -1], dtype=float).reshape(rows, columns)
    expected[case] = {"NEAREST": listed(near), "BILINEAR": listed(linear), "AVERAGE": listed(average)}

os.remove(climate_tif)
os.remove(lv95_band)
with open(os.path.join(HERE, "expected.json"), "w") as f:
    json.dump(expected, f)
