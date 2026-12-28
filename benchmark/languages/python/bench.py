# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""MOLAP in Python against pandas and Polars: the common benchmark of benchmark/languages/README.md.

    python benchmark/languages/python/bench.py        (with molap, pandas and polars installed)

MOLAP runs through its Python binding (bindings/python) over the C library libmolap; each operation is timed
from Python, crossing into the library included. Every result is materialised (MOLAP's views with collect) and checked
against MOLAP's. Writes benchmark/results/languages/python-pandas.json and python-polars.json.
"""
from __future__ import annotations

import datetime
import json
import math
import os
import platform
import statistics
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Any, Callable, Dict, List, Tuple

import numpy as np
import pandas as pd
import polars as pl

import molap

ROOT = Path(__file__).resolve().parents[3]
DATASET = ROOT / "build" / "dataframe-benchmark" / "dataset.csv"
OUT = ROOT / "benchmark" / "results" / "languages"
WARMUP, RUNS = 2, 5

OPERATIONS = [
    "Read CSV", "Filter", "Computed column", "Sort by value", "Sort by category", "Group by, sum",
    "Group by, 3 aggregates", "Join", "Filter, group by", "Unique", "Value counts", "Write CSV",
]


def timed(run: Callable[[], Any]) -> Tuple[float, Any]:
    """The median of RUNS runs after WARMUP, in milliseconds, and the result of the last run."""
    for _ in range(WARMUP):
        run()
    times = []
    result = None
    for _ in range(RUNS):
        result = None
        start = time.perf_counter()
        result = run()
        times.append((time.perf_counter() - start) * 1000)
    return statistics.median(times), result


# ---- the summaries of the results, compared across libraries ---------------------------------------------------------

def close(a: float, b: float) -> bool:
    return math.isclose(a, b, rel_tol=1e-9, abs_tol=1e-6)


def check(name: str, library: str, ours: Any, theirs: Any) -> None:
    if isinstance(ours, dict):
        ok = ours.keys() == theirs.keys() and all(
            all(close(x, y) for x, y in zip(ours[k], theirs[k])) if isinstance(ours[k], tuple) else close(ours[k], theirs[k])
            for k in ours
        )
    elif isinstance(ours, tuple):
        ok = len(ours) == len(theirs) and all(
            (close(x, y) if isinstance(x, float) else x == y) for x, y in zip(ours, theirs)
        )
    else:
        ok = ours == theirs
    if not ok:
        raise AssertionError(f"{name}: {library} differs from MOLAP: {str(theirs)[:300]} vs {str(ours)[:300]}")


def molap_summaries(df: molap.DataFrame, cats: molap.DataFrame, tmp: Path) -> Dict[str, Tuple[float, Any]]:
    out: Dict[str, Tuple[float, Any]] = {}
    path = str(DATASET)
    t, r = timed(lambda: molap.read_csv(path))
    out["Read CSV"] = (t, (r.height, float(r.to_numpy("value").sum())))
    t, r = timed(lambda: df.filter("value > 0.5").collect())
    out["Filter"] = (t, (r.height, float(r.to_numpy("value").sum())))
    t, r = timed(lambda: df.with_column("amount", "value * qty").collect())
    out["Computed column"] = (t, (r.height, float(r.to_numpy("amount").sum())))
    t, r = timed(lambda: df.sort("value").collect())
    ids = r.to_numpy("id")
    out["Sort by value"] = (t, (r.height, *ids[:10].tolist(), *ids[-10:].tolist()))
    t, r = timed(lambda: df.sort("category").collect())
    ids = r.to_numpy("id")
    out["Sort by category"] = (t, (r.height, *ids[:10].tolist(), *ids[-10:].tolist()))
    t, r = timed(lambda: df.group_by("category").agg("sum(value)").collect())
    out["Group by, sum"] = (t, dict(zip(r["category"], r.to_numpy("value").tolist())))
    t, r = timed(lambda: df.group_by("category").agg("sum(value)", "mean(qty)", "count()").collect())
    out["Group by, 3 aggregates"] = (t, {
        k: (s, m, float(c)) for k, s, m, c in zip(r["category"], r.to_numpy("value").tolist(), r.to_numpy("qty").tolist(), r.to_numpy("count").tolist())
    })
    t, r = timed(lambda: df.join(cats, on="category").collect())
    out["Join"] = (t, (r.height, float(r.to_numpy("weight").sum())))
    t, r = timed(lambda: df.filter("value > 0.5").group_by("category").agg("sum(qty)").collect())
    out["Filter, group by"] = (t, dict(zip(r["category"], r.to_numpy("qty").astype(float).tolist())))
    t, r = timed(lambda: df.select("category").unique().collect())
    out["Unique"] = (t, sorted(r["category"]))
    t, r = timed(lambda: df.value_counts("category").collect())
    out["Value counts"] = (t, dict(zip(r["category"], r.to_numpy("count").astype(float).tolist())))
    file = tmp / "molap.csv"
    t, _ = timed(lambda: df.write_csv(file))
    out["Write CSV"] = (t, molap.read_csv(file).height)
    return out


def pandas_summaries(df: pd.DataFrame, cats: pd.DataFrame, tmp: Path) -> Dict[str, Tuple[float, Any]]:
    out: Dict[str, Tuple[float, Any]] = {}
    t, r = timed(lambda: pd.read_csv(DATASET))
    out["Read CSV"] = (t, (len(r), float(r["value"].sum())))
    t, r = timed(lambda: df[df["value"] > 0.5])
    out["Filter"] = (t, (len(r), float(r["value"].sum())))
    t, r = timed(lambda: df.assign(amount=df["value"] * df["qty"]))
    out["Computed column"] = (t, (len(r), float(r["amount"].sum())))
    t, r = timed(lambda: df.sort_values("value"))
    ids = r["id"].to_numpy()
    out["Sort by value"] = (t, (len(r), *ids[:10].tolist(), *ids[-10:].tolist()))
    t, r = timed(lambda: df.sort_values("category", kind="stable"))
    ids = r["id"].to_numpy()
    out["Sort by category"] = (t, (len(r), *ids[:10].tolist(), *ids[-10:].tolist()))
    t, r = timed(lambda: df.groupby("category")["value"].sum())
    out["Group by, sum"] = (t, r.to_dict())
    t, r = timed(lambda: df.groupby("category").agg(value=("value", "sum"), qty=("qty", "mean"), count=("value", "size")))
    out["Group by, 3 aggregates"] = (t, {k: (s, m, float(c)) for k, s, m, c in zip(r.index, r["value"], r["qty"], r["count"])})
    t, r = timed(lambda: df.merge(cats, on="category"))
    out["Join"] = (t, (len(r), float(r["weight"].sum())))
    t, r = timed(lambda: df[df["value"] > 0.5].groupby("category")["qty"].sum())
    out["Filter, group by"] = (t, {k: float(v) for k, v in r.to_dict().items()})
    t, r = timed(lambda: df["category"].unique())
    out["Unique"] = (t, sorted(r.tolist()))
    t, r = timed(lambda: df["category"].value_counts())
    out["Value counts"] = (t, {k: float(v) for k, v in r.to_dict().items()})
    file = tmp / "pandas.csv"
    t, _ = timed(lambda: df.to_csv(file, index=False))
    out["Write CSV"] = (t, len(pd.read_csv(file)))
    return out


def polars_summaries(df: pl.DataFrame, cats: pl.DataFrame, tmp: Path) -> Dict[str, Tuple[float, Any]]:
    out: Dict[str, Tuple[float, Any]] = {}
    value, qty = pl.col("value"), pl.col("qty")
    t, r = timed(lambda: pl.read_csv(DATASET))
    out["Read CSV"] = (t, (r.height, float(r["value"].sum())))
    t, r = timed(lambda: df.filter(value > 0.5))
    out["Filter"] = (t, (r.height, float(r["value"].sum())))
    t, r = timed(lambda: df.with_columns((value * qty).alias("amount")))
    out["Computed column"] = (t, (r.height, float(r["amount"].sum())))
    t, r = timed(lambda: df.sort("value"))
    ids = r["id"].to_numpy()
    out["Sort by value"] = (t, (r.height, *ids[:10].tolist(), *ids[-10:].tolist()))
    t, r = timed(lambda: df.sort("category", maintain_order=True))
    ids = r["id"].to_numpy()
    out["Sort by category"] = (t, (r.height, *ids[:10].tolist(), *ids[-10:].tolist()))
    t, r = timed(lambda: df.group_by("category").agg(value.sum()))
    out["Group by, sum"] = (t, dict(zip(r["category"].to_list(), r["value"].to_list())))
    t, r = timed(lambda: df.group_by("category").agg(value.sum(), qty.mean(), pl.len().alias("count")))
    out["Group by, 3 aggregates"] = (t, {
        k: (s, m, float(c)) for k, s, m, c in zip(r["category"].to_list(), r["value"].to_list(), r["qty"].to_list(), r["count"].to_list())
    })
    t, r = timed(lambda: df.join(cats, on="category"))
    out["Join"] = (t, (r.height, float(r["weight"].sum())))
    t, r = timed(lambda: df.filter(value > 0.5).group_by("category").agg(qty.sum()))
    out["Filter, group by"] = (t, dict(zip(r["category"].to_list(), [float(v) for v in r["qty"].to_list()])))
    t, r = timed(lambda: df["category"].unique())
    out["Unique"] = (t, sorted(r.to_list()))
    t, r = timed(lambda: df["category"].value_counts())
    out["Value counts"] = (t, dict(zip(r["category"].to_list(), [float(v) for v in r["count"].to_list()])))
    file = tmp / "polars.csv"
    t, _ = timed(lambda: df.write_csv(file))
    out["Write CSV"] = (t, pl.read_csv(file).height)
    return out


def machine() -> str:
    def sysctl(key: str) -> str:
        try:
            return subprocess.run(["sysctl", "-n", key], capture_output=True, text=True).stdout.strip()
        except OSError:
            return ""

    cpu = sysctl("machdep.cpu.brand_string") or platform.processor()
    cores = sysctl("hw.ncpu") or str(os.cpu_count())
    mac = platform.mac_ver()[0]
    system = f"macOS {mac}" if mac else platform.platform()
    known = os.environ.get("MOLAP_BENCHMARK_MACHINE") or f"{cpu}, {cores} cores, {system}"
    return f"{known}, Python {platform.python_version()}"


def main() -> None:
    if not DATASET.exists():
        subprocess.run([sys.executable, str(ROOT / "benchmark" / "languages" / "make_dataset.py")], check=True)
    n = 1000
    categories = [f"cat-{i}" for i in range(n)]
    regions = [f"region-{i % 10}" for i in range(n)]
    weights = [i / 1000.0 for i in range(n)]

    with tempfile.TemporaryDirectory() as folder:
        tmp = Path(folder)
        df = molap.read_csv(DATASET)
        cats = molap.from_dict({"category": categories, "region": regions, "weight": weights})
        print("MOLAP…", flush=True)
        ours = molap_summaries(df, cats, tmp)
        del df

        pdf = pd.read_csv(DATASET)
        pcats = pd.DataFrame({"category": categories, "region": regions, "weight": weights})
        print("pandas…", flush=True)
        theirs_pandas = pandas_summaries(pdf, pcats, tmp)
        del pdf

        ldf = pl.read_csv(DATASET)
        lcats = pl.DataFrame({"category": categories, "region": regions, "weight": weights})
        print("Polars…", flush=True)
        theirs_polars = polars_summaries(ldf, lcats, tmp)
        del ldf

    rows = ours["Read CSV"][1][0]
    common = (
        f"MOLAP {molap.version()} through its Python binding (bindings/python, ctypes) over the C library libmolap "
        f"(Kotlin/Native, release build), timed from Python with the crossing into the library; every MOLAP view "
        f"(filter, sort, computed column, join) copied into columns with collect() inside the timing. "
        f"{WARMUP} warm-up runs then {RUNS} timed runs per operation, the median. Every result checked against MOLAP's "
        f"(row counts, sums, the ids at both ends of the sorted rows, the sums, means and counts per category, the "
        f"distinct values, the CSV written read back). Unique is the distinct categories (MOLAP: select then unique). "
        f"Load average at the end of the run: {os.getloadavg()[0]:.1f} (other work on the machine slows the libraries "
        f"that use many threads most). "
    )
    library_notes = {
        "pandas": (
            f"pandas {pd.__version__} (NumPy {np.__version__}) on its defaults: one thread; the sort by category "
            f"with kind='stable', groupby with its default sort of the keys, read_csv with the C engine."
        ),
        "Polars": (
            f"Polars {pl.__version__}, eager API, on its defaults: all cores; the sort by category with "
            f"maintain_order=True (stable)."
        ),
    }
    for library, theirs in (("pandas", theirs_pandas), ("Polars", theirs_polars)):
        for name in OPERATIONS:
            check(name, library, ours[name][1], theirs[name][1])
        data = {
            "language": "Python",
            "library": library,
            "machine": machine(),
            "date": datetime.date.today().isoformat(),
            "rows": rows,
            "title": f"Python: MOLAP vs {library}",
            "source": "benchmark/languages/python (python bench.py)",
            "notes": common + library_notes[library],
            "operations": [
                {"name": name, "molap_ms": round(ours[name][0], 3), "other_ms": round(theirs[name][0], 3)} for name in OPERATIONS
            ],
        }
        file = OUT / f"python-{library.lower()}.json"
        file.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print(f"\n{data['title']} ({file.relative_to(ROOT)})")
        for o in data["operations"]:
            print(f"  {o['name']:<24} MOLAP {o['molap_ms']:>9.2f} ms   {library} {o['other_ms']:>9.2f} ms   x{o['other_ms'] / o['molap_ms']:.2f}")


if __name__ == "__main__":
    main()
