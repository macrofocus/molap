# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
The statistics of rasters within polygons that ZonalTest compares with, computed by exactextract (0.3, with GDAL's
bindings; a virtual environment with the system's site packages for GDAL):

    /opt/homebrew/bin/python3 -m venv --system-site-packages ee && ee/bin/pip install exactextract
    ee/bin/python generate.py

- europe.tif: a geographic raster (EPSG:4326) of 48 x 32 cells of 0.25 degree from 4 E, 50 N (the top left corner),
  Float64, value 7 + 0.5 row + 0.25 column + (row * column % 5), NoData -9999 at row 3, column 4
- expected.json: for each polygon (WKT, longitudes and latitudes of WGS84), the statistics of exactextract over
  europe.tif (its coverage fractions as weights, and the spherical areas of the cells times them), and over
  ../geotiff/lv95.tif (its first band: the polygon's vertices projected to LV95 by PROJ, as ZonalTest projects them with
  molap's coordinate systems; planar areas)
"""
import json
import os

import numpy as np
from osgeo import gdal, ogr, osr
from exactextract import exact_extract

gdal.UseExceptions()
HERE = os.path.dirname(os.path.abspath(__file__))

# europe.tif
path = os.path.join(HERE, "europe.tif")
if os.path.exists(path):
    os.remove(path)
ds = gdal.GetDriverByName("GTiff").Create(path, 48, 32, 1, gdal.GDT_Float64, ["TILED=YES", "BLOCKXSIZE=16", "BLOCKYSIZE=16", "COMPRESS=DEFLATE"])
wgs84 = osr.SpatialReference()
wgs84.ImportFromEPSG(4326)
ds.SetProjection(wgs84.ExportToWkt())
ds.SetGeoTransform([4, 0.25, 0, 50, 0, -0.25])
r, c = np.mgrid[0:32, 0:48]
values = 7 + 0.5 * r + 0.25 * c + (r * c % 5)
values[3, 4] = -9999
band = ds.GetRasterBand(1)
band.SetNoDataValue(-9999)
band.WriteArray(values)
ds = None

# The polygons, in longitudes and latitudes: a square on the edges of cells, a triangle, a polygon with a hole, a
# multipolygon, one inside a single cell, one across the edge of the raster, a concave one
polygons = {
    "square on edges": "POLYGON ((5 48, 6 48, 6 49, 5 49, 5 48))",
    "triangle": "POLYGON ((4.3 46.1, 8.9 46.7, 6.1 49.6, 4.3 46.1))",
    "hole": "POLYGON ((5.05 46.05, 9.95 46.05, 9.95 49.45, 5.05 49.45, 5.05 46.05), (6.11 47.13, 8.07 47.13, 8.07 48.77, 6.11 48.77, 6.11 47.13))",
    "multipolygon": "MULTIPOLYGON (((4.6 49.1, 5.3 49.1, 5.3 49.8, 4.6 49.8, 4.6 49.1)), ((13.1 42.3, 15.7 42.3, 15.7 44.9, 13.1 42.3)))",
    "inside a cell": "POLYGON ((7.03 47.03, 7.21 47.03, 7.12 47.2, 7.03 47.03))",
    "across the edge": "POLYGON ((14.5 45.5, 17.5 45.5, 17.5 47.5, 14.5 47.5, 14.5 45.5))",
    "concave": "POLYGON ((8 44, 12 44, 12 48, 10.1 45.3, 8 48, 8 44))",
}
# Near Bern, over lv95.tif (2600000..2604000 E, 1197000..1200000 N): a polygon of the cells of the middle, a triangle
swiss = {
    "bern square": "POLYGON ((7.445 46.935, 7.475 46.935, 7.475 46.955, 7.445 46.955, 7.445 46.935))",
    "bern triangle": "POLYGON ((7.44 46.925, 7.49 46.93, 7.46 46.951, 7.44 46.925))",
}


def features(wkts, transform=None):
    out = []
    for name, wkt in wkts.items():
        g = ogr.CreateGeometryFromWkt(wkt)
        if transform is not None:
            g.Transform(transform)
        out.append({"type": "Feature", "properties": {"name": name}, "geometry": json.loads(g.ExportToJson())})
    return out


OPS = ["count=count", "sum=sum", "min=min", "max=max", "mean=mean(coverage_weight=area_spherical_m2)",
       "stdev=stdev(coverage_weight=area_spherical_m2)", "area=count(coverage_weight=area_spherical_m2)"]
NAMES = ["count", "sum", "min", "max", "mean", "stdev", "area"]


def stats(raster, feats, ops):
    result = {}
    for f in exact_extract(raster, feats, ops, include_cols=["name"], output="geojson"):
        p = f["properties"]
        result[p["name"]] = {n: (None if p[n] is None or (isinstance(p[n], float) and np.isnan(p[n])) else float(p[n])) for n in NAMES}
    return result


expected = {"europe.tif": {"polygons": polygons, "statistics": stats(path, features(polygons), OPS)}}

lv95 = os.path.join(HERE, "..", "geotiff", "lv95.tif")
a = osr.SpatialReference()
a.ImportFromEPSG(4326)
a.SetAxisMappingStrategy(osr.OAMS_TRADITIONAL_GIS_ORDER)
b = osr.SpatialReference()
b.ImportFromEPSG(2056)
b.SetAxisMappingStrategy(osr.OAMS_TRADITIONAL_GIS_ORDER)
projected_ops = ["count=count", "sum=sum", "min=min", "max=max", "mean=mean", "stdev=stdev", "area=count(coverage_weight=area_cartesian)"]
# The first band of lv95.tif, its scale and offset applied (exactextract applies them as GDAL reads the band)
expected["lv95.tif"] = {"polygons": swiss, "statistics": stats(gdal.Translate("/vsimem/elevation.tif", lv95, bandList=[1], unscale=True, outputType=gdal.GDT_Float64),
                                                              features(swiss, osr.CoordinateTransformation(a, b)), projected_ops)}

with open(os.path.join(HERE, "expected.json"), "w") as out:
    json.dump(expected, out, indent=1, sort_keys=True)
print(json.dumps(expected, indent=1, sort_keys=True))
