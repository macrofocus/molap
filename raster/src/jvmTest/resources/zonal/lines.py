# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
The statistics of rasters along lines that ZonalTest compares with (lines.json), by shapely 2.2 and pyproj 3.8 (and
rasterio to read the rasters):

    venv/bin/python -I lines.py

Each line (WKT, longitudes and latitudes of WGS84) is taken in the coordinates of the grid (its vertices projected, its
segments straight there, as the polygons are), clipped by shapely to each cell; the length of the part in a cell is the
great-circle length of its segments on the sphere of WGS84's semi-major axis (6,378,137 m) on a geographic grid, plain
on a projected one. Over the cells with a value that the line crosses (a part of some length in them): count, the cells;
area, the length of the line over them (m); sum, their values (each cell once); mean and stdev, their values weighted by
the length of the line in each; min and max. Without such cells: count, area and sum 0, the others null.

- europe.tif (48 x 32 cells of 0.25 degree from 4 E, 50 N, its cell at row 3, column 4 without a value)
- ../geotiff/lv95.tif (its first band, decoded: 40 x 30 cells of 100 m near Bern)
"""
import json
import math
import os

import numpy as np
import pyproj
import rasterio
import shapely
from shapely import wkt as shapely_wkt
from shapely.geometry import box

HERE = os.path.dirname(os.path.abspath(__file__))
R = 6378137.0

lines = {
    "diagonal": "LINESTRING (4.3 46.1, 8.9 46.7, 6.1 49.6)",
    "along a row": "LINESTRING (5.1 47.1, 9.9 47.1)",
    "along a column": "LINESTRING (6.6 43.1, 6.6 49.9)",
    "through the cell without value": "LINESTRING (4.6 49.1, 5.9 49.2)",
    "inside a cell": "LINESTRING (7.03 47.03, 7.2 47.2)",
    "back into a cell": "LINESTRING (10.1 45.1, 10.4 45.13, 10.1 45.16)",
    "across the edge": "LINESTRING (14.5 45.5, 17.5 46.5)",
    "multilinestring": "MULTILINESTRING ((4.6 49.1, 5.3 49.8), (13.1 42.3, 15.7 44.9))",
    "outside": "LINESTRING (20 30, 21 31)",
}
swiss = {
    "bern line": "LINESTRING (7.445 46.935, 7.475 46.952, 7.49 46.94)",
    "bern multiline": "MULTILINESTRING ((7.44 46.925, 7.49 46.93), (7.46 46.951, 7.4405 46.9405))",
}


def haversine(x0, y0, x1, y1):
    p0, p1 = math.radians(y0), math.radians(y1)
    dp = p1 - p0
    dl = math.radians(x1 - x0)
    a = math.sin(dp / 2) ** 2 + math.cos(p0) * math.cos(p1) * math.sin(dl / 2) ** 2
    return 2 * R * math.asin(math.sqrt(a))


def length(piece, geographic):
    total = 0.0
    for part in getattr(piece, "geoms", [piece]):
        if part.geom_type != "LineString":
            continue
        xy = list(part.coords)
        for (x0, y0), (x1, y1) in zip(xy, xy[1:]):
            total += haversine(x0, y0, x1, y1) if geographic else math.hypot(x1 - x0, y1 - y0)
    return total


def statistics(path, wkts, geographic, project=None):
    with rasterio.open(path) as ds:
        values = ds.read(1).astype(float)
        if ds.nodata is not None:
            values[values == ds.nodata] = np.nan
        values = values * (ds.scales[0] or 1.0) + (ds.offsets[0] or 0.0)
        t = ds.transform
        height, width = values.shape
    result = {}
    for name, text in wkts.items():
        line = shapely_wkt.loads(text)
        if project is not None:
            line = shapely.transform(line, lambda xy: np.column_stack(project(xy[:, 0], xy[:, 1])))
        cells = []
        minx, miny, maxx, maxy = line.bounds
        for r in range(height):
            north = t.f + r * t.e
            south = north + t.e
            if south > maxy or north < miny:
                continue
            for c in range(width):
                west = t.c + c * t.a
                east = west + t.a
                if east < minx or west > maxx:
                    continue
                piece = line.intersection(box(west, south, east, north))
                if piece.is_empty:
                    continue
                L = length(piece, geographic)
                if L > 0:
                    cells.append((values[r, c], L))
        valued = [(v, L) for v, L in cells if not math.isnan(v)]
        if valued:
            weights = sum(L for _, L in valued)
            mean = sum(v * L for v, L in valued) / weights
            stdev = math.sqrt(sum(L * (v - mean) ** 2 for v, L in valued) / weights)
            result[name] = {"count": float(len(valued)), "area": weights, "sum": sum(v for v, _ in valued), "mean": mean,
                            "stdev": stdev, "min": min(v for v, _ in valued), "max": max(v for v, _ in valued),
                            "crossed": len(cells)}
        else:
            result[name] = {"count": 0.0, "area": 0.0, "sum": 0.0, "mean": None, "stdev": None, "min": None, "max": None,
                            "crossed": len(cells)}
    return result


to_lv95 = pyproj.Transformer.from_crs("EPSG:4326", "EPSG:2056", always_xy=True).transform
expected = {
    "europe.tif": {"lines": lines, "statistics": statistics(os.path.join(HERE, "europe.tif"), lines, True)},
    "lv95.tif": {"lines": swiss, "statistics": statistics(os.path.join(HERE, "..", "geotiff", "lv95.tif"), swiss, False, to_lv95)},
}
with open(os.path.join(HERE, "lines.json"), "w") as out:
    json.dump(expected, out, indent=1, sort_keys=True)
for file, entry in expected.items():
    for name, s in entry["statistics"].items():
        print(file, name, s["crossed"], s["count"], round(s["area"], 1), s["mean"])
