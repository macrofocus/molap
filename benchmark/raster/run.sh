#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# MOLAP's raster benchmark (benchmark/raster/README.md): MOLAP, PostGIS, terra (R) and rioxarray/xarray (Python)
# on the same raster, zones and points, one after another on this machine; the times in one time.csv in db-benchmark's format, then db-benchmark's report.py.
#
#   benchmark/raster/run.sh
#
# Environment:
#   CELLS=2.4e7              cells of the raster (6000 x 4000 of 60 m)
#   SOLUTIONS="molap postgis terra python"
#   OUT=build/raster-benchmark/run-<date>   where time.csv, the logs and the load averages go
#   TIMEOUT=3600             seconds a solution may take
#   PUBLISH=1                write the result JSON into benchmark/results/raster (else into OUT)
#
# Needs: uv; a JDK for MOLAP (java on PATH); PostgreSQL with PostGIS and raster2pgsql (Postgres.app, or the packages
# postgresql, postgis of a Linux), its private server started by benchmark/db-benchmark/postgres/pg.sh (port 5499);
# R with terra, sf and exactextractr.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
# on a Mac, with Photos' analysis, Time Machine and Spotlight paused (quiet-mac.sh; QUIET=0: not)
[[ "$(uname -s)" == Darwin && "${QUIET:-1}" != 0 ]] && exec "$here/../quiet-mac.sh" run "$BASH" "$here/$(basename "$0")" "$@"
root="$(cd "$here/../.." && pwd)"
build="$root/build/raster-benchmark"
CELLS="${CELLS:-2.4e7}"
SOLUTIONS="${SOLUTIONS:-molap postgis terra python}"
OUT="${OUT:-$build/run-$(date +%Y%m%d-%H%M%S)}"
TIMEOUT="${TIMEOUT:-3600}"
if ! command -v timeout > /dev/null; then
  if command -v gtimeout > /dev/null; then
    timeout() { gtimeout "$@"; }
  else
    timeout() { local seconds=$1; shift; perl -e 'alarm shift; exec @ARGV or die "exec: $!"' "$seconds" "$@"; }
  fi
fi
export MACHINE_TYPE="${MACHINE_TYPE:-local}"
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"
data="R1_$CELLS"
dir="$build/data"
python="$here/.venv/bin/python"

. "$here/../molap-jvm.sh"

log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/run.log"; }
load() { if [[ -r /proc/loadavg ]]; then awk '{print $1}' /proc/loadavg; else sysctl -n vm.loadavg | awk '{print $2}'; fi; }

(cd "$here" && uv sync -q) || { log "uv sync failed"; exit 1; }
if [[ ! -f "$dir/$data.tif" ]]; then
  log "generating $data"
  "$python" "$here/datagen.py" "$CELLS" "$dir" || exit 1
fi
if [[ " $SOLUTIONS " == *" molap "* ]]; then
  log "building MOLAP's solution"
  (cd "$root" && ./gradlew -q :molap-benchmark-raster:installDist) || { log "MOLAP's build failed"; exit 1; }
fi
if [[ " $SOLUTIONS " == *" postgis "* ]]; then
  "$here/../db-benchmark/postgres/pg.sh" init && "$here/../db-benchmark/postgres/pg.sh" start || { log "PostgreSQL did not start"; exit 1; }
fi

{
  echo "date: $(date '+%Y-%m-%d %H:%M:%S %Z')"
  echo "machine: $("$here/../machine.sh")"
  echo "molap: $(git -C "$root" rev-parse --short HEAD)"
  echo "java: $(java -version 2>&1 | head -1)"
  echo "molap options: $molap_options"
  echo "molap notes: $molap_notes"
  echo "R: $(R --version | head -1)"
  echo "python: $("$python" --version)"
  echo "size: $(du -h "$dir/$data.tif" | awk '{print $1}')B of GeoTIFF"
  echo "notes: A raster of $(printf '%.0f' "$CELLS") cells of two bands of 32-bit floats in Swiss LV95, some without a value (benchmark/raster/datagen.py), 10,000 zones and 1,000,000 points; each question answered twice (run 1, run 2), its answer materialised and its check values compared. MOLAP on the JVM ($(java -version 2>&1 | head -1 | sed 's/"//g'), $molap_options), the raster in memory, as terra and xarray; PostGIS in tiles of 200 x 200 cells, on the settings of benchmark/db-benchmark/postgres/pg.sh."
} > "$OUT/environment.txt"
[[ -f "$OUT/loads.csv" ]] || echo "solution,task,load_before,load_after,seconds,status" > "$OUT/loads.csv"
time_csv="$OUT/time.csv"

for solution in $SOLUTIONS; do
  before=$(load)
  start=$(date +%s)
  log "$solution (load $before)"
  status=0
  case "$solution" in
    molap)
      JAVA_OPTS="$molap_options" MOLAP_GIT="$(git -C "$root" rev-parse --short HEAD)" \
        timeout "$TIMEOUT" "$here/jvm/build/install/molap-raster-benchmark/bin/molap-raster-benchmark" "$data" "$dir" "$time_csv" \
        > "$OUT/$solution.log" 2>&1 || status=$?
      ;;
    postgis)
      timeout "$TIMEOUT" "$python" "$here/postgis.py" "$data" "$dir" "$time_csv" > "$OUT/$solution.log" 2>&1 || status=$?
      ;;
    terra)
      timeout "$TIMEOUT" Rscript "$here/raster-terra.R" "$data" "$dir" "$time_csv" > "$OUT/$solution.log" 2>&1 || status=$?
      ;;
    python)
      timeout "$TIMEOUT" "$python" -W ignore "$here/raster-python.py" "$data" "$dir" "$time_csv" > "$OUT/$solution.log" 2>&1 || status=$?
      ;;
    *) log "unknown solution $solution"; continue ;;
  esac
  after=$(load)
  echo "$solution,raster,$before,$after,$(( $(date +%s) - start )),$status" >> "$OUT/loads.csv"
  [[ $status == 0 ]] || log "$solution failed (exit status $status): $OUT/$solution.log"
done

target="$OUT"
[[ "${PUBLISH:-}" == 1 ]] && target="$root/benchmark/results/raster"
python3 "$here/../db-benchmark/report.py" "$time_csv" --out "$target" --environment "$OUT/environment.txt" --loads "$OUT/loads.csv" \
  | tee "$OUT/report.md"
