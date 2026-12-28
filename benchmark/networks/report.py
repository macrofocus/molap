# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The table of the times of the networks benchmark (README.md), in milliseconds. Stops if a result differs between the platforms."""
import datetime
import pathlib
import sys

NAMES = [("jvm", "JVM"), ("jvm1", "JVM, 1 processor"), ("native", "native"), ("native1", "native, 1 processor"), ("wasm", "Wasm"), ("js", "JavaScript"), ("igraph", "igraph")]
SUMS = {"PageRank", "Triangles and clustering"}
folder = pathlib.Path(sys.argv[1])
runs = {}
for key, _ in NAMES:
    path = folder / f"{key}.txt"
    if path.exists():
        runs[key] = {f[0]: (float(f[1]), f[2]) for f in (line.split("\t") for line in path.read_text().splitlines()) if len(f) == 3}
checks = {}
operations = next(iter(runs.values())).keys()
for key, results in runs.items():
    if results.keys() != operations:
        sys.exit(f"Not the same operations on {key}: {sorted(results.keys() ^ operations)}")
    for operation, (_, check) in results.items():
        if not check and key != "igraph":
            sys.exit(f"{operation}: no check on {key}")
        if check:
            first = checks.setdefault(operation, float(check))
            # sums are added up in pieces on several processors: their last digits can differ; the others tell whether all is the same
            # NaN is within no limit
            if not abs(float(check) - first) <= (1e-9 * abs(first) if operation in SUMS else 0):
                sys.exit(f"{operation}: {check} on {key}, {first} before")
names = [(k, n) for k, n in NAMES if k in runs]
print(f"Times in milliseconds, {datetime.date.today()}\n")
print("| Operation | " + " | ".join(n for _, n in names) + " |")
print("|---|" + "---:|" * len(names))
for operation in operations:
    times = [runs[k].get(operation) for k, _ in names]
    print(f"| {operation} | " + " | ".join("–" if t is None else f"{t[0]:,.0f}" if t[0] >= 10 else f"{t[0]:.1f}" for t in times) + " |")
