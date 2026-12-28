#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# MOLAP vs Kotlin DataFrame vs pandas vs Polars vs GeoPandas vs PostGIS: runs the benchmarks on the same data and lines up their
# results.
#
#   benchmark/run.sh [OUT]          (OUT: build/dataframe-benchmark by default)
#
# Environment: DATAFRAME_BENCHMARK_ROWS (1,000,000), GEO_BENCHMARK_POLYGONS (50,000), GEO_BENCHMARK_POINTS (200,000),
# SKIP_SLOW=1 to leave out pandas' row lambdas (seconds each), SKIP_GEO=1 / SKIP_TABULAR=1, SKIP_POSTGIS=1 to leave out
# PostGIS (it needs Postgres.app, or on Linux PostgreSQL with PostGIS and GDAL's ogr2ogr). Needs uv for Python. At the
# end geo_json.py writes geopandas.json and postgis.json.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
# on a Mac, with Photos' analysis, Time Machine and Spotlight paused (quiet-mac.sh; QUIET=0: not)
[[ "$(uname -s)" == Darwin && "${QUIET:-1}" != 0 ]] && exec "$here/quiet-mac.sh" run "$BASH" "$here/$(basename "$0")" "$@"
root="$(cd "$here/.." && pwd)"
out="$(mkdir -p "${1:-$root/build/dataframe-benchmark}" && cd "${1:-$root/build/dataframe-benchmark}" && pwd)"
slow=()
[[ "${SKIP_SLOW:-}" == 1 ]] && slow=(--skip-slow)

cd "$root"
if [[ "${SKIP_TABULAR:-}" != 1 ]]; then
  echo "== the data set (JVM) and dataset.parquet from it (pyarrow), which every library reads"
  DATAFRAME_BENCHMARK_OUT="$out" DATAFRAME_BENCHMARK_DATASET_ONLY=1 ./gradlew :molap-benchmark-kotlin-dataframe:test --tests '*DataFrameComparisonBenchmark*' --rerun -q
  uv run --quiet "$here/python_benchmark.py" parquet "$out"
  echo "== MOLAP and Kotlin DataFrame (JVM)"
  DATAFRAME_BENCHMARK_OUT="$out" ./gradlew :molap-benchmark-kotlin-dataframe:test --tests '*DataFrameComparisonBenchmark*' --rerun -q
  echo "== pandas"
  uv run --quiet "$here/python_benchmark.py" tabular "$out" ${slow[@]+"${slow[@]}"}
  echo "== Polars (all cores)"
  uv run --quiet "$here/python_benchmark.py" polars "$out" ${slow[@]+"${slow[@]}"}
  echo "== Polars (one thread)"
  uv run --quiet "$here/python_benchmark.py" polars "$out" --threads 1 ${slow[@]+"${slow[@]}"}
fi
if [[ "${SKIP_GEO:-}" != 1 ]]; then
  echo "== geodata"
  uv run --quiet "$here/python_benchmark.py" generate-geo "$out"
  echo "== MOLAP geo (JVM, one thread)"
  GEO_BENCHMARK_PROCESSORS=1 GEO_BENCHMARK_DIR="$out" ./gradlew :molap-geojson:jvmTest --tests '*GeoComparisonBenchmark*' --rerun -q
  mv "$out/results-geo-jvm.csv" "$out/results-geo-jvm-1t.csv"
  echo "== MOLAP geo (JVM, all cores)"
  GEO_BENCHMARK_DIR="$out" ./gradlew :molap-geojson:jvmTest --tests '*GeoComparisonBenchmark*' --rerun -q
  echo "== GeoPandas"
  uv run --quiet "$here/python_benchmark.py" geo "$out"
  if [[ "${SKIP_POSTGIS:-}" != 1 ]]; then
    echo "== PostGIS (the private server of db-benchmark/postgres/pg.sh, port 5499)"
    "$here/db-benchmark/postgres/pg.sh" init
    "$here/db-benchmark/postgres/pg.sh" start
    uv run --quiet "$here/postgis_benchmark.py" "$out" || true
    "$here/db-benchmark/postgres/pg.sh" stop
  fi
fi
echo "== report"
python3 "$here/report.py" "$out"
if [[ "${SKIP_GEO:-}" != 1 ]]; then
  echo "== the geospatial files of the website (geopandas.json, postgis.json)"
  jvm="$(sed -n 's/^JVM \([0-9.]*\).*/\1/p' "$out/environment-jvm.txt" 2>/dev/null)"
  machine="$("$here/machine.sh")${jvm:+, JetBrains Runtime $jvm}"
  [[ -f "$out/results-geo-python.csv" ]] && python3 "$here/geo_json.py" "$out" geopandas --date "$(date +%F)" --machine "$machine"
  [[ -f "$out/results-geo-postgis.csv" ]] && python3 "$here/geo_json.py" "$out" postgis --date "$(date +%F)" --machine "$machine"
fi
