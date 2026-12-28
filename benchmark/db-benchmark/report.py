#!/usr/bin/env python3
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The results of the db-benchmark (benchmark/db-benchmark/run.sh), of the time-series benchmark
(benchmark/timeseries/run.sh, task timeseries) and of the raster benchmark (benchmark/raster/run.sh, task
raster), as the MOLAP website reads them.

Reads a time.csv in db-benchmark's format (every solution's rows) and writes, per task and dataset,
<out>/<task>-<data>.json (the format in README.md), then prints the times of run 1 as a Markdown table.

    python report.py <time.csv> --out <dir> [--environment environment.txt] [--loads loads.csv]

The check values (chk) of each question are compared across the solutions: a solution whose values differ from those
of most solutions by more than a relative 1e-6 (they are sums of floats, rounded to 3 decimals, summed in different
orders; DuckDB holds v3 as a 32-bit float) is listed in chk_mismatch. Of two solutions, both are listed when
they differ.
"""

import argparse
import csv
import json
import math
import os
from collections import OrderedDict

SOLUTIONS = OrderedDict([
    ("molap", ("MOLAP", "Kotlin (JVM)")),
    ("postgres", ("PostgreSQL", "SQL")),
    ("pandas", ("pandas", "Python")),
    ("polars", ("Polars", "Python")),
    ("duckdb", ("DuckDB", "Python (SQL)")),
    ("datafusion", ("DataFusion", "Python")),
    ("chdb", ("chDB (ClickHouse)", "Python (SQL)")),
    ("spark", ("Spark", "Python (PySpark)")),
    ("dask", ("Dask", "Python")),
    ("datatable", ("data.table", "R")),
    ("dplyr", ("dplyr", "R")),
    ("collapse", ("collapse", "R")),
    ("kotlin-dataframe", ("Kotlin DataFrame", "Kotlin (JVM)")),
    ("postgis", ("PostGIS", "SQL")),
    ("terra", ("terra", "R")),
    ("python", ("rioxarray/xarray", "Python")),
])

# what db-benchmark's own scripts do differently, said next to their times
CAVEATS = {
    ("chdb", "groupby"): "its median is ClickHouse's median, an approximate quantile: the check value of q6 differs",
    ("datafusion", "groupby"): "db-benchmark's DataFusion script writes only the first check value of each answer",
    ("datafusion", "join"): "db-benchmark's DataFusion script writes only the first check value of each answer",
    ("spark", "groupby"): "db-benchmark's Spark script does not answer q6 (the median)",
    ("datatable", "timeseries"): "the exponentially weighted mean with base R's recursive filter (stats::filter), data.table having none",
    ("postgis", "raster"): "the block means by ST_Tile and ST_SummaryStats, ST_Rescale having no average",
    ("terra", "raster"): "the zones by exactextractr",
    ("python", "raster"): "the zones by exactextract, on band 1 as a GDAL dataset in memory (on the xarray, 5 times slower)",
}

# the questions a solution cannot answer, and why
UNSUPPORTED = {
    ("duckdb", "ewm mean span 20 by id"): "not supported: DuckDB has no exponentially weighted mean",
}

QUESTIONS = {
    "groupby": ["sum v1 by id1", "sum v1 by id1:id2", "sum v1 mean v3 by id3", "mean v1:v3 by id4", "sum v1:v3 by id6",
                "median v3 sd v3 by id4 id5", "max v1 - min v2 by id3", "largest two v3 by id6",
                "regression v1 v2 by id2 id4", "sum v3 count by id1:id6"],
    "join": ["small inner on int", "medium inner on int", "medium outer on int", "medium inner on factor",
             "big inner on int"],
    "timeseries": ["diff price by id", "rolling mean 100 rows by id", "rolling sum 1 hour by id", "ewm mean span 20 by id",
                   "resample 1 hour ohlcv by id", "asof join quotes by id"],
    "raster": ["summary statistics", "map algebra normalized difference", "reclassify into 5 classes", "block means 10x10",
               "zonal statistics 10k zones", "values at 1M points"],
}

SOURCES = {"timeseries": "benchmark/timeseries (run.sh)", "raster": "benchmark/raster (run.sh)"}

SIZES = {"1e7": "0.5 GB", "1e8": "5 GB", "1e9": "50 GB"}
TOLERANCE = 1e-6


def parse_chk(text):
    values = []
    for part in text.split(";"):
        try:
            values.append(float(part))
        except ValueError:
            values.append(float("nan"))
    return values


def same(a, b):
    if min(len(a), len(b)) == 0:
        return len(a) == len(b)
    # a script that writes fewer check values than the others (DataFusion's writes only the first) is compared on those
    for x, y in zip(a, b):
        if math.isnan(x) and math.isnan(y):
            continue
        if not math.isclose(x, y, rel_tol=TOLERANCE, abs_tol=1e-3):
            return False
    return True


def mismatches(checks):
    """The solutions whose check values differ from those most solutions agree on; of two, both when they differ."""
    if len(checks) == 2:
        a, b = checks.values()
        return [] if same(a, b) else sorted(checks)
    if len(checks) < 3:
        return []
    best = max(checks.values(), key=lambda v: sum(same(v, w) for w in checks.values()))
    agreeing = sum(same(best, w) for w in checks.values())
    if agreeing * 2 <= len(checks):
        return []  # no majority: nothing to say
    return sorted(s for s, v in checks.items() if not same(best, v))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("time_csv")
    parser.add_argument("--out", required=True)
    parser.add_argument("--environment")
    parser.add_argument("--loads")
    args = parser.parse_args()

    rows = list(csv.DictReader(open(args.time_csv)))
    for r in rows:  # db-benchmark's data.table scripts write the name of the package, its folder is datatable
        r["solution"] = {"data.table": "datatable"}.get(r["solution"], r["solution"])
    environment = {}
    if args.environment and os.path.exists(args.environment):
        for line in open(args.environment):
            key, _, value = line.partition(":")
            environment[key.strip()] = value.strip()
    loads = {}
    if args.loads and os.path.exists(args.loads):
        for r in csv.DictReader(open(args.loads)):
            loads[(r["solution"], r["task"])] = r

    os.makedirs(args.out, exist_ok=True)
    for (task, data) in OrderedDict.fromkeys((r["task"], r["data"]) for r in rows):
        mine = [r for r in rows if r["task"] == task and r["data"] == data]
        present = [s for s in SOLUTIONS if any(r["solution"] == s for r in mine)]
        failed = [s for (s, t), r in loads.items() if t == task and r["status"] != "0"]
        ids = present + [s for s in failed if s not in present and s in SOLUTIONS]
        solutions = []
        for s in ids:
            name, language = SOLUTIONS[s]
            version = next((r["version"] for r in mine if r["solution"] == s), "")
            entry = {"id": s, "name": name, "language": language, "version": version}
            l = loads.get((s, task))
            notes = [CAVEATS[(s, task)]] if (s, task) in CAVEATS else []
            if s == "molap" and environment.get("molap notes"):
                notes.append(environment["molap notes"])
            if l:
                notes.append(f"load average {l['load_before']} before, {l['load_after']} after")
            if notes:
                entry["notes"] = "; ".join(notes)
            solutions.append(entry)
        questions = []
        names = [q for q in QUESTIONS.get(task, []) if any(r["question"] == q for r in mine)] or \
            list(OrderedDict.fromkeys(r["question"] for r in mine))
        for i, q in enumerate(names):
            times, errors, checks, out_rows = {}, {}, {}, {}
            for s in ids:
                runs = {int(r["run"]): r for r in mine if r["solution"] == s and r["question"] == q}
                if 1 in runs and runs[1]["time_sec"] not in ("", "NA"):
                    times[s] = [float(runs[k]["time_sec"]) for k in (1, 2) if k in runs and runs[k]["time_sec"] not in ("", "NA")]
                    checks[s] = parse_chk(runs[max(runs)]["chk"])
                    out_rows[s] = int(float(runs[1]["out_rows"]))
                else:
                    l = loads.get((s, task))
                    if (s, q) in UNSUPPORTED:
                        errors[s] = UNSUPPORTED[(s, q)]
                    elif l and l["status"] == "124":
                        errors[s] = f"timed out (after {l['seconds']} s for the task)"
                    elif l and l["status"] != "0":
                        errors[s] = f"failed (exit status {l['status']})"
                    else:
                        errors[s] = "not run"
            question = {"name": q, "level": "advanced" if task == "groupby" and i >= 5 else "basic",
                        "out_rows": max(set(out_rows.values()), key=list(out_rows.values()).count) if out_rows else 0,
                        "times": times}
            if errors:
                question["errors"] = errors
            bad = mismatches(checks)
            if bad:
                question["chk_mismatch"] = bad
            questions.append(question)
        n = data.split("_")[1]
        load_notes = "; ".join(f"{SOLUTIONS[s][0]} {loads[(s, task)]['load_before']}→{loads[(s, task)]['load_after']}"
                               for s in ids if (s, task) in loads)
        result = OrderedDict([
            ("task", task),
            ("data", data),
            ("rows", int(float(n))),
            ("size", environment.get("size") or SIZES.get(n, "")),
            ("machine", environment.get("machine", "")),
            ("date", environment.get("date", "")[:10]),
            ("source", SOURCES.get(task, "benchmark/db-benchmark (run.sh)")),
            ("notes", (f"{environment.get('notes', '')} " if task in SOURCES else
                       f"duckdblabs/db-benchmark {environment.get('db-benchmark', '')[:7]}, its data and solution scripts "
                       f"run one after another on one machine, MOLAP and PostgreSQL added. ") +
                      f"Load average (1 min) before → after each solution: {load_notes}." if load_notes else ""),
            ("solutions", solutions),
            ("questions", questions),
        ])
        path = os.path.join(args.out, f"{task}-{data}.json")
        with open(path, "w") as f:
            json.dump(result, f, indent=2, ensure_ascii=False)
            f.write("\n")

        # the Markdown table: run 1, seconds
        print(f"\n## {task} {data} (run 1, seconds)\n")
        print("| Question | " + " | ".join(SOLUTIONS[s][0] for s in ids) + " |")
        print("|---|" + "---:|" * len(ids))
        for q in questions:
            cells = []
            for s in ids:
                if s in q["times"]:
                    cells.append(f"{q['times'][s][0]:.3f}" + (" ⚠" if s in q.get("chk_mismatch", []) else ""))
                else:
                    cells.append(q.get("errors", {}).get(s, ""))
            print(f"| {q['name']} | " + " | ".join(cells) + " |")
        totals = []
        for s in ids:
            done = [q["times"][s][0] for q in questions if s in q["times"]]
            totals.append(f"{sum(done):.2f} ({len(done)}/{len(questions)})")
        print("| **total** | " + " | ".join(totals) + " |")
        print(f"\nwritten {path}")


if __name__ == "__main__":
    main()
