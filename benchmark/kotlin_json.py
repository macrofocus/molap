#!/usr/bin/env python3
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The Kotlin comparison (benchmark/run.sh: DataFrameComparisonBenchmark, pandas and Polars on the same rows) as
the files of the benchmarks page: results/languages/kotlin-dataframe.json, kotlin-pandas.json and kotlin-polars.json.

    python3 benchmark/kotlin_json.py OUT [OUT …]

Each OUT is a directory run.sh wrote (results-all.csv, environment-*.txt); with several, each time is the median of
theirs (other work on the machine moves single operations by up to 2× between runs). The first OUT's raw results are
copied to results/<date>/.
"""
from __future__ import annotations

import csv
import datetime
import json
import os
import platform
import re
import shutil
import statistics
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
RESULTS = HERE / "results"

# Not charted: the cached repeats and the retained heap (not times of an operation), the pyarrow engine (no MOLAP
# counterpart); against pandas and Polars also MOLAP's own variants of an operation already charted (its unboxed reads,
# the lambdas where a column expression is charted), which Python times with the same code as the charted one.
LEFT_OUT = {"sum of a column (both cached)", "group by again (MOLAP views cached)", "retained heap (MB)",
            "parse CSV (200000 rows, pyarrow engine)"}
LEFT_OUT_PYTHON = LEFT_OUT | {"read every cell unboxed (MOLAP DoubleColumn)", "read every cell unboxed (TypedColumn.getDouble)",
                              "join with a condition (10000 rows × 100 ranges, lambda)",
                              "update where value > 0.5 (lambda of the row and value), sum it",
                              "sum across value and qty per row (rowSum in a row lambda)"}


def sig3(v: float) -> float:
    """Three significant digits, whole milliseconds from 1,000 ms."""
    return float(round(v)) if v >= 1000 else float(f"{v:.3g}")


def environment(out: Path, name: str) -> str:
    path = out / f"environment-{name}.txt"
    return path.read_text().strip() if path.exists() else ""


def main() -> None:
    outs = [Path(a) for a in sys.argv[1:]]
    if not outs:
        sys.exit(__doc__)
    tables = [{r["operation"]: r for r in csv.DictReader(open(o / "results-all.csv")) if r["section"] == "tabular"} for o in outs]
    operations = list(tables[0])

    def median(op: str, column: str) -> float | None:
        values = [float(t[op][column]) for t in tables if op in t and t[op].get(column)]
        return statistics.median(values) if values else None

    jvm = environment(outs[0], "jvm")
    pandas_env = environment(outs[0], "pandas")
    polars_env = environment(outs[0], "polars")
    java = re.search(r"JVM ([\d.]+)", jvm)
    python = re.search(r"Python ([\d.]+)", pandas_env)
    pandas = re.search(r"pandas ([\d.]+)", pandas_env)
    numpy = re.search(r"numpy ([\d.]+)", pandas_env)
    polars = re.search(r"polars ([\d.]+)", polars_env)
    kdf = re.search(r"Kotlin DataFrame ([\d.]+)", jvm)
    gradle = (HERE / "kotlin-dataframe/build.gradle.kts").read_text()  # the version DataFrameComparisonBenchmark runs
    kdf_version = kdf.group(1) if kdf else re.search(r"org\.jetbrains\.kotlinx:dataframe:([\w.-]+)", gradle).group(1)
    date = datetime.date.today().isoformat()
    try:
        os_version = subprocess.run(["sw_vers", "-productVersion"], capture_output=True, text=True).stdout.strip()
    except OSError:
        os_version = platform.release()
    known = f"Apple M1 Ultra (20 cores), 128 GB, macOS {os_version}"
    cores = "20 cores"
    if platform.system() != "Darwin":
        known = subprocess.run([str(HERE / "machine.sh")], capture_output=True, text=True, check=True).stdout.strip()
        cores = f"{os.cpu_count()} processors"
    machine = (f"{known}; JetBrains Runtime {java.group(1) if java else '?'}, "
               f"8 GB heap; Python {python.group(1) if python else '?'}")
    runs = "the median of three runs of the whole benchmark" if len(outs) == 3 else \
        f"the median of {len(outs)} runs of the whole benchmark" if len(outs) > 1 else "one run of the whole benchmark"
    molap = (f"MOLAP's column store (ColumnStoreDataFrame) on the JVM, from Kotlin; id: Int, category: String (1,000 values), "
             f"value: Double, qty: Int, read from the same dataset.csv. MOLAP: each operation warmed up, then the median of 3 to 7 "
             f"runs, and for this file {runs} (other work on the machine moves single operations by up to 2x between runs). "
             f"MOLAP runs its group-bys and joins of 131,072 rows or more on the JVM's threads, as well as parsing and writing "
             f"CSV; its other kernels on one thread.")
    source = (f"benchmark/run.sh (DataFrameComparisonBenchmark in molap-benchmark-kotlin-dataframe, python_benchmark.py tabular and "
              f"polars); raw results in benchmark/results/{date}")
    files = {
        "kotlin-dataframe": (f"Kotlin DataFrame {kdf_version}", "Kotlin: MOLAP vs Kotlin DataFrame", "kotlin_dataframe_ms", None,
                             f"Kotlin DataFrame {kdf_version} in the same JVM, the same operations through its API (row lambdas "
                             f"where it has no column operation)."),
        "kotlin-pandas": ("pandas", "Kotlin: MOLAP vs pandas (Python)", "pandas_ms", None,
                          f"pandas {pandas.group(1) if pandas else '?'} (NumPy {numpy.group(1) if numpy else '?'}) on one thread, "
                          f"vectorised where pandas can be (apply(axis=1) only where the operation is a row lambda)."),
        "kotlin-polars": ("Polars", "Kotlin: MOLAP vs Polars (Python)", "polars_ms", "polars_1t_ms",
                          f"Polars {polars.group(1) if polars else '?'} from Python on all {cores}, its eager API as it is meant "
                          f"to be used (expressions; map_rows only where the operation is a row lambda); polars_one_thread_ms with "
                          f"POLARS_MAX_THREADS=1. Results checked against NumPy and pandas."),
    }
    for file, (library, title, column, one_thread, notes) in files.items():
        ops = []
        for op in operations:
            if op in (LEFT_OUT if file == "kotlin-dataframe" else LEFT_OUT_PYTHON):
                continue
            m, o = median(op, "molap_store_ms"), median(op, column)
            if not m or not o:
                continue
            entry = {"name": op, "molap_ms": sig3(m), "other_ms": sig3(o)}
            if one_thread and (t := median(op, one_thread)):
                entry["polars_one_thread_ms"] = sig3(t)
            ops.append(entry)
        doc = {"language": "Kotlin", "library": library, "machine": machine, "date": date, "rows": 1000000, "title": title,
               "source": source, "notes": f"{molap} {notes}", "operations": ops}
        (RESULTS / "languages" / f"{file}.json").write_text(json.dumps(doc, indent=1, ensure_ascii=False) + "\n")
        print(f"{file}.json: {len(ops)} operations")
    raw = RESULTS / date
    raw.mkdir(exist_ok=True)
    for f in outs[0].iterdir():
        if f.name.startswith(("results", "environment")) and f.suffix in (".csv", ".txt", ".md"):
            shutil.copy(f, raw / f.name)
    if len(outs) > 1:
        with open(raw / "results-all.csv", "w", newline="") as fh:  # the medians, as the files of the page
            first = csv.DictReader(open(outs[0] / "results-all.csv"))
            w = csv.DictWriter(fh, fieldnames=first.fieldnames, lineterminator="\n")
            w.writeheader()
            for r in first:
                if r["section"] == "tabular":
                    r = {k: (f"{median(r['operation'], k):.4f}" if k.endswith("_ms") and median(r["operation"], k) is not None else v)
                         for k, v in r.items()}
                w.writerow(r)
    print(f"raw results in {raw}")


if __name__ == "__main__":
    main()
