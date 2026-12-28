#!/bin/bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Runs the networks benchmark (README.md) on every platform, one after the other, and writes the table of the times to
# benchmark/results/networks/networks.md, the numbers as they come to build/networks-benchmark.
#   PLATFORMS="jvm native js wasm igraph"   which ones; jvm1 and native1 are on one processor
#   PYTHON=python3                          a Python with igraph
set -eo pipefail
cd "$(dirname "$0")/../.."
OUT=build/networks-benchmark
mkdir -p $OUT benchmark/results/networks
# nothing of another run
rm -f $OUT/*.txt
PLATFORMS=${PLATFORMS:-jvm native jvm1 native1 wasm js igraph}
./gradlew -q -PnativeEnabled=true :molap-benchmark-networks:installJvmDist :molap-benchmark-networks:linkReleaseExecutableMacosArm64
B=benchmark/networks/build
JVM=$B/install/molap-networks-benchmark-jvm/bin/molap-networks-benchmark
NATIVE=$B/bin/macosArm64/releaseExecutable/molap-benchmark-networks.kexe
for p in $PLATFORMS; do
  echo "== $p"
  case $p in
    jvm) JAVA_OPTS="-Xmx8g" $JVM ;;
    jvm1) JAVA_OPTS="-Xmx8g -XX:ActiveProcessorCount=1" $JVM ;;
    native) $NATIVE ;;
    native1) MOLAP_NUM_THREADS=1 $NATIVE ;;
    # through Gradle, which gives them their packages
    js) ./gradlew -q :molap-benchmark-networks:jsNodeProductionRun ;;
    wasm) ./gradlew -q :molap-benchmark-networks:wasmJsNodeProductionRun ;;
    igraph) ${PYTHON:-python3} benchmark/networks/igraph_benchmark.py ;;
    *) echo "No platform $p" >&2; exit 1 ;;
  esac | tee $OUT/$p.txt
done
python3 benchmark/networks/report.py $OUT > $OUT/networks.md
mv $OUT/networks.md benchmark/results/networks/networks.md
cat benchmark/results/networks/networks.md
