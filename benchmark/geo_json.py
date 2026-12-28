#!/usr/bin/env python3
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The geospatial comparison as the MOLAP website reads it: MOLAP against GeoPandas or PostGIS
(benchmark/results/languages/geopandas.json, postgis.json; the format in benchmark/languages/README.md).

    python3 geo_json.py OUT postgis|geopandas [--date 2026-12-15] [--machine "..."]

OUT is the directory of a run of the geospatial benchmarks (benchmark/run.sh): results-geo-jvm-1t.csv (MOLAP on
one thread, GEO_BENCHMARK_PROCESSORS=1), results-geo-jvm.csv (MOLAP on all cores), and results-geo-postgis.csv
(postgis_benchmark.py) or results-geo-python.csv (python_benchmark.py geo).
"""

import argparse
import csv
import json
import re
import sys
from pathlib import Path

# the operations shown, from their names in the benchmarks (numbers taken out) to their names on the website
NAMES = [
    (r"read GeoJSON \(\d+ polygons\)", "Read GeoJSON"),
    (r"read Shapefile \(\d+ polygons, LV95\)", "Read Shapefile (LV95)"),
    (r"read Shapefile, convert to WGS84", "Read Shapefile, convert to WGS84"),
    (r"reproject (\d+) polygons LV95 to WGS84", "Reproject {} polygons LV95 to WGS84"),
    (r"total area", "Total area"),
    (r"centroids", "Centroids"),
    (r"intersects a query rectangle \(build STRtree \+ query\)", "Intersects a rectangle (STRtree)"),
    (r"buffer 10 m, total area", "Buffer 10 m, total area"),
    (r"spatial join \d+ points within polygons", "Spatial join, points within polygons"),
    (r"nearest join (\d+) points to polygons", "Nearest join, {} points to polygons"),
    (r"dissolve (\d+) polygons by canton \(union\)", "Dissolve {} polygons by canton"),
    (r"overlay (\d+) polygons with a grid of 400 cells \(intersection\)", "Overlay {} polygons with a grid of 400 cells"),
    (r"clip (\d+) polygons to a rectangle", "Clip {} polygons to a rectangle"),
    (r"write GeoJSON \(\d+ polygons\)", "Write GeoJSON"),
    (r"read GeoParquet \(\d+ polygons\)", "Read GeoParquet"),
    (r"write GeoParquet \(\d+ polygons\)", "Write GeoParquet"),
]


def read(path: Path, column: str) -> dict:
    with open(path) as f:
        return {row["operation"]: float(row[column]) for row in csv.DictReader(f)}


def short(name: str) -> str | None:
    for pattern, label in NAMES:
        m = re.fullmatch(pattern, name)
        if m:
            return label.format(*(f"{int(g):,}" for g in m.groups()))
    return None


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("out", type=Path)
    parser.add_argument("other", choices=["postgis", "geopandas"])
    parser.add_argument("--date", required=True)
    parser.add_argument("--machine", required=True)
    parser.add_argument("--target", type=Path, default=Path(__file__).parent / "results" / "languages")
    args = parser.parse_args()
    one = read(args.out / "results-geo-jvm-1t.csv", "molap_ms")
    all_cores = read(args.out / "results-geo-jvm.csv", "molap_ms")
    if args.other == "postgis":
        other = read(args.out / "results-geo-postgis.csv", "postgis_ms")
        environment = (args.out / "environment-postgis.txt").read_text().strip()
    else:
        other = read(args.out / "results-geo-python.csv", "geopandas_ms")
        environment = (args.out / "environment-geopandas.txt").read_text().strip()
    polygons = next(int(m.group(1)) for k in one if (m := re.fullmatch(r"read GeoJSON \((\d+) polygons\)", k)))
    operations = []
    for name, ms in one.items():
        label = short(name)
        if label is None or name not in other or name not in all_cores:
            continue
        operations.append({"name": label, "molap_ms": round(ms, 3), "other_ms": round(other[name], 3),
                           "molap_parallel_ms": round(all_cores[name], 3)})
    cores = re.search(r"(\d+) processors", environment)
    if args.other == "postgis":
        result = {
            "language": "Kotlin", "library": "PostGIS",
            "title": "Geospatial: MOLAP on one thread vs PostGIS",
            "notes": f"{polygons:,} polygons and their points. MOLAP after its warm-up runs on one thread "
                     f"(GEO_BENCHMARK_PROCESSORS=1), as in a browser; molap_parallel_ms is the time on all "
                     f"{cores.group(1) if cores else ''} cores. {environment}: the private server of "
                     f"benchmark/db-benchmark/postgres/pg.sh, parallel query on its defaults; reading a file is "
                     f"loading it into a table (shp2pgsql, ogr2ogr), the GiST index built inside the timing of the "
                     f"rectangle query, results that are geometries made into tables (benchmark/postgis_benchmark.py).",
            "source": "benchmark/run.sh (postgis_benchmark.py, GeoComparisonBenchmark)",
        }
    else:
        result = {
            "language": "Kotlin", "library": "GeoPandas",
            "title": "Geospatial: MOLAP on one thread vs GeoPandas",
            "notes": f"{polygons:,} polygons and their points. MOLAP after its warm-up runs on one thread "
                     f"(GEO_BENCHMARK_PROCESSORS=1), as in a browser; molap_parallel_ms is the time on all "
                     f"{cores.group(1) if cores else ''} cores. GeoPandas runs on one thread ({environment}).",
            "source": "benchmark/run.sh (python_benchmark.py geo, GeoComparisonBenchmark)",
        }
    ordered = {"language": result["language"], "library": result["library"], "machine": args.machine, "date": args.date,
               "rows": polygons, "title": result["title"], "source": result["source"], "notes": result["notes"],
               "operations": operations}
    path = args.target / f"{args.other}.json"
    path.write_text(json.dumps(ordered, indent=2, ensure_ascii=False) + "\n")
    print(f"{len(operations)} operations → {path}")


if __name__ == "__main__":
    sys.exit(main())
