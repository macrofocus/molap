# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# The JVM MOLAP's benchmarks run on, for the run.sh of db-benchmark, timeseries and raster (sourced): sets
# molap_options, its options ($MOLAP_JAVA_OPTS if given), and molap_notes, what the published results say of them.

# the processors with memory of their own (NUMA nodes): Linux tells them, 1 elsewhere
memory_nodes() {
  local node count=0
  for node in /sys/devices/system/node/node[0-9]*; do
    [[ -n "$(cat "$node/cpulist" 2> /dev/null)" ]] && awk '/MemTotal/ { exit !($4 > 0) }' "$node/meminfo" && count=$((count + 1))
  done
  echo $((count > 1 ? count : 1))
}

# On a machine of several processors with memory of their own, the heap is shared out among them (UseNUMA), each thread
# allocating in its processor's: else where the heap is differs from one process to the next, and the times with it
# (db-benchmark's joins 0.57 to 0.97 s on two Xeons, 0.51 to 0.55 s so; the time series a tenth faster).
molap_options="${MOLAP_JAVA_OPTS:-}"
molap_notes=""
if [[ -z "$molap_options" ]]; then
  molap_options="-Xms48g -Xmx48g -XX:+UseParallelGC -XX:+AlwaysPreTouch"
  nodes=$(memory_nodes)
  if [[ $nodes -gt 1 ]]; then
    molap_options="$molap_options -XX:+UseNUMA"
    molap_notes="JVM option -XX:+UseNUMA, the machine having $nodes NUMA nodes"
  fi
fi
