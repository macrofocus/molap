#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# The machine the benchmarks run on, in one line for their results: processor, cores, memory, operating system, e.g.
#   Apple M1 Ultra, 20 cores, 128 GB, macOS 26.6.2
#   2 × Intel(R) Xeon(R) Gold 6348 CPU @ 2.60GHz, 56 cores (112 threads), 4025 GB, Ubuntu 26.04.1 LTS
#
#   benchmark/machine.sh
set -euo pipefail

case "$(uname -s)" in
  Darwin)
    echo "$(sysctl -n machdep.cpu.brand_string), $(sysctl -n hw.ncpu) cores, $(( $(sysctl -n hw.memsize) / 1073741824 )) GB, macOS $(sw_vers -productVersion)"
    ;;
  Linux)
    field() { LC_ALL=C lscpu | sed -n "s/^$1: *//p" | head -1; }
    cpu="$(field 'Model name')"
    sockets="$(field 'Socket(s)')"
    cores=$(( ${sockets:-1} * $(field 'Core(s) per socket') ))
    threads="$(nproc --all)"
    [[ "${sockets:-1}" -gt 1 ]] && cpu="$sockets × $cpu"
    cpus="$cores cores"
    [[ "$threads" != "$cores" ]] && cpus="$cores cores ($threads threads)"
    memory=$(( $(awk '/^MemTotal:/ {print $2}' /proc/meminfo) / 1048576 ))
    os="$(. /etc/os-release && echo "${PRETTY_NAME:-Linux}")"
    echo "$cpu, $cpus, $memory GB, $os"
    ;;
  *)
    echo "$(uname -m), $(uname -sr)"
    ;;
esac
