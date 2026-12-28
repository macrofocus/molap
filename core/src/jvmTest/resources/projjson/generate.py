# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
The PROJJSON of coordinate systems and points of each, as pyproj (PROJ) converts them, for ProjJsonTest: cases.json.

Each case: the code (or the PROJ string of a bound system), the PROJJSON without its identifier (so that it is read
from its datum and projection, not from the table of EPSG codes), and points in its area of use: x, y in the system and
the longitude and latitude of WGS84 that pyproj gives them.

    python3 -m venv venv && venv/bin/pip install pyproj
    venv/bin/python generate.py
"""
import json
import os

from pyproj import CRS, Transformer

HERE = os.path.dirname(os.path.abspath(__file__))

# Not those of datums without a shift to WGS84 in CoordinateSystem (as Israel 1993 of EPSG:2039): PROJJSON has none
CODES = [
    2056, 21781, 3857, 3395, 27700, 2154, 3035, 28992, 31467, 5070, 32632, 32733, 25832,
    2193, 3577, 2263, 3006, 3413, 26918, 6933, 4807, 4269,
]
# (PROJ string, its area: west, south, east, north)
PROJ = [
    # A bound system: the Swiss oblique Mercator of LV03 with its TOWGS84
    ("+proj=somerc +lat_0=46.9524055555556 +lon_0=7.43958333333333 +k_0=1 +x_0=600000 +y_0=200000 +ellps=bessel "
    "+towgs84=674.374,15.056,405.346,0,0,0,0 +units=m +no_defs +type=crs", (5.96, 45.82, 10.49, 47.81)),
    # Transverse Mercator in US feet, with a coordinate frame rotation
    ("+proj=tmerc +lat_0=0 +lon_0=-75 +k=0.9996 +x_0=500000 +y_0=0 +ellps=intl +towgs84=-87,-98,-121,0.1,0.2,-0.3,1.5 "
    "+units=us-ft +no_defs +type=crs", (-78.0, 35.0, -72.0, 45.0)),
]


def case(name, crs, bounds=None):
    projjson = crs.to_json_dict()
    projjson.pop("id", None)
    west, south, east, north = bounds or crs.area_of_use.bounds
    if crs.name.endswith("Polar Stereographic"):
        south = max(south, 60)
    to_crs = Transformer.from_crs("OGC:CRS84", crs, always_xy=True)
    to_wgs84 = Transformer.from_crs(crs, "OGC:CRS84", always_xy=True)
    points = []
    for fx, fy in ((0.5, 0.5), (0.25, 0.3), (0.75, 0.8)):
        lon, lat = west + (east - west) * fx, south + (north - south) * fy
        x, y = to_crs.transform(lon, lat)
        lon, lat = to_wgs84.transform(x, y)
        points.append([x, y, lon, lat])
    return {"name": name, "projjson": projjson, "points": points}


def main():
    cases = [case(f"EPSG:{code}", CRS.from_epsg(code)) for code in CODES]
    cases += [case(proj, CRS.from_proj4(proj), bounds) for proj, bounds in PROJ]
    with open(os.path.join(HERE, "cases.json"), "w") as out:
        json.dump(cases, out, indent=1)
        out.write("\n")


if __name__ == "__main__":
    main()
