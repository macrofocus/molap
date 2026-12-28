# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
Series along lines, for tests to compare with: routes.geojson, and routes.json, the
statistics of series_v2.zarr along each route at every hour, by shapely 2.2 (with xarray to read the store), as
../zonal/lines.py computes them for ZonalTest:

    venv/bin/python -I lines.py

Each route (longitudes and latitudes) is clipped by shapely to each cell (its edges halfway between the centers of the
grid); the length of the part in a cell is the great-circle length of its segments on the sphere of WGS84's
semi-major axis (6,378,137 m). Over the cells with a value that the route crosses: t2m, their values weighted by the
length of the route in each (mean); tp, their values, each cell once (sum); their number (count) and the length of
the route over them (area, m). "across" crosses the cell of t2m without a value at hour 5 (47.25 N, 6.75 E).
"""
import json
import math
import os

import numpy as np
import shapely
import xarray as xr
from shapely.geometry import box, mapping

HERE = os.path.dirname(os.path.abspath(__file__))
R = 6378137.0

routes = {
    "across": "LINESTRING (6.1 47.1, 6.8 47.3, 8.0 46.9, 10.3 47.3)",
    "two parts": "MULTILINESTRING ((7.3 45.9, 7.9 46.6), (9.1 47.6, 9.6 46.8))",
}


def haversine(x0, y0, x1, y1):
    p0, p1 = math.radians(y0), math.radians(y1)
    dp = p1 - p0
    dl = math.radians(x1 - x0)
    a = math.sin(dp / 2) ** 2 + math.cos(p0) * math.cos(p1) * math.sin(dl / 2) ** 2
    return 2 * R * math.asin(math.sqrt(a))


def length(piece):
    total = 0.0
    for part in getattr(piece, "geoms", [piece]):
        if part.geom_type != "LineString":
            continue
        xy = list(part.coords)
        for (x0, y0), (x1, y1) in zip(xy, xy[1:]):
            total += haversine(x0, y0, x1, y1)
    return total


ds = xr.open_zarr(os.path.join(HERE, "series_v2.zarr"))
lats = ds.lat.values
lons = ds.lon.values
half = 0.125
t2m = ds.t2m.values
tp = ds.tp.values

expected = {}
for name, text in routes.items():
    line = shapely.from_wkt(text)
    # The cells the route crosses, and its length in each
    cells = []
    for r, lat in enumerate(lats):
        for c, lon in enumerate(lons):
            piece = line.intersection(box(lon - half, lat - half, lon + half, lat + half))
            if not piece.is_empty and length(piece) > 0:
                cells.append((r, c, length(piece)))
    hours = {"t2m mean": [], "tp sum": [], "t2m cells": [], "t2m length": []}
    for t in range(len(ds.time)):
        valued = [(t2m[t, r, c], L) for r, c, L in cells if not math.isnan(t2m[t, r, c])]
        weights = sum(L for _, L in valued)
        hours["t2m mean"].append(sum(v * L for v, L in valued) / weights if valued else None)
        hours["t2m cells"].append(float(len(valued)))
        hours["t2m length"].append(weights)
        hours["tp sum"].append(float(sum(tp[t, r, c] for r, c, _ in cells if not math.isnan(tp[t, r, c]))))
    expected[name] = {"wkt": text, "crossed": len(cells), **hours}

with open(os.path.join(HERE, "routes.json"), "w") as out:
    json.dump(expected, out, indent=1, sort_keys=True)
features = [{"type": "Feature", "properties": {"route": name}, "geometry": mapping(shapely.from_wkt(text))} for name, text in routes.items()]
with open(os.path.join(HERE, "routes.geojson"), "w") as out:
    json.dump({"type": "FeatureCollection", "features": features}, out, indent=1)
for name, e in expected.items():
    print(name, e["crossed"], "cells; hour 5:", e["t2m cells"][5], "cells of t2m, mean", e["t2m mean"][5], "; tp sum", e["tp sum"][0])
