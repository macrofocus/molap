# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# /// script
# requires-python = ">=3.11"
# dependencies = ["pandas==3.1.2", "numpy", "pyarrow", "polars==2.2.0", "duckdb==2.0.1", "psutil"]
# ///
"""
The memory a table takes in pandas, Polars and DuckDB, over the rows MemoryBenchmark (Kotlin) measures MOLAP and Kotlin
DataFrame with: dataset.csv of OUT, written by DataFrameComparisonBenchmark (id, category of 1,000 values, value, qty).

    uv run benchmark/memory/memory_benchmark.py OUT      # after MemoryBenchmark: run.sh runs both

Each library reads the file as it does by default (integers of 64 bits, strings), then with the types MOLAP gives the
columns by itself (integers of 32 bits, the category as a dictionary); DuckDB also with its tables compressed in memory.
Each measure is a process of its own, which holds several copies of the table: the memory of the process alone (USS)
with them, less that with the first ones, by the number of those added; beside it, what the library says of its table.
The median of three processes, in MB of 1,048,576 bytes. OUT/memory.json has them with those of the JVM (memory-jvm.csv).
"""

import csv
import gc
import json
import re
import statistics
import subprocess
import sys
import time
from datetime import date
from pathlib import Path

FIRST, COPIES, PROCESSES = 4, 12, 3
MB = 1048576

VARIANTS = [
    ("pandas", "as read"), ("pandas", "same types"),
    ("polars", "as read"), ("polars", "same types"),
    ("duckdb", "as read"), ("duckdb", "same types"), ("duckdb", "compressed"),
]


def loader(library, variant, path):
    """How a table is read, how the library tells its bytes, and the sum of its values."""
    if library == "pandas":
        import pandas as pd
        types = {"id": "int32", "category": "category", "value": "float64", "qty": "int32"} if variant == "same types" else None
        return (lambda k: pd.read_csv(path, dtype=types), lambda t: int(t.memory_usage(deep=True).sum()),
                lambda t: float(t["id"].sum() + t["value"].sum() + t["qty"].sum() + t["category"].astype(str).str.len().sum()))
    if library == "polars":
        import polars as pl
        types = {"id": pl.Int32, "category": pl.Categorical, "value": pl.Float64, "qty": pl.Int32} if variant == "same types" else None
        return (lambda k: pl.read_csv(path, schema_overrides=types), lambda t: t.estimated_size(),
                lambda t: float(t["id"].cast(pl.Int64).sum() + t["value"].sum() + t["qty"].cast(pl.Int64).sum()
                                + t["category"].cast(pl.String).str.len_bytes().sum()))
    import duckdb
    db = duckdb.connect()
    if variant == "compressed":
        db.execute("ATTACH ':memory:' AS packed (COMPRESS)")
        db.execute("USE packed")
    if variant == "same types":
        db.execute(f"CREATE TYPE cat AS ENUM (SELECT DISTINCT category FROM read_csv('{path}') ORDER BY category)")
    columns = "id::INTEGER AS id, category::cat AS category, value::DOUBLE AS value, qty::INTEGER AS qty" if variant == "same types" else "*"

    def make(k):
        db.execute(f"CREATE TABLE t{k} AS SELECT {columns} FROM read_csv('{path}')")
        if variant == "compressed":
            db.execute("CHECKPOINT")
        return k

    used = "SELECT sum(memory_usage_bytes) FROM duckdb_memory() WHERE tag = 'IN_MEMORY_TABLE'"
    return (make, lambda k: db.execute(used).fetchone()[0],
            lambda k: float(db.execute(f"SELECT sum(id) + sum(value) + sum(qty) + sum(length(category::VARCHAR)) FROM t{k}").fetchone()[0]))


def child(library, variant, path):
    import psutil
    make, says, total = loader(library, variant, path)

    def used():
        gc.collect()
        if "pyarrow" in sys.modules:
            sys.modules["pyarrow"].default_memory_pool().release_unused()
        time.sleep(1.5)  # the allocators give pages back after a while
        return psutil.Process().memory_full_info().uss

    tables = [make(k) for k in range(FIRST)]
    total(tables[0])
    before, said = used(), says(tables[-1])
    tables += [make(k) for k in range(FIRST, FIRST + COPIES)]
    after = used()
    # DuckDB tells the memory of all its tables, the others that of one
    own = (says(tables[-1]) - said) / COPIES if library == "duckdb" else says(tables[-1])
    print(json.dumps({"process": (after - before) / COPIES, "own": own, "sum": total(tables[-1])}))


def main(out):
    import duckdb
    import pandas
    import polars
    path = f"{out}/dataset.csv"
    versions = {"pandas": f"pandas {pandas.__version__}", "polars": f"Polars {polars.__version__}", "duckdb": f"DuckDB {duckdb.__version__}"}
    print(f"Python {sys.version.split()[0]}, {', '.join(versions.values())}")
    tables, total = [], None
    # MOLAP and Kotlin DataFrame, measured by MemoryBenchmark (run.sh runs it first)
    with open(f"{out}/memory-jvm.csv") as f:
        java, rows = f.readline()[2:].strip().split(", ")
        for row in csv.DictReader(f):
            tables.append({"library": row["library"], "way": "as read" if row["way"] == "csv" else row["way"],
                           **({"options": row["options"]} if row["options"] else {}), "mb": round(int(row["bytes"]) / MB, 1)})
    for library, variant in VARIANTS:
        runs = [json.loads(subprocess.run([sys.executable, __file__, "--child", library, variant, path], check=True,
                                          stdout=subprocess.PIPE, text=True).stdout.splitlines()[-1]) for _ in range(PROCESSES)]
        process = sorted(r["process"] / MB for r in runs)
        own = statistics.median(r["own"] for r in runs) / MB
        total = total or runs[0]["sum"]
        assert all(abs(r["sum"] - total) < 1 for r in runs), f"{library}, {variant}: other values"
        print(f"{library:<8} {variant:<12} {statistics.median(process):7.1f} MB in the process ({process[0]:.1f} to {process[-1]:.1f})"
              f"   {own:7.1f} MB says the library")
        tables.append({"library": library, "way": variant, "mb": round(statistics.median(process), 1), "says_mb": round(own, 1)})
    result = {
        "machine": subprocess.run([Path(__file__).parent.parent / "machine.sh"], check=True, stdout=subprocess.PIPE, text=True).stdout.strip(),
        "date": date.today().isoformat(), "rows": int(rows.split()[0]),
        "versions": {**versions, "java": java, "kotlin-dataframe": f"Kotlin DataFrame {kotlin_dataframe()}"},
        "source": "benchmark/memory/run.sh", "tables": tables,
    }
    Path(out, "memory.json").write_text(json.dumps(result, indent=1, ensure_ascii=False) + "\n")


def kotlin_dataframe():
    """The version of Kotlin DataFrame MemoryBenchmark runs."""
    build = (Path(__file__).parent.parent / "kotlin-dataframe" / "build.gradle.kts").read_text()
    return re.search(r'org\.jetbrains\.kotlinx:dataframe:([^"]+)"', build).group(1)


if __name__ == "__main__":
    child(*sys.argv[2:]) if sys.argv[1] == "--child" else main(sys.argv[1])
