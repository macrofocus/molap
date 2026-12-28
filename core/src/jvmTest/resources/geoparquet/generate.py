# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
The GeoParquet files of GeoParquetTest and what they hold, as pyarrow, shapely and pyproj (PROJ) read them.

geoparquet-testing/ is the data/ folder of https://github.com/geoparquet/geoparquet-testing (Apache-2.0, its LICENSE
next to it), commit 31662c3e877cd8d79dff9f28642754d8ef0ec4bb of 2026-11-05: the conformance files of GeoParquet 2.0.

duckdb/ is written here by DuckDB 2.0 (its spatial extension), in projected coordinate systems, with
GEOPARQUET_VERSION V1 (a binary column and the geo metadata of version 1.0.0), V2 (the GEOMETRY type of Parquet and the
metadata of version 2.0.0) and NONE (the GEOMETRY type only), the coordinate systems as inline PROJJSON.

expected.json: for each file, its geometry columns, each with its geometries as well-known text in the longitudes and
latitudes of WGS84 (OGC:CRS84), converted by pyproj from the coordinate system of the column (the crs of the Parquet
type, else that of the geo metadata), null for a null value.

Run with a Python that has pyarrow, shapely and pyproj (and DuckDB on the PATH to write duckdb/ again):

    python3 -m venv venv && venv/bin/pip install pyarrow shapely pyproj
    venv/bin/python generate.py [--duckdb]
"""
import json
import os
import subprocess
import sys

import numpy
import pyarrow.parquet as pq
import shapely
from pyproj import CRS, Transformer

HERE = os.path.dirname(os.path.abspath(__file__))

# (file, EPSG code, rows as well-known text in the coordinates of the system)
DUCKDB = [
    ("lv95", 2056, ["POINT (2600000 1200000)", "POLYGON ((2680000 1240000, 2690000 1240000, 2690000 1250000, 2680000 1240000))", None]),
    ("nztm", 2193, ["POINT (1750000 5900000)", "LINESTRING (1570000 5180000, 1760000 5920000, 2020000 6200000)"]),
    ("australian-albers", 3577, ["POINT (1500000 -3900000)", "MULTIPOINT ((-1500000 -2500000), (2000000 -4500000))"]),
    ("new-york-feet", 2263, ["POINT (980000 200000)", "LINESTRING (900000 120000, 1050000 260000)"]),
]


def write_duckdb():
    os.makedirs(os.path.join(HERE, "duckdb"), exist_ok=True)
    for name, code, rows in DUCKDB:
        values = " UNION ALL ".join(
            f"SELECT {i + 1} AS id, " + (f"ST_GeomFromText('{wkt}')::GEOMETRY('EPSG:{code}')" if wkt else f"NULL::GEOMETRY('EPSG:{code}')") + " AS geometry"
            for i, wkt in enumerate(rows)
        )
        versions = {"v1": "V1", "v2": "V2", "native": "NONE"} if name == "lv95" else {"v2": "V2"}
        for suffix, version in versions.items():
            path = os.path.join(HERE, "duckdb", f"{name}-{suffix}.parquet")
            sql = f"INSTALL spatial; LOAD spatial; COPY ({values} ORDER BY id) TO '{path}' (FORMAT parquet, GEOPARQUET_VERSION '{version}');"
            subprocess.run(["duckdb", "-no-agent", "-c", sql], check=True)


def native_crs(column):
    """The crs of the GEOMETRY or GEOGRAPHY type of a column ('' for none), None for another type."""
    logical = json.loads(column.logical_type.to_json())
    if logical.get("Type") not in ("Geometry", "Geography"):
        return None
    return logical.get("crs", "")


def crs_of(text, metadata):
    if text.startswith("{"):
        return CRS.from_json(text)
    if text.startswith("projjson:"):
        return CRS.from_json(metadata[text[len("projjson:"):].encode()].decode())
    if text.startswith("srid:"):
        return None if text == "srid:0" else CRS.from_epsg(int(text[len("srid:"):]))
    return CRS.from_user_input(text)


def expected(path):
    file = pq.ParquetFile(path)
    metadata = file.metadata.metadata or {}
    geo = json.loads(metadata[b"geo"]) if b"geo" in metadata else None
    table = file.read()
    columns = {}
    for i, name in enumerate(file.schema.names):
        column = file.schema.column(i)
        parquet_crs = native_crs(column)
        described = (geo or {}).get("columns", {}).get(name)
        if parquet_crs is None and described is None:
            continue
        if parquet_crs:
            crs = crs_of(parquet_crs, metadata)
        elif described is not None and "crs" in described:
            crs = None if described["crs"] is None else CRS.from_json_dict(described["crs"])
        else:
            crs = CRS.from_user_input("OGC:CRS84")
        transformer = None
        if crs is not None and not crs.is_geographic:
            transformer = Transformer.from_crs(crs, "OGC:CRS84", always_xy=True)
        values = []
        for wkb in table.column(name).to_pylist():
            if wkb is None:
                values.append(None)
                continue
            geometry = shapely.from_wkb(wkb)
            if transformer is not None:
                geometry = shapely.transform(geometry, lambda xy: numpy.column_stack(transformer.transform(xy[:, 0], xy[:, 1])), include_z=False)
            values.append(shapely.to_wkt(geometry, rounding_precision=-1, trim=True))
        columns[name] = {"crs": crs.to_string() if crs is not None else None, "geometries": values}
    return columns


def main():
    if "--duckdb" in sys.argv:
        write_duckdb()
    result = {}
    for folder in ("geoparquet-testing", "duckdb"):
        for root, _, files in sorted(os.walk(os.path.join(HERE, folder))):
            for name in sorted(files):
                if name.endswith(".parquet"):
                    path = os.path.join(root, name)
                    result[os.path.relpath(path, HERE)] = expected(path)
    with open(os.path.join(HERE, "expected.json"), "w") as out:
        json.dump(dict(sorted(result.items())), out, indent=1)
        out.write("\n")


if __name__ == "__main__":
    main()
