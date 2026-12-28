# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# /// script
# requires-python = ">=3.11"
# dependencies = ["psycopg[binary]>=3.2"]
# ///
"""
The PostGIS side of the geospatial comparison with MOLAP and GeoPandas (benchmark/COMPARISON.md): the operations
of GeoComparisonBenchmark (Kotlin) and of `python_benchmark.py geo`, under the same names, in PostGIS on the private
PostgreSQL server of benchmark/db-benchmark/postgres/pg.sh (port 5499), on the geodata of
`python_benchmark.py generate-geo`.

    benchmark/db-benchmark/postgres/pg.sh init && benchmark/db-benchmark/postgres/pg.sh start
    uv run benchmark/postgis_benchmark.py OUT        # OUT: the directory of the geodata; writes results-geo-postgis.csv

The timing is that of the other two: a few warm-up runs, then the median of the measured runs, in milliseconds, wall
clock in the client, the result fetched. How each operation is done in PostGIS:

- Reading a file is loading it into a table, with the tools of PostGIS: shp2pgsql (its COPY dump piped into psql)
  for the Shapefile, with -s 2056:4326 to convert it to WGS84 on the way; ogr2ogr (GDAL) for the GeoJSON. Their times
  include starting the tools.
- The polygons are then a table with a GiST index, built inside the timing of "intersects a query rectangle (build
  STRtree + query)" (as GeoPandas and MOLAP build their trees there) and kept for the joins after it.
- Results that are geometries are made into tables (CREATE UNLOGGED TABLE ... AS); the others are sums or counts the
  query has to compute every geometry for. Queries run in parallel where PostgreSQL plans them so (its defaults, with
  the settings of pg.sh).
"""

import argparse
import os
import platform
import shutil
import subprocess
import sys
import time
from pathlib import Path

import psycopg

def pg_bin() -> str:
    """The binaries of PostgreSQL, as pg.sh finds them: PG_BIN, else Postgres.app's, else `pg_config --bindir`'s."""
    if "PG_BIN" in os.environ:
        return os.environ["PG_BIN"]
    app = "/Applications/Postgres.app/Contents/Versions/19/bin"
    if os.path.exists(f"{app}/psql") or not shutil.which("pg_config"):
        return app
    return subprocess.run(["pg_config", "--bindir"], check=True, capture_output=True, text=True).stdout.strip()


PG_BIN = pg_bin()


def tool(name: str) -> str:
    """A program of PostgreSQL or PostGIS: in PG_BIN (as in Postgres.app, which has them all), else on PATH (as on
    Linux, where shp2pgsql and ogr2ogr come with their own packages, postgis and gdal-bin)."""
    path = os.path.join(PG_BIN, name)
    if os.access(path, os.X_OK):
        return path
    found = shutil.which(name)
    if found is None:
        sys.exit(f"postgis_benchmark.py: {name} neither in {PG_BIN} nor on PATH")
    return found
PORT = int(os.environ.get("PG_PORT", "5499"))
assert PORT != 5432, "not the server on 5432"
results: list[tuple[str, float, str]] = []


def median(warmup: int, runs: int, block) -> float:
    for _ in range(warmup):
        block()
    times = []
    for _ in range(runs):
        start = time.perf_counter_ns()
        block()
        times.append((time.perf_counter_ns() - start) / 1e6)
    times.sort()
    return times[runs // 2]


def timed(name: str, block, warmup: int = 2, runs: int = 5, note: str = "") -> None:
    ms = median(warmup, runs, block)
    results.append((name, ms, note))
    print(f"{name:<65} {ms:10.2f} ms  {note}", flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("out", type=Path, help="the directory of the geodata (python_benchmark.py generate-geo)")
    args = parser.parse_args()
    out: Path = args.out.resolve()
    con = psycopg.connect(host="localhost", port=PORT, user="postgres", dbname="postgres", autocommit=True,
                          prepare_threshold=None)
    q = lambda sql: con.execute(sql).fetchone()
    con.execute("CREATE EXTENSION IF NOT EXISTS postgis")
    version = "PostGIS " + q("SELECT postgis_lib_version()")[0]
    pg = q("SHOW server_version")[0]
    print(f"PostgreSQL {pg}, {version}", flush=True)
    psql = [tool("psql"), "-q", "-h", "localhost", "-p", str(PORT), "-U", "postgres", "-v", "ON_ERROR_STOP=1"]
    pg_conn = f"PG:host=localhost port={PORT} user=postgres dbname=postgres"

    def shp2pgsql(table: str, srid: str) -> int:
        con.execute(f"DROP TABLE IF EXISTS {table}")
        dump = subprocess.Popen([tool("shp2pgsql"), "-D", "-s", srid, "-g", "geom", str(out / "parcels.shp"), table],
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        subprocess.run(psql, stdin=dump.stdout, check=True, stdout=subprocess.DEVNULL)
        dump.wait()
        return q(f"SELECT count(*) FROM {table}")[0]

    def ogr2ogr(table: str) -> int:
        con.execute(f"DROP TABLE IF EXISTS {table}")
        subprocess.run([tool("ogr2ogr"), "-f", "PostgreSQL", pg_conn, str(out / "polygons.geojson"), "-nln", table,
                        "-lco", "GEOMETRY_NAME=geom", "-lco", "SPATIAL_INDEX=NONE", "--config", "PG_USE_COPY", "YES"],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        return q(f"SELECT count(*) FROM {table}")[0]

    n = shp2pgsql("parcels", "2056")
    timed(f"read GeoJSON ({n} polygons)", lambda: ogr2ogr("read_geojson"), note="ogr2ogr (GDAL) into a table")
    timed(f"read Shapefile ({n} polygons, LV95)", lambda: shp2pgsql("read_shp", "2056"), note="shp2pgsql | psql")
    timed("read Shapefile, convert to WGS84", lambda: shp2pgsql("read_shp", "2056:4326"),
          note="shp2pgsql -s 2056:4326 | psql")
    for table in ("read_geojson", "read_shp"):
        con.execute(f"DROP TABLE IF EXISTS {table}")
    con.execute("VACUUM ANALYZE parcels")

    def into(table: str, sql: str) -> int:
        con.execute(f"DROP TABLE IF EXISTS {table}")
        con.execute(f"CREATE UNLOGGED TABLE {table} AS {sql}")
        return q(f"SELECT count(*) FROM {table}")[0]

    timed(f"reproject {n} polygons LV95 to WGS84",
          lambda: into("reprojected", "SELECT gid, ST_Transform(geom, 4326) AS geom FROM parcels"), note="ST_Transform")
    timed("total area", lambda: q("SELECT sum(ST_Area(geom)) FROM parcels"), note="ST_Area")
    timed("centroids", lambda: q("SELECT sum(ST_X(ST_Centroid(geom))) FROM parcels"), note="ST_Centroid")
    timed("bounds of all geometries", lambda: q("SELECT ST_Extent(geom) FROM parcels"), note="ST_Extent")

    minx, miny, maxx, maxy = q("SELECT ST_XMin(e), ST_YMin(e), ST_XMax(e), ST_YMax(e) FROM (SELECT ST_Extent(geom) e FROM parcels) s")
    w, h = maxx - minx, maxy - miny
    box = f"ST_MakeEnvelope({minx + w * 0.4}, {miny + h * 0.4}, {minx + w * 0.6}, {miny + h * 0.6}, 2056)"
    timed("intersects a query rectangle (no index)",
          lambda: q(f"SELECT count(*) FROM parcels WHERE ST_Intersects(geom, {box})"), note="ST_Intersects, no index yet")

    def index_and_query():
        con.execute("DROP INDEX IF EXISTS parcels_geom")
        con.execute("CREATE INDEX parcels_geom ON parcels USING gist (geom)")
        return q(f"SELECT count(*) FROM parcels WHERE ST_Intersects(geom, {box})")

    timed("intersects a query rectangle (build STRtree + query)", index_and_query, note="CREATE INDEX (GiST) + query")
    con.execute("ANALYZE parcels")
    timed("buffer 10 m, total area", lambda: q("SELECT sum(ST_Area(ST_Buffer(geom, 10, 'quad_segs=16'))) FROM parcels"),
          warmup=1, runs=3, note="ST_Buffer (quad_segs=16)")

    con.execute("DROP TABLE IF EXISTS points")
    con.execute("CREATE UNLOGGED TABLE points (id serial, x float8, y float8)")
    con.execute(f"COPY points (x, y) FROM '{out / 'points.csv'}' (FORMAT csv, HEADER true)")
    con.execute("ALTER TABLE points ADD COLUMN geom geometry(Point, 2056)")
    con.execute("UPDATE points SET geom = ST_SetSRID(ST_MakePoint(x, y), 2056)")
    con.execute("VACUUM ANALYZE points")
    p = q("SELECT count(*) FROM points")[0]
    timed(f"spatial join {p} points within polygons",
          lambda: q("SELECT count(*) FROM points p JOIN parcels a ON ST_Within(p.geom, a.geom)"), warmup=1, runs=3,
          note="ST_Within, GiST index of the polygons")
    nearest = min(p, 20_000)
    timed(f"nearest join {nearest} points to polygons",
          lambda: q(f"SELECT count(*) FROM (SELECT geom FROM points WHERE id <= {nearest}) p "
                    f"CROSS JOIN LATERAL (SELECT a.gid FROM parcels a ORDER BY a.geom <-> p.geom LIMIT 1) n"),
          warmup=1, runs=3, note="<-> (KNN of the GiST index) LATERAL")

    few = min(n, 5000)
    con.execute("DROP TABLE IF EXISTS head")
    con.execute(f"CREATE UNLOGGED TABLE head AS SELECT * FROM parcels ORDER BY gid LIMIT {few}")
    con.execute("CREATE INDEX head_geom ON head USING gist (geom)")
    con.execute("VACUUM ANALYZE head")
    timed(f"dissolve {few} polygons by canton (union)",
          lambda: into("dissolved", "SELECT canton, ST_Union(geom) AS geom FROM head GROUP BY canton"), warmup=1, runs=3,
          note="ST_Union GROUP BY")
    con.execute("DROP TABLE IF EXISTS grid")
    con.execute(f"CREATE UNLOGGED TABLE grid AS SELECT k AS cell, ST_MakeEnvelope({minx} + {w} * (k % 20) / 20, {miny} + {h} * (k / 20) / 20, "
                f"{minx} + {w} * (k % 20 + 1) / 20, {miny} + {h} * (k / 20 + 1) / 20, 2056) AS geom FROM generate_series(0, 399) k")
    con.execute("CREATE INDEX grid_geom ON grid USING gist (geom)")
    con.execute("VACUUM ANALYZE grid")
    timed(f"overlay {few} polygons with a grid of 400 cells (intersection)",
          lambda: into("overlaid", "SELECT a.gid, g.cell, ST_Intersection(a.geom, g.geom) AS geom FROM head a "
                                   "JOIN grid g ON ST_Intersects(a.geom, g.geom)"), warmup=1, runs=3,
          note="ST_Intersection of the pairs ST_Intersects finds")
    timed(f"clip {n} polygons to a rectangle",
          lambda: into("clipped", f"SELECT gid, ST_Intersection(geom, {box}) AS geom FROM parcels WHERE ST_Intersects(geom, {box})"),
          warmup=1, runs=3, note="ST_Intersection with the rectangle")
    timed(f"write GeoJSON ({n} polygons)",
          lambda: len(q("SELECT json_build_object('type', 'FeatureCollection', 'features', json_agg(ST_AsGeoJSON(t.*)::json))::text "
                        "FROM parcels t")[0]), note="ST_AsGeoJSON, json_agg, fetched")

    for table in ("reprojected", "dissolved", "overlaid", "clipped", "head", "grid", "points", "parcels"):
        con.execute(f"DROP TABLE IF EXISTS {table}")
    path = out / "results-geo-postgis.csv"
    with open(path, "w") as f:
        f.write("operation,postgis_ms,postgis_note\n")
        for name, ms, note in results:
            f.write(f"\"{name}\",{ms:.4f},\"{note}\"\n")
    (out / "environment-postgis.txt").write_text(
        f"PostgreSQL {pg}, {version}, {platform.system()} {platform.machine()}, {os.cpu_count()} processors\n")
    print(f"→ {path}")


if __name__ == "__main__":
    sys.exit(main())
