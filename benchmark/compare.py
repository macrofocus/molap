#!/usr/bin/env python3
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The benchmarks across platforms: MOLAP on each (the JVM, Node.js, the C library through each language) and every
library on the twelve operations of the common benchmark (languages/README.md), ranked, with the db-benchmark's ranking.

    python3 benchmark/compare.py          # writes benchmark/results/comparison.md and comparison.json
    python3 benchmark/compare.py benchmark/results/linux-x86_64    # the same for the results on Linux

Reads benchmark/results/languages/<language>-<library>.json and results/db-benchmark/*.json. Each file times MOLAP
and one library in the same run; the libraries of different files were timed in different runs (the load of the machine
at the time is in each file's notes). Overall: the geometric mean of the times of the twelve operations, which weighs a
2× on a 3 ms operation as much as a 2× on a 300 ms one.
"""
from __future__ import annotations

import json
import math
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
RESULTS = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else HERE / "results"

OPERATIONS = ["Read CSV", "Filter", "Computed column", "Sort by value", "Sort by category", "Group by, sum",
              "Group by, 3 aggregates", "Join", "Filter, group by", "Unique", "Value counts", "Write CSV"]

# MOLAP's platform in each file: the files of one binding share MOLAP's times (it is timed once per run).
PLATFORMS = [
    # (key, label, runtime, files)
    ("jvm-java", "JVM, from Java", "JVM", ["java-tablesaw"]),
    ("jvm-scala", "JVM, from Scala", "JVM", ["scala-spark"]),
    ("node", "Node.js, Kotlin/JS", "JavaScript", ["javascript-arquero", "javascript-danfo", "javascript-polars"]),
    # MOLAP compiled to WebAssembly against DuckDB-Wasm, and against MOLAP compiled to JavaScript (MOLAP on both sides)
    ("wasm", "Node.js, Kotlin/Wasm", "WebAssembly", ["wasm-duckdb", "wasm-kotlin-js"]),
    ("rust", "C library, from Rust", "Native", ["rust-polars"]),
    ("swift", "C library, from Swift", "Native", ["swift-tabulardata"]),
    ("csharp", "C library, from C#", "Native", ["csharp-microsoft-data-analysis"]),
    ("dart", "C library, from Dart", "Native", ["dart-collections"]),
    ("elixir", "C library, from Elixir", "Native", ["elixir-explorer"]),
    ("python", "C library, from Python", "Native", ["python-pandas", "python-polars"]),
    ("r", "C library, from R", "Native", ["r-dplyr", "r-data.table"]),
]


def load(file: str) -> dict | None:
    path = RESULTS / "languages" / f"{file}.json"
    return json.loads(path.read_text()) if path.exists() else None


def times(run: dict, key: str) -> dict[str, float]:
    return {o["name"]: o[key] for o in run["operations"] if o["name"] in OPERATIONS and o.get(key, 0) > 0}


def geomean(values: list[float]) -> float:
    return math.exp(sum(math.log(v) for v in values) / len(values))


def load_average(run: dict) -> str | None:
    m = re.search(r"[Ll]oad average[^:]*:\s*([\d.]+?)\.?(\s|$)", run.get("notes", ""))
    return m.group(1) if m else None


def ms(v: float | None) -> str:
    if v is None:
        return "–"
    return f"{v:,.0f}" if v >= 100 else f"{v:.1f}" if v >= 10 else f"{v:.2f}"


def kotlin_comparison() -> dict | None:
    """MOLAP, Kotlin DataFrame, pandas and Polars (all cores and one thread) on the operations all were timed on."""
    files = {f: load(f) for f in ("kotlin-dataframe", "kotlin-pandas", "kotlin-polars")}
    if not all(files.values()):
        return None
    by_name = {f: {o["name"]: o for o in run["operations"]} for f, run in files.items()}
    operations = [o for o in by_name["kotlin-polars"] if o in by_name["kotlin-dataframe"] and o in by_name["kotlin-pandas"]
                  and "polars_one_thread_ms" in by_name["kotlin-polars"][o]]
    columns = {
        "MOLAP (JVM)": lambda o: by_name["kotlin-polars"][o]["molap_ms"],
        files["kotlin-dataframe"]["library"]: lambda o: by_name["kotlin-dataframe"][o]["other_ms"],
        "pandas (Python, one thread)": lambda o: by_name["kotlin-pandas"][o]["other_ms"],
        "Polars (Python, all cores)": lambda o: by_name["kotlin-polars"][o]["other_ms"],
        "Polars (Python, one thread)": lambda o: by_name["kotlin-polars"][o]["polars_one_thread_ms"],
    }
    times = {name: {o: f(o) for o in operations} for name, f in columns.items()}
    ranking = [{"name": name, "geomean": geomean([max(t[o], 1e-6) for o in operations]),
                "fastest": sum(1 for o in operations if min(times, key=lambda n: times[n][o]) == name)}
               for name, t in times.items()]
    ranking.sort(key=lambda e: e["geomean"])
    return {"date": files["kotlin-polars"]["date"], "operations": operations, "times": times, "ranking": ranking}


def geo_comparison() -> dict | None:
    """MOLAP on one thread and on all cores, GeoPandas and PostGIS on the operations all were timed on."""
    gp, pg = load("geopandas"), load("postgis")
    if not gp or not pg:
        return None
    g = {o["name"]: o for o in gp["operations"]}
    p = {o["name"]: o for o in pg["operations"]}
    operations = [o for o in g if o in p and g[o].get("molap_parallel_ms")]
    times = {
        "MOLAP (JVM, one thread)": {o: g[o]["molap_ms"] for o in operations},
        "MOLAP (JVM, all cores)": {o: g[o]["molap_parallel_ms"] for o in operations},
        "GeoPandas (Python, one thread)": {o: g[o]["other_ms"] for o in operations},
        "PostGIS": {o: p[o]["other_ms"] for o in operations},
    }
    ranking = [{"name": name, "geomean": geomean([max(t[o], 1e-6) for o in operations]),
                "fastest": sum(1 for o in operations if min(times, key=lambda n: times[n][o]) == name)}
               for name, t in times.items()]
    ranking.sort(key=lambda e: e["geomean"])
    return {"date": gp["date"], "rows": gp.get("rows", 0), "operations": operations, "times": times, "ranking": ranking}


def main() -> None:
    platforms = []
    for key, label, runtime, files in PLATFORMS:
        runs = [r for r in (load(f) for f in files) if r]
        if not runs:
            continue
        t = times(runs[0], "molap_ms")
        platforms.append({"key": key, "label": label, "runtime": runtime, "file": files[0], "date": runs[0]["date"],
                          "times": t, "geomean": geomean([t[o] for o in OPERATIONS]) if len(t) == len(OPERATIONS) else None})

    entries = []  # every library and MOLAP on each platform
    for p in platforms:
        entries.append({"name": f"MOLAP ({p['label']})", "library": "MOLAP", "language": p["label"], "molap": True,
                        "times": p["times"], "file": p["file"]})
    for _, _, _, files in PLATFORMS:
        for f in files:
            run = load(f)
            if run and not run["library"].startswith("MOLAP"):
                library = re.sub(r"\s+\d+(\.\d+)+", "", run["library"])  # "Arquero 8.0.3" → "Arquero"
                entries.append({"name": f"{library} ({run['language']})", "library": library,
                                "language": run["language"], "molap": False, "times": times(run, "other_ms"), "file": f,
                                "load": load_average(run), "date": run["date"]})
    for e in entries:
        e["complete"] = len(e["times"]) == len(OPERATIONS)
        e["geomean"] = geomean([e["times"][o] for o in OPERATIONS]) if e["complete"] else None
        e["fastest"] = []
    for o in OPERATIONS:
        best = min((e for e in entries if o in e["times"]), key=lambda e: e["times"][o])
        best["fastest"].append(o)
    ranked = sorted(entries, key=lambda e: (e["geomean"] is None, e["geomean"] or 0))

    kotlin = kotlin_comparison()
    geo = geo_comparison()

    db = []
    for path in sorted((RESULTS / "db-benchmark").glob("*.json")):
        d = json.loads(path.read_text())
        names = {s["id"]: s["name"] for s in d["solutions"]}
        n = len(d["questions"])
        totals = []
        for sid, name in names.items():
            runs = [q["times"][sid] for q in d["questions"] if sid in q.get("times", {})]
            totals.append({"id": sid, "name": name, "answered": len(runs), "total_s": sum(r[0] for r in runs),
                           "total_run2_s": sum(r[1] for r in runs if len(r) > 1) if all(len(r) > 1 for r in runs) else None})
        totals.sort(key=lambda s: (-s["answered"], s["total_s"]))
        db.append({"task": d["task"], "data": d["data"], "date": d["date"], "questions": n, "ranking": totals})

    (RESULTS / "comparison.json").write_text(json.dumps(
        {"operations": OPERATIONS, "platforms": platforms, "ranking": ranked, "kotlin": kotlin, "geo": geo, "db_benchmark": db}, indent=1) + "\n")

    out = ["# The benchmarks across platforms", "",
           "Generated by `benchmark/compare.py` from `results/languages` and `results/db-benchmark`. Times in ms, "
           "a million rows; overall the geometric mean of the twelve operations.", "",
           "## MOLAP on each platform", "",
           "| Operation | " + " | ".join(p["label"] for p in platforms) + " |",
           "| --- |" + " ---: |" * len(platforms)]
    for o in OPERATIONS:
        row = [p["times"].get(o) for p in platforms]
        best = min(v for v in row if v)
        out.append(f"| {o} | " + " | ".join(("**" + ms(v) + "**") if v == best else ms(v) for v in row) + " |")
    out.append("| **Geometric mean** | " + " | ".join(f"**{ms(p['geomean'])}**" for p in platforms) + " |")
    out += ["", "## Every library on the twelve operations", "",
            "| Rank | Library | Geometric mean (ms) | Fastest on | Date, load |", "| ---: | --- | ---: | --- | --- |"]
    for i, e in enumerate(ranked, 1):
        out.append(f"| {i if e['complete'] else '–'} | {'**' + e['name'] + '**' if e['molap'] else e['name']} | "
                   f"{ms(e['geomean']) if e['complete'] else f'{len(e['times'])} of 12 operations'} | "
                   f"{' · '.join(e['fastest'])} | {e.get('date', '')}{', ' + e['load'] if e.get('load') else ''} |")
    if kotlin:
        out += ["", f"## The Kotlin comparison ({kotlin['date']})", "",
                f"MOLAP on the JVM against Kotlin DataFrame in the same JVM and pandas and Polars from Python, on the "
                f"{len(kotlin['operations'])} operations all of them were timed on (of the Kotlin comparison's, "
                f"`results/languages/kotlin-*.json`).", "",
                "| Rank | Library | Geometric mean (ms) | Fastest on |", "| ---: | --- | ---: | ---: |"]
        for i, e in enumerate(kotlin["ranking"], 1):
            out.append(f"| {i} | {e['name']} | {ms(e['geomean'])} | {e['fastest']} of {len(kotlin['operations'])} |")
    if geo:
        out += ["", f"## The geospatial comparison ({geo['date']})", "",
                f"MOLAP's spatial frames on the JVM against GeoPandas (one thread) and PostGIS, {geo['rows']:,} polygons, on the "
                f"{len(geo['operations'])} operations of `results/languages/geopandas.json` and `postgis.json`.", "",
                "| Rank | Library | Geometric mean (ms) | Fastest on |", "| ---: | --- | ---: | ---: |"]
        for i, e in enumerate(geo["ranking"], 1):
            out.append(f"| {i} | {e['name']} | {ms(e['geomean'])} | {e['fastest']} of {len(geo['operations'])} |")
    for d in db:
        out += ["", f"## db-benchmark {d['task']} ({d['data']}, {d['date']})", "",
                "Ranked as the db-benchmark ranks: by the total of run 1, which includes the JIT compiling MOLAP's kernels on the "
                "JVM (its run 2 is the same work again, warm).", "",
                "| Rank | Solution | Questions answered | Total, run 1 (s) | Total, run 2 (s) |", "| ---: | --- | ---: | ---: | ---: |"]
        for i, s in enumerate(d["ranking"], 1):
            run2 = f"{s['total_run2_s']:.2f}" if s["total_run2_s"] is not None else "–"
            out.append(f"| {i} | {s['name']} | {s['answered']} of {d['questions']} | {s['total_s']:.2f} | {run2} |")
    (RESULTS / "comparison.md").write_text("\n".join(out) + "\n")
    print("\n".join(out))


if __name__ == "__main__":
    main()
