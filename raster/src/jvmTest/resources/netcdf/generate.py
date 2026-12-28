# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
The NetCDF files NetcdfDatasetTest reads, written by xarray (2026.x, netCDF4 1.7 on libnetcdf 4.10), and what xarray
decodes of them (expected.json):

    /opt/homebrew/bin/python3 -m venv --system-site-packages venv
    venv/bin/pip install xarray zarr numcodecs netCDF4 rasterio pandas
    venv/bin/python -I generate.py

- climate_nc4.nc: ../zarr/climate_v3.zarr as NetCDF 4 (HDF5): t2m as int16 with scale_factor 0.01, add_offset 10 and a
  _FillValue (one missing value), deflated in chunks of (2, 6, 8); tp as float32; times in hours since 2024-01-01
- climate_nc3.nc: the same as NetCDF 3 classic (no compression, no chunks)
- groups.nc: NetCDF 4, a variable at the root and the climate store in the group "era5"
- texts.nc / texts_nc3.nc: the names of stations as texts (NetCDF 4 strings) and as characters (NetCDF 3)
- lv95.nc: a projected grid (10 x 12 cells of 1 km of Swiss LV95, x and y projection coordinates) whose grid_mapping
  variable holds the crs_wkt of EPSG:2056
- noleap.nc: daily times of a "noleap" calendar (days since 2000-01-01) over 2000-02-27 .. 2000-03-02
- unsigned.nc: a NetCDF 4 ushort (u2) with a _FillValue of 65535 and a scale_factor of 0.01
- unsigned_nc3.nc: a NetCDF 3 byte marked _Unsigned = "true" (values 128 to 255 stored as negative bytes) with a
  _FillValue of -1 (255 unsigned)
"""
import json
import math
import os

import numpy as np
import pandas as pd
import xarray as xr
from rasterio.crs import CRS

HERE = os.path.dirname(os.path.abspath(__file__))


def path(name):
    p = os.path.join(HERE, name)
    if os.path.exists(p):
        os.remove(p)
    return p


def numbers(a):
    return [None if (isinstance(v, float) and math.isnan(v)) else float(v) for v in np.asarray(a, dtype=float).ravel()]


expected = {}
climate = xr.open_zarr(os.path.join(HERE, "..", "zarr", "climate_v3.zarr")).load()
encoding = {
    "t2m": {"dtype": "int16", "scale_factor": 0.01, "add_offset": 10.0, "_FillValue": -32768},
    "tp": {"dtype": "float32"},
    "time": {"units": "hours since 2024-01-01 00:00:00", "calendar": "proleptic_gregorian", "dtype": "int64"},
}
nc4 = {k: dict(v) for k, v in encoding.items()}
nc4["t2m"].update({"zlib": True, "complevel": 4, "chunksizes": (2, 6, 8)})
nc4["tp"].update({"zlib": True, "chunksizes": (3, 11, 21)})
climate.to_netcdf(path("climate_nc4.nc"), format="NETCDF4", encoding=nc4)
nc3 = {k: dict(v) for k, v in encoding.items()}
nc3["time"]["dtype"] = "int32"
climate.to_netcdf(path("climate_nc3.nc"), format="NETCDF3_CLASSIC", encoding=nc3)
for name in ["climate_nc4.nc", "climate_nc3.nc"]:
    ds = xr.open_dataset(os.path.join(HERE, name))
    expected[name] = {
        "t2m": numbers(ds["t2m"].values), "tp": numbers(ds["tp"].values),
        "time": [str(t)[:19] for t in pd.to_datetime(ds["time"].values)],
        "lat": numbers(ds["lat"].values), "lon": numbers(ds["lon"].values),
    }

# Groups
root = xr.Dataset({"station_count": ((), np.int32(3))}, attrs={"title": "Groups"})
root.to_netcdf(path("groups.nc"), format="NETCDF4")
climate.to_netcdf(os.path.join(HERE, "groups.nc"), mode="a", group="era5", format="NETCDF4", encoding=encoding)

# Texts
names = ["Zürich", "Genève", "Lugano"]
stations = xr.Dataset({"name": (("station",), np.array(names, dtype=object)), "elevation": (("station",), np.array([408.0, 375.0, 273.0]))})
stations.to_netcdf(path("texts.nc"), format="NETCDF4")
ascii_names = ["Zurich", "Geneva", "Lugano"]
stations3 = xr.Dataset({"name": (("station",), np.array(ascii_names, dtype="S")), "elevation": (("station",), np.array([408.0, 375.0, 273.0]))})
stations3.to_netcdf(path("texts_nc3.nc"), format="NETCDF3_CLASSIC")
expected["texts.nc"] = {"name": names}
expected["texts_nc3.nc"] = {"name": ascii_names}

# A projected grid
x = 2_600_000.0 + 1000.0 * (np.arange(12) + 0.5)
y = 1_200_000.0 - 1000.0 * (np.arange(10) + 0.5)
value = (np.arange(10)[:, None] * 100 + np.arange(12)[None, :]).astype("float32")
lv95 = xr.Dataset(
    {"value": (("y", "x"), value, {"grid_mapping": "crs", "units": "m"}),
     "crs": ((), np.int32(0), {"crs_wkt": CRS.from_epsg(2056).to_wkt(), "grid_mapping_name": "oblique_mercator"})},
    coords={"x": ("x", x, {"standard_name": "projection_x_coordinate", "units": "m"}),
            "y": ("y", y, {"standard_name": "projection_y_coordinate", "units": "m"})},
)
lv95.to_netcdf(path("lv95.nc"), format="NETCDF4")
expected["lv95.nc"] = {"value": numbers(value)}

# A calendar without leap days
noleap = xr.Dataset({"v": (("time",), np.arange(5.0))}, coords={"time": ("time", np.arange(57, 62), {"units": "days since 2000-01-01", "calendar": "noleap"})})
noleap.to_netcdf(path("noleap.nc"), format="NETCDF4")
times = xr.open_dataset(os.path.join(HERE, "noleap.nc"), use_cftime=True)["time"].values
expected["noleap.nc"] = {"time": [t.strftime("%Y-%m-%dT%H:%M:%S") for t in times]}

# Unsigned integers, as xarray decodes them
import netCDF4

with netCDF4.Dataset(path("unsigned.nc"), "w", format="NETCDF4") as nc:
    nc.createDimension("x", 6)
    v = nc.createVariable("u", "u2", ("x",), fill_value=np.uint16(65535))
    v.set_auto_maskandscale(False)
    v.scale_factor = 0.01
    v[:] = np.array([0, 1, 100, 65534, 65535, 40000], dtype=np.uint16)
expected["unsigned.nc"] = {"u": numbers(xr.open_dataset(os.path.join(HERE, "unsigned.nc"))["u"].values)}
with netCDF4.Dataset(path("unsigned_nc3.nc"), "w", format="NETCDF3_CLASSIC") as nc:
    nc.createDimension("x", 6)
    v = nc.createVariable("b", "i1", ("x",), fill_value=np.int8(-1))
    v.set_auto_maskandscale(False)
    v._Unsigned = "true"
    # 0, 1, 127, 128, 255 (the fill value), 200
    v[:] = np.array([0, 1, 127, -128, -1, -56], dtype=np.int8)
expected["unsigned_nc3.nc"] = {"b": numbers(xr.open_dataset(os.path.join(HERE, "unsigned_nc3.nc"))["b"].values)}

with open(os.path.join(HERE, "expected.json"), "w") as f:
    json.dump(expected, f, ensure_ascii=False)
