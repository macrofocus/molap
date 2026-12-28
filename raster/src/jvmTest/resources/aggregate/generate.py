# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
The fixture of AggregateTest (molap-raster): a grid read at a coarser resolution, its blocks of cells
averaged (and summed, their minimum, maximum and count taken), compared with xarray's coarsen. A virtual environment:

    /opt/homebrew/bin/python3 -m venv venv && venv/bin/pip install zarr xarray numcodecs pandas
    venv/bin/python generate.py

- grid_v2.zarr: an xarray dataset (time, lat, lon) of 37 latitudes from the north (60 to 42) and 53 longitudes from the
  west (-10 to 16), every half degree, so that the order of its arrays is that of the grid (as Raster reads it) and
  blocks of 4 or 5 leave cells over at the south and east edges; value = sin(lat) * 10 + lon / 7 + time, with values
  missing here and there and over a whole block of 4 at rows 8..11, columns 12..15; chunks of 10 x 16
- expected.json: for blocks of 4 and 5 (boundary "pad": the blocks of the edges with the cells there are), at time 1,
  the mean, sum, min, max and count of xarray's coarsen (missing values skipped), as lists row by row, and the
  coordinates of the blocks (the mean of those of their cells)
"""
import json
import os
import shutil

import numpy as np
import xarray as xr

HERE = os.path.dirname(os.path.abspath(__file__))
lat = np.linspace(60.0, 42.0, 37)
lon = np.linspace(-10.0, 16.0, 53)
t, y, x = np.meshgrid(np.arange(2), lat, lon, indexing="ij")
value = np.sin(np.radians(y)) * 10 + x / 7 + t
rng = np.random.default_rng(7)
value[rng.random(value.shape) < 0.08] = np.nan
value[:, 8:12, 12:16] = np.nan
ds = xr.Dataset(
    {"value": (("time", "lat", "lon"), value, {"units": "K"})},
    coords={
        "time": np.arange(2),
        "lat": ("lat", lat, {"units": "degrees_north", "standard_name": "latitude"}),
        "lon": ("lon", lon, {"units": "degrees_east", "standard_name": "longitude"}),
    },
)
store = os.path.join(HERE, "grid_v2.zarr")
if os.path.exists(store):
    shutil.rmtree(store)
ds.to_zarr(store, mode="w", zarr_format=2, consolidated=True, encoding={"value": {"chunks": (1, 10, 16)}})


def listed(a):
    return [[None if np.isnan(v) else float(v) for v in row] for row in np.asarray(a)]


expected = {}
for factor in (4, 5):
    coarse = ds.value.isel(time=1).coarsen(lat=factor, lon=factor, boundary="pad")
    blocks = {name: listed(getattr(coarse, name)()) for name in ("mean", "sum", "min", "max", "count")}
    # The coordinates of the blocks: the mean of those of their cells (xarray pads them with NaN)
    lats = [float(np.mean(lat[i:i + factor])) for i in range(0, len(lat), factor)]
    lons = [float(np.mean(lon[i:i + factor])) for i in range(0, len(lon), factor)]
    expected[str(factor)] = {**blocks, "latitudes": lats, "longitudes": lons}
with open(os.path.join(HERE, "expected.json"), "w") as out:
    json.dump(expected, out, indent=1)
print({k: (len(v["mean"]), len(v["mean"][0])) for k, v in expected.items()})
