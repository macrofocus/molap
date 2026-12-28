#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# The memory the same million rows take in MOLAP, Kotlin DataFrame, pandas, Polars and DuckDB, each library alone in a
# process: about two minutes; the results in benchmark/results/memory/memory.json, which the website shows.
#
#   benchmark/memory/run.sh [OUT]          (OUT: build/memory-benchmark by default)
#
# Needs uv for Python.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
out="$(mkdir -p "${1:-$root/build/memory-benchmark}" && cd "${1:-$root/build/memory-benchmark}" && pwd)"

cd "$root"
echo "== the data set"
DATAFRAME_BENCHMARK_OUT="$out" DATAFRAME_BENCHMARK_DATASET_ONLY=1 ./gradlew :molap-benchmark-kotlin-dataframe:test --tests '*DataFrameComparisonBenchmark*' --rerun -q
echo "== MOLAP and Kotlin DataFrame (JVM)"
MEMORY_BENCHMARK=1 MEMORY_OUT="$out" ./gradlew :molap-benchmark-kotlin-dataframe:test --tests '*MemoryBenchmark*' --rerun -q
echo "== pandas, Polars and DuckDB (Python)"
uv run --quiet "$here/memory_benchmark.py" "$out"
mkdir -p "$root/benchmark/results/memory"
cp "$out/memory.json" "$root/benchmark/results/memory/memory.json"
