#!/usr/bin/env python3
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""PostGIS's solution of the raster benchmark (benchmark/raster/README.md).

The six questions in PostGIS raster SQL, on the private PostgreSQL server of benchmark/db-benchmark/postgres/pg.sh
(port 5499), in a database of its own (raster), each answered twice, the times appended to a time.csv in
db-benchmark's format with the same check values as MOLAP's solution.

    uv run --project benchmark/raster python benchmark/raster/postgis.py <data name> <data dir> <time.csv>

The data is loaded first, not timed: the GeoTIFF by raster2pgsql (tiles of 200 by 200 cells, a GiST index on their
envelopes, the constraints of a raster column), the zones (rectangles) and the points by COPY, as geometries of
EPSG:2056 with GiST indexes, then VACUUM ANALYZE. Each answer is a table of its own, CREATE UNLOGGED TABLE ans AS
SELECT ..., timed until its rows are counted, its check values computed from it, then dropped (as the db-benchmark's
PostgreSQL solution does).
"""

import os
import platform
import shutil
import subprocess
import sys
import time
import timeit
from decimal import Decimal

import psutil
import psycopg

PORT = int(os.environ.get("PG_PORT", "5499"))
assert PORT != 5432, "not the server on 5432"
DATABASE = "raster"
TILE = 200  # cells on a side of the tiles of raster2pgsql: a multiple of the blocks of "block means 10x10"

data_name, data_dir, time_csv = sys.argv[1:4]
machine_type = os.environ.get("MACHINE_TYPE", "local")


def pg_bin() -> str:
    """The binaries of PostgreSQL, as pg.sh finds them: PG_BIN, else Postgres.app's, else `pg_config --bindir`'s."""
    if "PG_BIN" in os.environ:
        return os.environ["PG_BIN"]
    app = "/Applications/Postgres.app/Contents/Versions/19/bin"
    if os.path.exists(f"{app}/psql") or not shutil.which("pg_config"):
        return app
    return subprocess.run(["pg_config", "--bindir"], check=True, capture_output=True, text=True).stdout.strip()


def tool(name: str) -> str:
    """A program of PostgreSQL or PostGIS: in its binaries (as in Postgres.app), else on PATH (raster2pgsql comes with
    the package of PostGIS on Linux)."""
    path = os.path.join(pg_bin(), name)
    if os.access(path, os.X_OK):
        return path
    found = shutil.which(name)
    if found is None:
        sys.exit(f"postgis.py: {name} neither in {pg_bin()} nor on PATH")
    return found


with psycopg.connect(host="localhost", port=PORT, user="postgres", dbname="postgres", autocommit=True) as admin:
    if admin.execute("SELECT 1 FROM pg_database WHERE datname = %s", (DATABASE,)).fetchone() is None:
        admin.execute(f"CREATE DATABASE {DATABASE}")
con = psycopg.connect(host="localhost", port=PORT, user="postgres", dbname=DATABASE, autocommit=True,
                      prepare_threshold=None)  # no prepared statements: ans changes its columns
con.execute("CREATE EXTENSION IF NOT EXISTS postgis")
con.execute("CREATE EXTENSION IF NOT EXISTS postgis_raster")
con.execute("SET client_min_messages = warning")  # ST_Clip tells of every clip without a cell with a value
ver = con.execute("SELECT postgis_lib_version()").fetchone()[0]
pg_version = con.execute("SHOW server_version").fetchone()[0].split()[0]

HEADER = ["nodename", "batch", "timestamp", "task", "data", "in_rows", "question", "out_rows", "out_cols", "solution",
          "version", "git", "fun", "run", "time_sec", "mem_gb", "cache", "chk", "chk_time_sec", "comment", "on_disk",
          "machine_type"]


def str_round(x):
    """As db-benchmark's helpers: floats rounded to 3 decimals."""
    if isinstance(x, float):
        return str(round(x, 3))
    return str(x)


def number(x):
    """A check value as Python's: an integer (a Decimal of PostgreSQL's sums and counts) as int, else a float."""
    if x is None or isinstance(x, int):
        return x
    if isinstance(x, Decimal) and x == x.to_integral_value():
        return int(x)
    return float(x)


def write_log(question, in_rows, out_rows, out_cols, run, time_sec, mem_gb, chk, chk_time_sec):
    row = [platform.node(), os.environ.get("BATCH", ""), time.time(), "raster", data_name, in_rows, question, out_rows,
           out_cols, "postgis", ver, "", "PostGIS raster", run, round(time_sec, 3), round(mem_gb, 3), "TRUE",
           ";".join(str_round(number(x)) for x in chk).replace(",", "_"),
           round(chk_time_sec, 3), "", "FALSE", machine_type]
    append = os.path.isfile(time_csv) and os.path.getsize(time_csv) > 0
    with open(time_csv, "a" if append else "w") as f:
        if not append:
            f.write(",".join(HEADER) + "\n")
        f.write(",".join(str(x) for x in row) + "\n")


def server_memory_gb():
    """The resident memory of the server's processes (the postmaster and its children), in GB."""
    total = 0
    for p in psutil.process_iter(["name", "memory_info"]):
        if p.info["name"] and p.info["name"].startswith("postgres"):
            total += p.info["memory_info"].rss
    return total / 1024 ** 3


def load():
    """The raster (table r: rid, rast), the zones (zones: id, geom) and the points (points: id, geom); the cells of
    the raster."""
    t = timeit.default_timer()
    for table in ("r", "zones", "zones_in", "points", "points_in", "ans"):
        con.execute(f"DROP TABLE IF EXISTS {table}")
    env = dict(os.environ, PGHOST="localhost", PGPORT=str(PORT), PGUSER="postgres", PGDATABASE=DATABASE)
    tif = os.path.abspath(os.path.join(data_dir, f"{data_name}.tif"))
    # -s the SRID, -t the tiles, -k the tiles without a value too (so that the blocks and the cells of the answers are
    # all there), -I a GiST index, -C the constraints (raster_columns knows the grid), -Y COPY
    dump = subprocess.Popen([tool("raster2pgsql"), "-s", "2056", "-t", f"{TILE}x{TILE}", "-k", "-I", "-C", "-Y", "-q", tif, "r"],
                            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    subprocess.run([tool("psql"), "-q", "-v", "ON_ERROR_STOP=1", "-o", os.devnull], stdin=dump.stdout, env=env,
                   check=True, stderr=subprocess.DEVNULL)
    if dump.wait() != 0:
        sys.exit("postgis.py: raster2pgsql failed")
    con.execute("CREATE UNLOGGED TABLE zones_in (id int4, x0 float8, y0 float8, x1 float8, y1 float8)")
    with con.cursor().copy("COPY zones_in FROM STDIN (FORMAT csv, HEADER true)") as copy:
        copy.write(open(os.path.join(data_dir, f"{data_name}_zones.csv"), "rb").read())
    con.execute("CREATE UNLOGGED TABLE zones AS SELECT id, ST_MakeEnvelope(x0, y0, x1, y1, 2056) AS geom FROM zones_in")
    con.execute("DROP TABLE zones_in")
    con.execute("CREATE UNLOGGED TABLE points_in (id int4, x float8, y float8)")
    with con.cursor().copy("COPY points_in FROM STDIN (FORMAT csv, HEADER true)") as copy:
        copy.write(open(os.path.join(data_dir, f"{data_name}_points.csv"), "rb").read())
    con.execute("CREATE UNLOGGED TABLE points AS SELECT id, ST_SetSRID(ST_MakePoint(x, y), 2056) AS geom FROM points_in")
    con.execute("DROP TABLE points_in")
    con.execute("CREATE INDEX ON zones USING gist (geom)")
    con.execute("CREATE INDEX ON points USING gist (geom)")
    for table in ("r", "zones", "points"):
        con.execute(f"VACUUM ANALYZE {table}")
    tiles, width, height = con.execute(
        "SELECT count(*), max(ST_UpperLeftX(rast) + ST_Width(rast) * ST_ScaleX(rast)) - min(ST_UpperLeftX(rast)), "
        "max(ST_UpperLeftY(rast)) - min(ST_UpperLeftY(rast) + ST_Height(rast) * ST_ScaleY(rast)) FROM r").fetchone()
    scale = con.execute("SELECT ST_ScaleX(rast) FROM r LIMIT 1").fetchone()[0]
    cells = round(width / scale) * round(height / scale)
    print(f"loaded {data_name}: {tiles} tiles ({cells} cells), "
          f"{con.execute('SELECT count(*) FROM zones').fetchone()[0]} zones, "
          f"{con.execute('SELECT count(*) FROM points').fetchone()[0]} points in {timeit.default_timer() - t:.1f} s",
          flush=True)
    return cells


def question(name, sql, chk_sql, in_rows, raster=False):
    """[raster]: an answer of rasters, its rows counted as their cells (as MOLAP's, an array of the cells)."""
    for run in (1, 2):
        con.execute("DROP TABLE IF EXISTS ans")
        t_start = timeit.default_timer()
        con.execute(f"CREATE UNLOGGED TABLE ans AS {sql}")
        nr = con.execute("SELECT sum(ST_Width(rast) * ST_Height(rast)) FROM ans" if raster else "SELECT count(*) FROM ans").fetchone()[0]
        nc = len(con.execute("SELECT * FROM ans LIMIT 0").description)
        t = timeit.default_timer() - t_start
        m = server_memory_gb()
        t_start = timeit.default_timer()
        chk = con.execute(chk_sql).fetchone()
        chkt = timeit.default_timer() - t_start
        write_log(name, in_rows, nr, nc, run, t, m, chk, chkt)
        print(f"{name}, run {run}: {t:.3f} s, {nr} rows, {nc} columns, chk {chk}", flush=True)
    con.execute("DROP TABLE IF EXISTS ans")


cells = load()
STATS = "SELECT (s).count, (s).sum FROM (SELECT ST_SummaryStatsAgg(rast, 1, true) AS s FROM ans) q"
Q = [
    ("summary statistics",
     "SELECT (ST_SummaryStatsAgg(rast, 1, true)).* FROM r",
     "SELECT count, sum, mean, stddev, min, max FROM ans"),
    # The form of two rasters (the same, bands 1 and 2): a cell without a value in either has none in the result
    ("map algebra normalized difference",
     "SELECT rid, ST_MapAlgebra(rast, 1, rast, 2, '([rast2] - [rast1]) / ([rast2] + [rast1])', '64BF') AS rast FROM r",
     STATS),
    ("reclassify into 5 classes",
     "SELECT rid, ST_Reclass(rast, 1, '[0-20):1, [20-40):2, [40-60):3, [60-80):4, [80-100]:5', '8BUI', 0) AS rast FROM r",
     STATS),
    # ST_Rescale takes no average (its 'Average' is the nearest cell): each tile cut into tiles of 10 x 10 cells
    ("block means 10x10",
     "SELECT (ST_SummaryStats(t, 1, true)).* FROM (SELECT ST_Tile(rast, 1, 10, 10) AS t FROM r) tiles",
     "SELECT count(mean), sum(mean) FROM ans"),
    # The cells whose center is inside the zone (ST_Clip). A tile that only touches a zone is left out: ST_Clip would
    # take a row or column of its cells along the edge
    ("zonal statistics 10k zones",
     "SELECT z.id, (ST_SummaryStatsAgg(ST_Clip(r.rast, 1, z.geom, true), 1, true)).* FROM zones z "
     "LEFT JOIN r ON ST_Intersects(r.rast, z.geom) AND NOT ST_Touches(ST_Envelope(r.rast), z.geom) GROUP BY z.id",
     "SELECT sum(count), sum(sum), sum(mean), sum(min), sum(max) FROM ans"),
    ("values at 1M points",
     "SELECT p.id, ST_Value(r.rast, 1, p.geom) AS v FROM points p LEFT JOIN r ON ST_Intersects(r.rast, p.geom)",
     "SELECT count(v), sum(v) FROM ans"),
]
for name, sql, chk_sql in Q:
    question(name, sql, chk_sql, cells, raster="ST_MapAlgebra" in sql or "ST_Reclass" in sql)
print(f"PostGIS {ver} on PostgreSQL {pg_version}")
