# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
The GeoTIFF files read by GeoTiffDatasetTest and RasterTest, written by GDAL (3.13, its Python bindings and numpy), and
expected.json, what GDAL and PROJ say of them (the longitudes and latitudes of some cells):

    /opt/homebrew/bin/python3 generate.py

- lv95.tif: Swiss LV95 (EPSG:2056), 40 x 30 cells of 100 m from 2600000 E, 1200000 N (the top left corner), tiles of
  16, DEFLATE; two Float32 bands: "elevation" (m, scale 0.5, offset 100: value 1000 + 40 row + column stored) and
  "slope" (degrees: 2000 + 40 row + column), NoData -9999 at row 0, column 0 of both
- wgs84_cog.tif: a Cloud Optimized GeoTIFF of the world (EPSG:4326), 360 x 180 cells of 1 degree from 180 W, 90 N,
  UInt16 (360 row + column), tiles of 64, DEFLATE, overviews (nearest)
- scaled_cog.tif: a Cloud Optimized GeoTIFF (EPSG:4326) of 256 x 128 cells of 0.1 degree from 0 E, 60 N, UInt16
  (1000 + 10 row + column stored) with a scale of 0.0001, an offset of 0.5, the unit "1" and the description
  "reflectance" (GDAL writes them in the metadata of the full image only), tiles of 64, overviews (nearest)
- masked_cog.tif: a Cloud Optimized GeoTIFF (EPSG:4326) of 256 x 128 cells of 0.1 degree from 0 E, 60 N, UInt16
  (1000 + 10 row + column stored everywhere) with an internal mask (GDAL's, of 1 bit, an image of the file, and one
  for each overview, as gdal_translate -mask and rio cogeo --add-mask write): a disc and a block masked (0, no value),
  tiles of 64, overviews (nearest); expected.json has the cells rasterio masks (read(masked=True), the runs of each
  row) in the full image and in each overview, and some values of the first overview
- point_utm.tif: UTM 32N (EPSG:32632), PixelIsPoint (AREA_OR_POINT=Point): 10 x 8 Int16 cells of 1000 m, the first
  centered on 500000 E, 5200000 N (value 10 row + column)
- alpha.tif: EPSG:4326, a Byte band and its alpha (ExtraSamples unassociated alpha): value 10 row + column, alpha 0 at
  row 0, column 0 (no value there), 255 elsewhere
- rotated.tif: EPSG:2056, a geotransform with rotation (a grid that is not rectilinear: not a raster here)
- rgb.tif: a picture (photometric RGB), refused
- palette.tif: classes with a color table, refused
"""
import json
import os

import numpy as np
from osgeo import gdal, osr

gdal.UseExceptions()
HERE = os.path.dirname(os.path.abspath(__file__))


def path(name):
    p = os.path.join(HERE, name)
    if os.path.exists(p):
        os.remove(p)
    return p


def srs(epsg):
    s = osr.SpatialReference()
    s.ImportFromEPSG(epsg)
    return s


def grid(rows, columns, f):
    r, c = np.mgrid[0:rows, 0:columns]
    return f(r, c)


expected = {}

# lv95.tif
ds = gdal.GetDriverByName("GTiff").Create(path("lv95.tif"), 40, 30, 2, gdal.GDT_Float32,
                                          ["TILED=YES", "BLOCKXSIZE=16", "BLOCKYSIZE=16", "COMPRESS=DEFLATE"])
ds.SetProjection(srs(2056).ExportToWkt())
ds.SetGeoTransform([2600000, 100, 0, 1200000, 0, -100])
for b, (name, unit, base) in enumerate([("elevation", "m", 1000), ("slope", "degrees", 2000)]):
    band = ds.GetRasterBand(b + 1)
    band.SetDescription(name)
    band.SetUnitType(unit)
    band.SetNoDataValue(-9999)
    values = grid(30, 40, lambda r, c: base + 40 * r + c).astype(np.float32)
    values[0, 0] = -9999
    band.WriteArray(values)
ds.GetRasterBand(1).SetScale(0.5)
ds.GetRasterBand(1).SetOffset(100)
ds = None
a, b = srs(2056), srs(4326)
a.SetAxisMappingStrategy(osr.OAMS_TRADITIONAL_GIS_ORDER)
b.SetAxisMappingStrategy(osr.OAMS_TRADITIONAL_GIS_ORDER)
to_wgs84 = osr.CoordinateTransformation(a, b)
cells = {}
for row, column in [(0, 0), (29, 39), (15, 20)]:
    x = 2600000 + 100 * (column + 0.5)
    y = 1200000 - 100 * (row + 0.5)
    lon, lat, _ = to_wgs84.TransformPoint(x, y)
    cells[f"{row},{column}"] = [lon, lat]
expected["lv95.tif"] = {"cells": cells}

# wgs84_cog.tif
memory = gdal.GetDriverByName("MEM").Create("", 360, 180, 1, gdal.GDT_UInt16)
memory.SetProjection(srs(4326).ExportToWkt())
memory.SetGeoTransform([-180, 1, 0, 90, 0, -1])
memory.GetRasterBand(1).WriteArray(grid(180, 360, lambda r, c: 360 * r + c).astype(np.uint16))
gdal.GetDriverByName("COG").CreateCopy(path("wgs84_cog.tif"), memory,
                                       options=["BLOCKSIZE=64", "COMPRESS=DEFLATE", "OVERVIEWS=AUTO", "OVERVIEW_RESAMPLING=NEAREST"])
info = gdal.Info(os.path.join(HERE, "wgs84_cog.tif"), format="json")
expected["wgs84_cog.tif"] = {"overviews": [o["size"] for o in info["bands"][0].get("overviews", [])]}
# the values of the first overview, as GDAL reads them (its nearest cells)
cog = gdal.Open(os.path.join(HERE, "wgs84_cog.tif"))
overview = cog.GetRasterBand(1).GetOverview(0).ReadAsArray()
cog = None
expected["wgs84_cog.tif"]["overview0"] = [int(overview[0, 0]), int(overview[45, 90]), int(overview[-1, -1])]

# scaled_cog.tif: the scale, offset, unit and description of the band, which the overviews take from the full image
memory = gdal.GetDriverByName("MEM").Create("", 256, 128, 1, gdal.GDT_UInt16)
memory.SetProjection(srs(4326).ExportToWkt())
memory.SetGeoTransform([0, 0.1, 0, 60, 0, -0.1])
band = memory.GetRasterBand(1)
band.WriteArray(grid(128, 256, lambda r, c: 1000 + 10 * r + c).astype(np.uint16))
band.SetScale(0.0001)
band.SetOffset(0.5)
band.SetUnitType("1")
band.SetDescription("reflectance")
gdal.GetDriverByName("COG").CreateCopy(path("scaled_cog.tif"), memory,
                                       options=["BLOCKSIZE=64", "COMPRESS=DEFLATE", "OVERVIEWS=AUTO", "OVERVIEW_RESAMPLING=NEAREST"])
cog = gdal.Open(os.path.join(HERE, "scaled_cog.tif"))
band = cog.GetRasterBand(1)
overview = band.GetOverview(0)
# the values of the first overview as GDAL decodes them: the scale and offset of the band
values = overview.ReadAsArray() * band.GetScale() + band.GetOffset()
expected["scaled_cog.tif"] = {
    "overviews": [[band.GetOverview(k).XSize, band.GetOverview(k).YSize] for k in range(band.GetOverviewCount())],
    "overview0": {f"{r},{c}": float(values[r, c]) for r, c in [(0, 0), (10, 20), (63, 127)]},
    "scale": band.GetScale(), "offset": band.GetOffset(), "unit": band.GetUnitType(),
}
cog = None
# masked_cog.tif: the cells masked as rasterio reads them, in the full image and its overviews
memory = gdal.GetDriverByName("MEM").Create("", 256, 128, 1, gdal.GDT_UInt16)
memory.SetProjection(srs(4326).ExportToWkt())
memory.SetGeoTransform([0, 0.1, 0, 60, 0, -0.1])
memory.GetRasterBand(1).WriteArray(grid(128, 256, lambda r, c: 1000 + 10 * r + c).astype(np.uint16))
memory.CreateMaskBand(gdal.GMF_PER_DATASET)
mask = np.full((128, 256), 255, dtype=np.uint8)
mask[grid(128, 256, lambda r, c: (r - 61) ** 2 + (c - 101) ** 2 < 37 ** 2)] = 0
mask[100:128, 190:256] = 0
memory.GetRasterBand(1).GetMaskBand().WriteArray(mask)
gdal.GetDriverByName("COG").CreateCopy(path("masked_cog.tif"), memory,
                                       options=["BLOCKSIZE=64", "COMPRESS=DEFLATE", "OVERVIEWS=AUTO", "OVERVIEW_RESAMPLING=NEAREST"])
import rasterio


def masked_runs(masked):
    """The masked cells of each row as [start, end) runs."""
    runs = []
    for row in masked:
        edges = np.flatnonzero(np.diff(np.concatenate([[0], row.astype(np.int8), [0]])))
        runs.append([[int(a), int(b)] for a, b in zip(edges[::2], edges[1::2])])
    return runs


levels = []
with rasterio.open(os.path.join(HERE, "masked_cog.tif")) as full:
    values = full.read(1, masked=True)
    levels.append({"size": [full.width, full.height], "masked": masked_runs(np.ma.getmaskarray(values))})
    count = len(full.overviews(1))
for k in range(count):
    with rasterio.open(os.path.join(HERE, "masked_cog.tif"), overview_level=k) as overview:
        values = overview.read(1, masked=True)
        level = {"size": [overview.width, overview.height], "masked": masked_runs(np.ma.getmaskarray(values))}
        if k == 0:
            level["values"] = {f"{r},{c}": float(values[r, c]) for r, c in [(0, 0), (20, 30), (63, 127)] if not values.mask[r, c]}
        levels.append(level)
expected["masked_cog.tif"] = {"levels": levels}

# point_utm.tif
ds = gdal.GetDriverByName("GTiff").Create(path("point_utm.tif"), 10, 8, 1, gdal.GDT_Int16)
ds.SetProjection(srs(32632).ExportToWkt())
# the geotransform of the corner of the first cell: its center at 500000, 5200000
ds.SetGeoTransform([499500, 1000, 0, 5200500, 0, -1000])
ds.SetMetadataItem("AREA_OR_POINT", "Point")
ds.GetRasterBand(1).WriteArray(grid(8, 10, lambda r, c: 10 * r + c).astype(np.int16))
ds = None
a = srs(32632)
a.SetAxisMappingStrategy(osr.OAMS_TRADITIONAL_GIS_ORDER)
lon, lat, _ = osr.CoordinateTransformation(a, b).TransformPoint(500000, 5200000)
expected["point_utm.tif"] = {"cells": {"0,0": [lon, lat]}, "geotransform": list(gdal.Open(os.path.join(HERE, "point_utm.tif")).GetGeoTransform())}

# alpha.tif
ds = gdal.GetDriverByName("GTiff").Create(path("alpha.tif"), 6, 4, 2, gdal.GDT_Byte, ["ALPHA=YES"])
ds.SetProjection(srs(4326).ExportToWkt())
ds.SetGeoTransform([5, 0.5, 0, 48, 0, -0.5])
ds.GetRasterBand(1).WriteArray(grid(4, 6, lambda r, c: 10 * r + c).astype(np.uint8))
alpha = np.full((4, 6), 255, dtype=np.uint8)
alpha[0, 0] = 0
ds.GetRasterBand(2).WriteArray(alpha)
ds = None

# rotated.tif
ds = gdal.GetDriverByName("GTiff").Create(path("rotated.tif"), 5, 5, 1, gdal.GDT_Float32)
ds.SetProjection(srs(2056).ExportToWkt())
ds.SetGeoTransform([2600000, 100, 20, 1200000, 20, -100])
ds.GetRasterBand(1).WriteArray(grid(5, 5, lambda r, c: 5 * r + c).astype(np.float32))
ds = None

# rgb.tif
ds = gdal.GetDriverByName("GTiff").Create(path("rgb.tif"), 4, 4, 3, gdal.GDT_Byte, ["PHOTOMETRIC=RGB"])
ds.SetProjection(srs(4326).ExportToWkt())
ds.SetGeoTransform([5, 1, 0, 48, 0, -1])
for b in range(3):
    ds.GetRasterBand(b + 1).WriteArray(np.full((4, 4), 50 * b, dtype=np.uint8))
ds = None

# palette.tif
ds = gdal.GetDriverByName("GTiff").Create(path("palette.tif"), 4, 4, 1, gdal.GDT_Byte)
ds.SetProjection(srs(4326).ExportToWkt())
ds.SetGeoTransform([5, 1, 0, 48, 0, -1])
table = gdal.ColorTable()
table.SetColorEntry(0, (0, 0, 255, 255))
table.SetColorEntry(1, (0, 255, 0, 255))
ds.GetRasterBand(1).SetRasterColorTable(table)
ds.GetRasterBand(1).WriteArray(np.array([[0, 1, 0, 1]] * 4, dtype=np.uint8))
ds = None

with open(os.path.join(HERE, "expected.json"), "w") as out:
    json.dump(expected, out, indent=1, sort_keys=True)
print(json.dumps(expected, indent=1, sort_keys=True))
for name in sorted(os.listdir(HERE)):
    if name.endswith(".tif"):
        print(name, os.path.getsize(os.path.join(HERE, name)), "bytes")
