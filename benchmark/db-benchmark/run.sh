#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# MOLAP on the db-benchmark (benchmark/db-benchmark/README.md): db-benchmark's own data and solution scripts
# (duckdblabs/db-benchmark at a pinned commit) for pandas, Polars, DuckDB, DataFusion, chDB, Spark, Dask, data.table,
# dplyr and collapse, with MOLAP (jvm/) and PostgreSQL (postgres/) added, run one after another on this machine; the
# times in one time.csv, then report.py.
#
#   benchmark/db-benchmark/run.sh
#
# Environment:
#   ROWS=1e7                 rows of the datasets (1e7: db-benchmark's 0.5 GB; 1e8: 5 GB)
#   TASKS="groupby join"
#   SOLUTIONS="molap postgres pandas polars duckdb datafusion chdb spark dask datatable dplyr collapse"
#   OUT=build/db-benchmark/run-<date>   where time.csv, the logs and the load averages go
#   TIMEOUT=3600             seconds a solution may take for a task
#   PUBLISH=1                write the result JSON into benchmark/results/db-benchmark (else into OUT)
#   MOLAP_JAVA_OPTS          the options of MOLAP's JVM instead of those chosen here
#   SPARK_MEMORY=64g         the driver memory of Spark (db-benchmark's script asks for 240g)
#   SPARK_JAVA_HOME          the JDK of Spark (default: a JDK 21 of sdkman)
#
# Needs: R with data.table, dplyr and collapse; uv; Postgres.app or PostgreSQL's packages (postgres/pg.sh); a JDK for
# MOLAP (java on PATH).
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
# on a Mac, with Photos' analysis, Time Machine and Spotlight paused (quiet-mac.sh; QUIET=0: not)
[[ "$(uname -s)" == Darwin && "${QUIET:-1}" != 0 ]] && exec "$here/../quiet-mac.sh" run "$BASH" "$here/$(basename "$0")" "$@"
root="$(cd "$here/../.." && pwd)"
build="$root/build/db-benchmark"
repo="$build/repo"
commit=8bcbaa3bd952a14a236b2fe42dc3c3aea486c6fd
ROWS="${ROWS:-1e7}"
TASKS="${TASKS:-groupby join}"
SOLUTIONS="${SOLUTIONS:-molap postgres pandas polars duckdb datafusion chdb spark dask datatable dplyr collapse}"
OUT="${OUT:-$build/run-$(date +%Y%m%d-%H%M%S)}"
TIMEOUT="${TIMEOUT:-3600}"
# GNU timeout (coreutils), else gtimeout, else perl: macOS has none of GNU's. alarm survives exec, and SIGALRM ends the
# command after TIMEOUT seconds.
if ! command -v timeout > /dev/null; then
  if command -v gtimeout > /dev/null; then
    timeout() { gtimeout "$@"; }
  else
    timeout() { local seconds=$1; shift; perl -e 'alarm shift; exec @ARGV or die "exec: $!"' "$seconds" "$@"; }
  fi
fi
SPARK_MEMORY="${SPARK_MEMORY:-64g}"
SPARK_JAVA_HOME="${SPARK_JAVA_HOME:-$HOME/.sdkman/candidates/java/21.0.12-tem}"
export MACHINE_TYPE="${MACHINE_TYPE:-local}"
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"
export CSV_TIME_FILE="$OUT/time.csv"
# where Polars and DataFusion may spill (db-benchmark's path.env points it at its own machine's disk)
export SPILL_DIR="${SPILL_DIR:-$build/spill}"
mkdir -p "$SPILL_DIR"
python="$here/.venv/bin/python"

log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/run.log"; }
# the load average of the last minute (macOS: sysctl, Linux: /proc)
load() { if [[ -r /proc/loadavg ]]; then awk '{print $1}' /proc/loadavg; else sysctl -n vm.loadavg | awk '{print $2}'; fi; }
. "$here/../molap-jvm.sh"
# sed in place, BSD's (macOS) or GNU's
sed_i() { if sed --version > /dev/null 2>&1; then sed -i "$@"; else sed -i '' "$@"; fi; }

# --- db-benchmark, its data, its patches ------------------------------------------------------------------------------
if [[ ! -d "$repo/.git" ]]; then
  log "cloning duckdblabs/db-benchmark"
  git clone -q https://github.com/duckdblabs/db-benchmark.git "$repo"
fi
if [[ "$(git -C "$repo" rev-parse HEAD)" != "$commit" ]]; then
  git -C "$repo" fetch -q --depth 1 origin "$commit" && git -C "$repo" checkout -q "$commit"
fi
mkdir -p "$repo/data"
groupby_data="G1_${ROWS}_1e2_0_0"
join_data="J1_${ROWS}_NA_0_0"
if [[ " $TASKS " == *" groupby "* && ! -f "$repo/data/$groupby_data.csv" ]]; then
  log "generating $groupby_data"
  (cd "$repo/data" && Rscript ../_data/groupby-datagen.R "$ROWS" 1e2 0 0)
fi
if [[ " $TASKS " == *" join "* && ! -f "$repo/data/$join_data.csv" ]]; then
  log "generating $join_data"
  (cd "$repo/data" && Rscript ../_data/join-datagen.R "$ROWS" 0 0 0)
fi
# The patches (README.md): the R packages from the library of R, not db-benchmark's own folders of them; Spark's
# driver memory within this machine's.
sed_i -E 's/, *lib\.loc *= *"[^"]*"//' "$repo"/datatable/*.R "$repo"/dplyr/*.R "$repo"/collapse/*.R
sed_i -E "s/mem_usage = \"240g\"/mem_usage = \"$SPARK_MEMORY\"/" "$repo"/spark/*.py

# --- the environments -------------------------------------------------------------------------------------------------
(cd "$here" && uv sync -q)
if [[ " $SOLUTIONS " == *" molap "* ]]; then
  log "building MOLAP's solution"
  (cd "$root" && ./gradlew -q :molap-benchmark-db:installDist) || { log "MOLAP's build failed"; exit 1; }
fi
if [[ " $SOLUTIONS " == *" postgres "* ]]; then
  "$here/postgres/pg.sh" init
  "$here/postgres/pg.sh" start
  trap '"$here/postgres/pg.sh" stop' EXIT
fi

{
  echo "date: $(date '+%Y-%m-%d %H:%M:%S %Z')"
  echo "machine: $("$here/../machine.sh")"
  echo "db-benchmark: $commit"
  echo "molap: $(git -C "$root" rev-parse --short HEAD)"
  echo "java: $(java -version 2>&1 | head -1)"
  echo "molap options: $molap_options"
  echo "molap notes: $molap_notes"
  echo "R: $(R --version | head -1)"
  echo "python: $("$python" --version)"
} > "$OUT/environment.txt"
[[ -f "$OUT/loads.csv" ]] || echo "solution,task,load_before,load_after,seconds,status" > "$OUT/loads.csv"   # kept when solutions are rerun into OUT

# --- the solutions, one at a time -------------------------------------------------------------------------------------
run() {
  local solution=$1 task=$2 data=$3
  local before; before=$(load)
  local start; start=$(date +%s)
  log "$solution $task $data (load $before)"
  local status=0
  case "$solution" in
    molap)
      JAVA_OPTS="$molap_options" MOLAP_GIT="$(git -C "$root" rev-parse --short HEAD)" \
        timeout "$TIMEOUT" "$here/jvm/build/install/molap-db-benchmark/bin/molap-db-benchmark" "$task" "$data" "$repo/data" "$CSV_TIME_FILE" \
        > "$OUT/$solution-$task.log" 2>&1 || status=$?
      ;;
    postgres)
      timeout "$TIMEOUT" "$python" "$here/postgres/postgres.py" "$task" "$data" "$repo/data" "$CSV_TIME_FILE" \
        > "$OUT/$solution-$task.log" 2>&1 || status=$?
      ;;
    datatable | dplyr | collapse)
      (cd "$repo" && SRC_DATANAME="$data" timeout "$TIMEOUT" Rscript "$solution/$task-$solution.R") \
        > "$OUT/$solution-$task.log" 2>&1 || status=$?
      ;;
    dask)
      (cd "$repo" && SRC_DATANAME="$data" PYTHONPATH="$repo/_helpers:$repo/dask" timeout "$TIMEOUT" "$python" "dask/${task}_dask.py") \
        > "$OUT/$solution-$task.log" 2>&1 || status=$?
      ;;
    spark)
      (cd "$repo" && SRC_DATANAME="$data" JAVA_HOME="$SPARK_JAVA_HOME" timeout "$TIMEOUT" "$python" "spark/$task-spark.py") \
        > "$OUT/$solution-$task.log" 2>&1 || status=$?
      ;;
    *)
      (cd "$repo" && SRC_DATANAME="$data" timeout "$TIMEOUT" "$python" "$solution/$task-$solution.py") \
        > "$OUT/$solution-$task.log" 2>&1 || status=$?
      ;;
  esac
  local after; after=$(load)
  local seconds=$(( $(date +%s) - start ))
  echo "$solution,$task,$before,$after,$seconds,$status" >> "$OUT/loads.csv"
  if [[ $status != 0 ]]; then log "  $solution $task failed ($status), see $OUT/$solution-$task.log"; tail -3 "$OUT/$solution-$task.log" | tee -a "$OUT/run.log"; fi
  log "  done in ${seconds}s (load $after)"
}

for task in $TASKS; do
  data=$([[ $task == groupby ]] && echo "$groupby_data" || echo "$join_data")
  for solution in $SOLUTIONS; do
    run "$solution" "$task" "$data"
  done
done

# --- the report -------------------------------------------------------------------------------------------------------
target="$OUT/json"
[[ "${PUBLISH:-}" == 1 ]] && target="$root/benchmark/results/db-benchmark"
"$python" "$here/report.py" "$CSV_TIME_FILE" --out "$target" --environment "$OUT/environment.txt" --loads "$OUT/loads.csv" | tee "$OUT/report.md"
log "results in $OUT"
