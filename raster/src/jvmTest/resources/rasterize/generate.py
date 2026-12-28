# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
What RasterizeTest compares rasterize with: random points, lines and polygons rasterized by datashader (0.19, the
points) and by rasterio (1.5, GDAL 3.13: rasterio.features.rasterize, one geometry at a time, so that each puts its
value once into a cell, then the count, sum, mean, minimum and maximum of the values per cell), the shares of the cells
the polygons cover by exactextract (0.3, coverage), on a grid of longitudes and latitudes and on a grid of kilometres
in Swiss LV95 (the vertices projected by PROJ through rasterio). A virtual environment with the system's GDAL:

    /opt/homebrew/bin/python3 -m venv --system-site-packages venv
    venv/bin/pip install exactextract rasterio datashader pandas
    venv/bin/python -I generate.py

- geometries.json: the geometries (GeoJSON, longitudes and latitudes of WGS84) and their values, and the grids
- expected.json: per grid, per kind of geometry and per way (points; lines, touched; polygons by centers, touched,
  coverage), per statistic, the cells row by row from the north (null for NaN)
"""
import json
import math
import os

import datashader as ds
import numpy as np
import pandas as pd
import rasterio
import rasterio.features
import rasterio.warp
from rasterio.transform import from_bounds
from exactextract import exact_extract

HERE = os.path.dirname(os.path.abspath(__file__))
rng = np.random.default_rng(20261123)

# The grids: 48 x 28 cells of 0.125 degree from 5 E, 45 N; 40 x 30 cells of 1 km of LV95 around Bern
GRIDS = {
    "lonlat": {"crs": "EPSG:4326", "west": 5.0, "south": 45.0, "east": 11.0, "north": 48.5, "columns": 48, "rows": 28},
    "lv95": {"crs": "EPSG:2056", "west": 2580000.0, "south": 1180000.0, "east": 2620000.0, "north": 1210000.0, "columns": 40, "rows": 30},
}
# Where the geometries are drawn from (longitudes and latitudes), a little beyond each grid
AREAS = {"lonlat": (4.5, 44.6, 11.5, 48.9), "lv95": (7.1, 46.7, 7.8, 47.2)}


def star(cx, cy, radius, k):
    """A star-shaped ring of k vertices around (cx, cy), counterclockwise, closed."""
    angles = np.sort(rng.uniform(0, 2 * math.pi, k))
    radii = radius * rng.uniform(0.4, 1.0, k)
    ring = [(cx + r * math.cos(a), cy + r * math.sin(a)) for a, r in zip(angles, radii)]
    return ring + [ring[0]]


def geometries(area):
    west, south, east, north = area
    w = east - west
    h = north - south
    points = [{"type": "Point", "coordinates": [rng.uniform(west, east), rng.uniform(south, north)]} for _ in range(600)]
    lines = []
    for _ in range(40):
        n = int(rng.integers(2, 6))
        x, y = rng.uniform(west, east), rng.uniform(south, north)
        coords = [(x, y)]
        for _ in range(n - 1):
            x += rng.normal(0, w / 8)
            y += rng.normal(0, h / 8)
            coords.append((x, y))
        lines.append({"type": "LineString", "coordinates": coords})
    polygons = []
    for k in range(30):
        cx, cy = rng.uniform(west, east), rng.uniform(south, north)
        radius = rng.uniform(0.02, 0.18) * min(w, h)
        exterior = star(cx, cy, radius, int(rng.integers(5, 14)))
        if k % 5 == 0:
            # A hole: a smaller star around the center, clockwise
            hole = star(cx, cy, radius * 0.3, 6)[::-1]
            polygons.append({"type": "Polygon", "coordinates": [exterior, hole]})
        elif k % 7 == 0:
            # Two parts apart
            other = star(cx + 2.5 * radius, cy - 1.5 * radius, radius * 0.5, 7)
            polygons.append({"type": "MultiPolygon", "coordinates": [[exterior], [other]]})
        else:
            polygons.append({"type": "Polygon", "coordinates": [exterior]})
    return {"points": points, "lines": lines, "polygons": polygons}


def projected(geometry, crs):
    return geometry if crs == "EPSG:4326" else rasterio.warp.transform_geom("EPSG:4326", crs, geometry, precision=-1)


def statistics(masks, values):
    """The count, sum, mean, minimum and maximum of the values of the geometries per cell, from a mask per geometry."""
    count = np.zeros(masks[0].shape)
    total = np.zeros(masks[0].shape)
    minimum = np.full(masks[0].shape, np.inf)
    maximum = np.full(masks[0].shape, -np.inf)
    for mask, v in zip(masks, values):
        count += mask
        total += mask * v
        minimum = np.where(mask > 0, np.minimum(minimum, v), minimum)
        maximum = np.where(mask > 0, np.maximum(maximum, v), maximum)
    empty = count == 0
    with np.errstate(invalid="ignore", divide="ignore"):
        mean = total / count
    return {
        "COUNT": count,
        "SUM": np.where(empty, np.nan, total),
        "MEAN": np.where(empty, np.nan, mean),
        "MIN": np.where(empty, np.nan, minimum),
        "MAX": np.where(empty, np.nan, maximum),
    }


def listed(a):
    return [[None if (isinstance(v, float) and math.isnan(v)) else float(v) for v in row] for row in np.asarray(a, dtype=float)]


every = {}
expected = {}
for name, grid in GRIDS.items():
    crs = grid["crs"]
    shape = (grid["rows"], grid["columns"])
    transform = from_bounds(grid["west"], grid["south"], grid["east"], grid["north"], grid["columns"], grid["rows"])
    drawn = geometries(AREAS[name])
    values = {kind: [float(round(v, 3)) for v in rng.uniform(-5, 20, len(g))] for kind, g in drawn.items()}
    every[name] = {"grid": grid, "geometries": drawn, "values": values}
    result = expected[name] = {}

    # The points by datashader (its rows from the south)
    xy = [projected(p, crs)["coordinates"] for p in drawn["points"]]
    frame = pd.DataFrame({"x": [c[0] for c in xy], "y": [c[1] for c in xy], "v": values["points"]})
    canvas = ds.Canvas(plot_width=grid["columns"], plot_height=grid["rows"], x_range=(grid["west"], grid["east"]), y_range=(grid["south"], grid["north"]))
    aggregations = {"COUNT": ds.count("v"), "SUM": ds.sum("v"), "MEAN": ds.mean("v"), "MIN": ds.min("v"), "MAX": ds.max("v")}
    result["points"] = {s: listed(canvas.points(frame, "x", "y", agg=a).values[::-1]) for s, a in aggregations.items()}
    # Their count by rasterio too
    result["points rasterio count"] = listed(rasterio.features.rasterize(
        [(projected(p, crs), 1) for p in drawn["points"]], out_shape=shape, transform=transform, merge_alg=rasterio.enums.MergeAlg.add, dtype="float64"))

    def masks(kind, all_touched):
        return [rasterio.features.rasterize([(projected(g, crs), 1)], out_shape=shape, transform=transform, all_touched=all_touched, dtype="uint8").astype(float)
                for g in drawn[kind]]

    result["lines touched"] = {s: listed(a) for s, a in statistics(masks("lines", True), values["lines"]).items()}
    result["polygons centers"] = {s: listed(a) for s, a in statistics(masks("polygons", False), values["polygons"]).items()}
    result["polygons touched"] = {s: listed(a) for s, a in statistics(masks("polygons", True), values["polygons"]).items()}

    # The shares of the cells the polygons cover, by exactextract over a raster of the grid
    path = os.path.join(HERE, f"{name}.tif")
    with rasterio.open(path, "w", driver="GTiff", width=grid["columns"], height=grid["rows"], count=1, dtype="float64", crs=crs, transform=transform) as out:
        out.write(np.zeros(shape), 1)
    coverages = []
    for g in drawn["polygons"]:
        feature = {"type": "Feature", "properties": {}, "geometry": projected(g, crs)}
        rows = exact_extract(path, [feature], ["cell_id", "coverage"], output="pandas")
        share = np.zeros(shape)
        if len(rows):
            for cells, fractions in zip(rows["cell_id"], rows["coverage"]):
                for cell, fraction in zip(cells, fractions):
                    share[int(cell) // grid["columns"], int(cell) % grid["columns"]] = fraction
        coverages.append(share)
    os.remove(path)
    weights = sum(coverages)
    total = sum(c * v for c, v in zip(coverages, values["polygons"]))
    empty = weights == 0
    with np.errstate(invalid="ignore", divide="ignore"):
        result["polygons coverage"] = {
            "COUNT": listed(weights),
            "SUM": listed(np.where(empty, np.nan, total)),
            "MEAN": listed(np.where(empty, np.nan, total / weights)),
        }

with open(os.path.join(HERE, "geometries.json"), "w") as f:
    json.dump(every, f)
with open(os.path.join(HERE, "expected.json"), "w") as f:
    json.dump(expected, f)
