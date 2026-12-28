#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# The common benchmark of every language (README.md), one language after the other: builds what they need (libmolap,
# the npm package, the harnesses), then runs each, writing benchmark/results/languages/<language>-<library>.json.
#
#   benchmark/languages/run-all.sh                 # every language
#   LANGS="rust python" benchmark/languages/run-all.sh
#   SKIP_SETUP=1 …                                       # what was built and installed kept
#
# The Python libraries are pinned (PANDAS, POLARS, NUMPY) and installed with MOLAP's binding into
# build/language-benchmark/pyenv; MOLAP's R package into build/language-benchmark/rlib. Needs the toolchains of the
# languages (node, uv, R with dplyr, readr, data.table and jsonlite, cargo, swift, dotnet, dart, mix). The load average
# before and after each language goes to build/language-benchmark/loads.csv: other work on the machine slows most the
# libraries that use many threads.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
# on a Mac, with Photos' analysis, Time Machine and Spotlight paused (quiet-mac.sh; QUIET=0: not)
[[ "$(uname -s)" == Darwin && "${QUIET:-1}" != 0 ]] && exec "$here/../quiet-mac.sh" run "$BASH" "$here/$(basename "$0")" "$@"
root="$(cd "$here/../.." && pwd)"
env="$root/build/language-benchmark"
LANGS="${LANGS:-java scala javascript wasm python r rust swift csharp dart elixir}"
PANDAS="${PANDAS:-3.1.2}"
POLARS="${POLARS:-2.2.0}"
NUMPY="${NUMPY:-2.5.5}"
mkdir -p "$env"
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$env/run.log"; }
load() { if [[ -r /proc/loadavg ]]; then awk '{print $1}' /proc/loadavg; else sysctl -n vm.loadavg | awk '{print $2}'; fi; }
# The target of libmolap, and on Linux the machine as the results name it (the harnesses ask macOS themselves).
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) target=LinuxX64 ;;
  Linux-aarch64) target=LinuxArm64 ;;
  *) target=MacosArm64 ;;
esac
if [[ "$target" != MacosArm64 ]]; then
  export MOLAP_BENCHMARK_TARGET="$(echo "${target:0:1}" | tr '[:upper:]' '[:lower:]')${target:1}"
  export MOLAP_BENCHMARK_MACHINE="${MOLAP_BENCHMARK_MACHINE:-$("$here/../machine.sh")}"
  LANGS=" $LANGS "; LANGS="${LANGS/ swift / }"   # TabularData is a library of macOS
fi
wants() { [[ " $LANGS " == *" $1 "* ]]; }

if [[ ! -f "$root/build/dataframe-benchmark/dataset.csv" ]]; then
  log "writing the dataset"
  python3 "$here/make_dataset.py"
fi

if [[ "${SKIP_SETUP:-}" != 1 ]]; then
  log "building libmolap, the npm package and the JVM harnesses"
  (cd "$root" && ./gradlew -q :molap-api:linkReleaseShared$target :molap-api:jsNodeProductionLibraryDistribution \
    :molap-benchmark-java:classes :molap-benchmark-scala:classes -PnativeEnabled=true) || { log "the build failed"; exit 1; }
  if wants python; then
    log "the Python environment (pandas $PANDAS, Polars $POLARS, NumPy $NUMPY, MOLAP's binding)"
    [[ -x "$env/pyenv/bin/python" ]] || uv venv -q --python 3.14 "$env/pyenv"
    uv pip install -q --python "$env/pyenv/bin/python" "pandas==$PANDAS" "polars==$POLARS" "numpy==$NUMPY"
    uv pip install -q --python "$env/pyenv/bin/python" -e "$root/bindings/python"
  fi
  if wants r; then
    log "MOLAP's R package"
    mkdir -p "$env/rlib"
    # with the library built above, as the other languages, and linked again (else a libmolap.a or a molap.so built before)
    MOLAP_LIB="$(ls "$root/api/build/bin/$(tr '[:upper:]' '[:lower:]' <<< "${target:0:1}")${target:1}/releaseShared"/libmolap.{dylib,so} 2>/dev/null)" MOLAP_INCLUDE="$root/api/include" \
      R CMD INSTALL --preclean --no-test-load -l "$env/rlib" "$root/bindings/r" > "$env/r-install.log" 2>&1 || { log "R CMD INSTALL failed, see $env/r-install.log"; exit 1; }
  fi
  wants javascript && (cd "$here/javascript" && npm install --silent)
  wants wasm && (cd "$here/wasm/duckdb" && npm install --silent)
  wants rust && (cd "$here/rust" && cargo build --release -q)
  wants swift && (cd "$here/swift/MOLAPBenchmark" && swift build -c release -q)
  wants csharp && (cd "$here/csharp" && dotnet build -c Release -v q -nologo > /dev/null)
  wants dart && (cd "$here/dart" && dart pub get > /dev/null)
  wants elixir && (cd "$here/elixir" && MIX_ENV=prod mix deps.get > /dev/null && MIX_ENV=prod mix compile > /dev/null)
fi

[[ -f "$env/loads.csv" ]] || echo "language,load_before,load_after,seconds,status" > "$env/loads.csv"
run() {
  local language=$1; shift
  local before; before=$(load)
  local start; start=$(date +%s)
  log "$language (load $before)"
  local status=0
  ("$@") > "$env/$language.log" 2>&1 || status=$?
  local after; after=$(load)
  echo "$language,$before,$after,$(( $(date +%s) - start )),$status" >> "$env/loads.csv"
  if [[ $status != 0 ]]; then log "  $language failed ($status), see $env/$language.log"; tail -3 "$env/$language.log" | tee -a "$env/run.log"; fi
  log "  done in $(( $(date +%s) - start ))s (load $after)"
}

for language in $LANGS; do
  case "$language" in
    java) run java bash -c "cd '$root' && ./gradlew -q :molap-benchmark-java:run" ;;
    scala) run scala bash -c "cd '$root' && ./gradlew -q :molap-benchmark-scala:bench" ;;
    javascript) run javascript bash -c "cd '$here/javascript' && npm run --silent bench" ;;
    wasm) run wasm bash -c "cd '$root' && ./gradlew -q :molap-benchmark-wasm:bench" ;;
    python) run python "$env/pyenv/bin/python" "$here/python/bench.py" ;;
    r) run r env R_LIBS="$env/rlib" Rscript "$here/r/bench.R" ;;
    rust) run rust bash -c "cd '$here/rust' && cargo run --release -q" ;;
    swift) run swift bash -c "cd '$here/swift/MOLAPBenchmark' && swift run -c release -q" ;;
    csharp) run csharp bash -c "cd '$here/csharp' && dotnet run -c Release" ;;
    dart) run dart bash -c "cd '$here/dart' && dart run bin/bench.dart" ;;
    elixir) run elixir bash -c "cd '$here/elixir' && MIX_ENV=prod mix run bench.exs" ;;
    *) log "unknown language $language" ;;
  esac
done
log "results in benchmark/results/languages"
