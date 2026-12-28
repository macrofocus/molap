#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# MOLAP's time-series benchmark (benchmark/timeseries/README.md): MOLAP, pandas, Polars, DuckDB and data.table on
# the same ticks, one after another on this machine; the times in one time.csv in db-benchmark's format, then
# db-benchmark's report.py.
#
#   benchmark/timeseries/run.sh
#
# Environment:
#   ROWS=1e7                 ticks (a fifth as many quotes)
#   SOLUTIONS="molap pandas polars duckdb datatable"
#   OUT=build/timeseries-benchmark/run-<date>   where time.csv, the logs and the load averages go
#   TIMEOUT=3600             seconds a solution may take
#   PUBLISH=1                write the result JSON into benchmark/results/timeseries (else into OUT)
#
# Needs: R with data.table; uv; a JDK for MOLAP (java on PATH).
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
# on a Mac, with Photos' analysis, Time Machine and Spotlight paused (quiet-mac.sh; QUIET=0: not)
[[ "$(uname -s)" == Darwin && "${QUIET:-1}" != 0 ]] && exec "$here/../quiet-mac.sh" run "$BASH" "$here/$(basename "$0")" "$@"
root="$(cd "$here/../.." && pwd)"
build="$root/build/timeseries-benchmark"
ROWS="${ROWS:-1e7}"
SOLUTIONS="${SOLUTIONS:-molap pandas polars duckdb datatable}"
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
data="T1_$ROWS"
dir="$build/data"
python="$here/.venv/bin/python"

. "$here/../molap-jvm.sh"

log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/run.log"; }
load() { if [[ -r /proc/loadavg ]]; then awk '{print $1}' /proc/loadavg; else sysctl -n vm.loadavg | awk '{print $2}'; fi; }

(cd "$here" && uv sync -q) || { log "uv sync failed"; exit 1; }
if [[ ! -f "$dir/${data}_ticks.csv" ]]; then
  log "generating $data"
  "$python" "$here/datagen.py" "$ROWS" "$dir" || exit 1
fi
if [[ " $SOLUTIONS " == *" molap "* ]]; then
  log "building MOLAP's solution"
  (cd "$root" && ./gradlew -q :molap-benchmark-timeseries:installDist) || { log "MOLAP's build failed"; exit 1; }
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
  echo "size: $(du -ch "$dir/${data}"_*.csv | tail -1 | awk '{print $1}')B of CSV"
  echo "notes: $(printf '%.0f' "$ROWS") ticks of 100 series (benchmark/timeseries/datagen.py) and a fifth as many quotes, the times in milliseconds, all different; each question answered twice (run 1, run 2), its answer materialised and its check values compared across the libraries. Libraries on their defaults (all cores where they use them); MOLAP on the JVM ($(java -version 2>&1 | head -1 | sed 's/"//g'), $molap_options)."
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
        timeout "$TIMEOUT" "$here/jvm/build/install/molap-timeseries-benchmark/bin/molap-timeseries-benchmark" "$data" "$dir" "$time_csv" \
        > "$OUT/$solution.log" 2>&1 || status=$?
      ;;
    pandas | polars | duckdb)
      timeout "$TIMEOUT" "$python" -W ignore "$here/timeseries.py" "$solution" "$data" "$dir" "$time_csv" > "$OUT/$solution.log" 2>&1 || status=$?
      ;;
    datatable)
      timeout "$TIMEOUT" Rscript "$here/timeseries-datatable.R" "$data" "$dir" "$time_csv" > "$OUT/$solution.log" 2>&1 || status=$?
      ;;
    *) log "unknown solution $solution"; continue ;;
  esac
  after=$(load)
  echo "$solution,timeseries,$before,$after,$(( $(date +%s) - start )),$status" >> "$OUT/loads.csv"
  [[ $status == 0 ]] || log "$solution failed (exit status $status): $OUT/$solution.log"
done

target="$OUT"
[[ "${PUBLISH:-}" == 1 ]] && target="$root/benchmark/results/timeseries"
python3 "$here/../db-benchmark/report.py" "$time_csv" --out "$target" --environment "$OUT/environment.txt" --loads "$OUT/loads.csv" \
  | tee "$OUT/report.md"
