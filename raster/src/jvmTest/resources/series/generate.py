# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
The fixtures of SeriesTest (molap-raster): series of places
from a raster, over its time dimension. A virtual environment with the system's site packages for GDAL:

    /opt/homebrew/bin/python3 -m venv --system-site-packages venv && venv/bin/pip install exactextract zarr xarray numcodecs pandas scipy
    venv/bin/python generate.py

- cantons.geojson: the 26 Swiss cantons of Natural Earth (public domain), admin-1 at 1:10m, read by ranges:
      ogr2ogr -f GeoJSON cantons.geojson /vsizip/vsicurl/https://naciscdn.org/naturalearth/10m/cultural/ne_10m_admin_1_states_provinces.zip/ne_10m_admin_1_states_provinces.shp
          -where "adm0_a3='CHE'" -select "name,name_de,iso_3166_2" -lco COORDINATE_PRECISION=5
- series_v2.zarr: an xarray dataset (time, lat, lon) of 48 hours from 2024-01-01 over Switzerland, 0.25 degree, latitudes
  from the north (48 to 45.5), longitudes 5.75 to 10.75; t2m (degC, cell_methods "time: point"), one value missing;
  tp (mm, cell_methods "time: sum"); chunks of 24 hours, so that the series cross chunks
- expected.json: the cantons as WKT; for each canton and hour, exactextract's mean of t2m (its coverage fractions times the spherical areas
  of the cells as weights) and sum of tp (coverage fractions); for four cities and each hour, t2m at the nearest cell
  (xarray's sel(method="nearest")) and interpolated (interp, bilinear)
- routes.geojson, routes.json: two routes and their series along them, written by lines.py (shapely) from series_v2.zarr
"""
import json
import os
import shutil

import numpy as np
import pandas as pd
import xarray as xr
from osgeo import gdal, ogr, osr
from exactextract import exact_extract

gdal.UseExceptions()
HERE = os.path.dirname(os.path.abspath(__file__))

times = pd.date_range("2024-01-01", periods=48, freq="h")
lat = np.linspace(48.0, 45.5, 11)
lon = np.linspace(5.75, 10.75, 21)
t, y, x = np.meshgrid(np.arange(len(times)), np.arange(len(lat)), np.arange(len(lon)), indexing="ij")
temperature = 2.0 + 3.0 * np.sin(2 * np.pi * (t % 24) / 24) - 0.4 * y + 0.15 * x + 0.01 * t
temperature[5, 3, 4] = np.nan
precipitation = (0.1 * ((t * 7 + y * 3 + x) % 5)).astype("float64")
ds = xr.Dataset(
    {
        "t2m": (("time", "lat", "lon"), temperature,
                {"units": "degC", "long_name": "2 metre temperature", "standard_name": "air_temperature", "cell_methods": "time: point"}),
        "tp": (("time", "lat", "lon"), precipitation,
               {"units": "mm", "long_name": "Total precipitation", "cell_methods": "time: sum"}),
    },
    coords={
        "time": times,
        "lat": ("lat", lat, {"units": "degrees_north", "standard_name": "latitude"}),
        "lon": ("lon", lon, {"units": "degrees_east", "standard_name": "longitude"}),
    },
    attrs={"title": "Synthetic hourly weather of Switzerland", "Conventions": "CF-1.8"},
)
store = os.path.join(HERE, "series_v2.zarr")
if os.path.exists(store):
    shutil.rmtree(store)
ds.to_zarr(store, mode="w", zarr_format=2, consolidated=True, encoding={
    "t2m": {"chunks": (24, 6, 8)},
    "tp": {"chunks": (24, 11, 21)},
    "time": {"units": "hours since 2024-01-01 00:00:00", "calendar": "proleptic_gregorian", "dtype": "int64"},
})


def geotiff(values):
    """A band per hour, on the cells of the store (edges half a cell beyond the centers), NaN as NoData."""
    mem = gdal.GetDriverByName("MEM").Create("", len(lon), len(lat), values.shape[0], gdal.GDT_Float64)
    wgs84 = osr.SpatialReference()
    wgs84.ImportFromEPSG(4326)
    mem.SetProjection(wgs84.ExportToWkt())
    mem.SetGeoTransform([lon[0] - 0.125, 0.25, 0, lat[0] + 0.125, 0, -0.25])
    for b in range(values.shape[0]):
        band = mem.GetRasterBand(b + 1)
        band.SetNoDataValue(-9999)
        band.WriteArray(np.where(np.isnan(values[b]), -9999, values[b]))
    return mem


with open(os.path.join(HERE, "cantons.geojson")) as f:
    cantons = json.load(f)
features = [{"type": "Feature", "properties": {"name": c["properties"]["name"]}, "geometry": c["geometry"]} for c in cantons["features"]]


def per_hour(values, op):
    raster = geotiff(values)
    result = {feature["properties"]["name"]: [] for feature in features}
    for b in range(values.shape[0]):
        band = gdal.Translate("/vsimem/band.tif", raster, bandList=[b + 1])
        for f in exact_extract(band, features, [op], include_cols=["name"], output="geojson"):
            v = f["properties"]["value"]
            result[f["properties"]["name"]].append(None if v is None or np.isnan(v) else float(v))
        gdal.Unlink("/vsimem/band.tif")
    return result


cities = {"Zurich": (8.54, 47.37), "Bern": (7.45, 46.95), "Geneva": (6.14, 46.2), "Lugano": (8.95, 46.0)}
points = {}
for name, (x0, y0) in cities.items():
    nearest = ds.t2m.sel(lon=x0, lat=y0, method="nearest").values
    bilinear = ds.t2m.interp(lon=x0, lat=y0).values
    points[name] = {"longitude": x0, "latitude": y0,
                    "nearest": [None if np.isnan(v) else float(v) for v in nearest],
                    "bilinear": [None if np.isnan(v) else float(v) for v in bilinear]}

expected = {
    "cantons": {c["properties"]["name"]: ogr.CreateGeometryFromJson(json.dumps(c["geometry"])).ExportToWkt() for c in cantons["features"]},
    "t2m mean": per_hour(temperature, "value=mean(coverage_weight=area_spherical_m2)"),
    "tp sum": per_hour(precipitation, "value=sum"),
    "points": points,
}
with open(os.path.join(HERE, "expected.json"), "w") as out:
    json.dump(expected, out, indent=1, sort_keys=True)
print({k: (len(v) if isinstance(v, dict) else v) for k, v in expected.items()})
