# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# /// script
# requires-python = ">=3.11"
# dependencies = ["pandas>=2.2", "numpy", "pyarrow", "polars>=1.30", "geopandas>=1.0", "shapely>=2.0", "pyproj", "pyogrio"]
# ///
"""
The pandas, Polars and GeoPandas side of the comparison with MOLAP and Kotlin DataFrame.

    uv run python_benchmark.py generate-geo OUT   # the geodata GeoComparisonBenchmark (Kotlin) reads too
    uv run python_benchmark.py parquet OUT        # dataset.parquet from dataset.csv (pyarrow), which every library reads
    uv run python_benchmark.py tabular OUT        # the operations of DataFrameComparisonBenchmark, on its dataset.csv
    uv run python_benchmark.py polars OUT         # the same operations with Polars (all cores; --threads 1: one)
    uv run python_benchmark.py geo OUT            # the operations of GeoComparisonBenchmark

Each operation carries the name it has in the Kotlin benchmark, so that report.py lines them up. The timing is the
same: a few warm-up runs, then the median of the measured runs, in milliseconds. Operations pandas has no way to do
as the others do (a lambda per row) are timed the pandas way too, with fewer runs (they take seconds); --skip-slow
leaves them out.
"""

import argparse
import gc
import io
import os
import platform
import sys
import time
from pathlib import Path

import numpy as np
import pandas as pd

results: list[tuple[str, float, str]] = []


def median(warmup: int, runs: int, block) -> float:
    for _ in range(warmup):
        block()
    times = []
    for _ in range(runs):
        start = time.perf_counter_ns()
        block()
        times.append((time.perf_counter_ns() - start) / 1e6)
    times.sort()
    return times[runs // 2]


def timed(name: str, block, warmup: int = 3, runs: int = 7, note: str = "") -> None:
    gc.collect()
    ms = median(warmup, runs, block)
    results.append((name, ms, note))
    print(f"{name:<55} {ms:10.2f} ms  {note}", flush=True)


def write_results(path: Path, column: str) -> None:
    frame = pd.DataFrame(results, columns=["operation", f"{column}_ms", f"{column}_note"])
    frame.to_csv(path, index=False, float_format="%.4f")
    print(f"→ {path}")


def environment(out: Path, name: str, extra: str = "") -> None:
    (out / name).write_text(
        f"Python {platform.python_version()}, pandas {pd.__version__}, numpy {np.__version__}{extra}, "
        f"{platform.system()} {platform.machine()}, {os.cpu_count()} processors\n")


# ----------------------------------------------------------------------------------------------------------------------
# Tabular


def load_dataset(out: Path, rows: int) -> pd.DataFrame:
    path = out / "dataset.csv"
    if path.exists():
        return pd.read_csv(path, engine="pyarrow")
    print(f"{path} missing (run the Kotlin benchmark with DATAFRAME_BENCHMARK_OUT first): generating other random rows",
          file=sys.stderr)
    rng = np.random.default_rng(42)
    return pd.DataFrame({
        "id": np.arange(rows, dtype=np.int32),
        "category": [f"cat-{c}" for c in rng.integers(0, 1000, rows)],
        "value": rng.random(rows),
        "qty": rng.integers(0, 100, rows, dtype=np.int32),
    })


def write_parquet_dataset(out: Path) -> None:
    """dataset.parquet: dataset.csv as pyarrow writes it (Snappy, its defaults), the file every library reads."""
    import pyarrow.csv as pc
    import pyarrow.parquet as pq
    table = pc.read_csv(out / "dataset.csv")
    pq.write_table(table, out / "dataset.parquet", compression="snappy")
    print(f"{out / 'dataset.parquet'}: {table.num_rows} rows, {(out / 'dataset.parquet').stat().st_size >> 20} MB, "
          f"{', '.join(f'{f.name} {f.type}' for f in table.schema)}")


def parquet_ops(out: Path, rows: int, df, read, write, note: str) -> None:
    """Reading dataset.parquet whole, and writing the data set with Snappy in memory (as the Kotlin benchmark)."""
    path = out / "dataset.parquet"
    if not path.exists():
        print(f"{path} missing (python_benchmark.py parquet): Parquet left out", file=sys.stderr)
        return
    timed(f"read Parquet ({rows} rows)", lambda: read(path), warmup=2, runs=5, note=note)
    assert read(path) == rows

    def write_to_memory():
        buffer = io.BytesIO()
        write(buffer)
        return buffer.tell()

    timed(f"write Parquet ({rows} rows)", write_to_memory, warmup=2, runs=5, note=note)
    import pyarrow.parquet as pq
    buffer = io.BytesIO()
    write(buffer)
    buffer.seek(0)
    assert pq.read_table(buffer).num_rows == rows


def tabular(out: Path, skip_slow: bool) -> None:
    rows_wanted = int(os.environ.get("DATAFRAME_BENCHMARK_ROWS", 1_000_000))
    df = load_dataset(out, rows_wanted)
    rows = len(df)
    categories = df["category"].nunique()
    print(f"Rows: {rows}, categories: {categories}, pandas {pd.__version__}, numpy {np.__version__}")

    ids = df["id"].to_numpy()
    cats = df["category"].to_numpy(dtype=object)
    values = df["value"].to_numpy()
    qtys = df["qty"].to_numpy()
    cat_list = cats.tolist()
    tuples = list(zip(ids.tolist(), cat_list, values.tolist(), qtys.tolist()))

    timed("build from columns", lambda: pd.DataFrame({"id": ids, "category": cats, "value": values, "qty": qtys}))
    timed("build from objects", lambda: pd.DataFrame.from_records(tuples, columns=["id", "category", "value", "qty"]),
          warmup=2, runs=5)
    df = pd.DataFrame({"id": ids, "category": cat_list, "value": values, "qty": qtys})

    timed("sum of a column", lambda: df["value"].sum())
    timed("sum of a column (both cached)", lambda: df["value"].sum(), note="pandas caches nothing")
    timed("mean, min and max of a column", lambda: (df["value"].mean(), df["value"].min(), df["value"].max()))

    def read_cells():
        s = 0.0
        for v in df["value"].to_numpy():
            s += v
        return s

    timed("read every cell of a column (by key)", read_cells, note="Python loop over the NumPy array")
    if not skip_slow:
        def read_rowwise():
            s = 0.0
            at = df.at
            for r in range(rows):
                s += at[r, "value"]
            return s

        timed("read every cell (row-wise df[r][c])", read_rowwise, warmup=0, runs=1, note="df.at[r, c]")

    if not skip_slow:
        timed("filter value > 0.5 (row predicate)", lambda: len(df[df.apply(lambda r: r["value"] > 0.5, axis=1)]),
              warmup=0, runs=1, note="apply(axis=1)")
    timed("filter value > 0.5 (column predicate)", lambda: len(df[df["value"] > 0.5]))
    timed("filter (column predicate), then copy", lambda: len(df[df["value"] > 0.5].copy()))
    assert len(df[df["value"] > 0.5]) == int((values > 0.5).sum())

    timed("sort by value", lambda: len(df.sort_values("value")), warmup=2, runs=5)
    timed("sort by value, then copy (toColumnStore)", lambda: len(df.sort_values("value").copy()), warmup=2, runs=5)
    timed("sort by category (strings)", lambda: len(df.sort_values("category", kind="stable")), warmup=2, runs=5)
    timed("sort by category, value descending",
          lambda: len(df.sort_values(["category", "value"], ascending=False)), warmup=2, runs=5)

    timed("group by category, sum value", lambda: len(df.groupby("category")["value"].sum()), warmup=2, runs=5)
    assert len(df.groupby("category")["value"].sum()) == categories
    timed("group by category: sum, mean, count",
          lambda: len(df.groupby("category").agg(sum=("value", "sum"), mean=("value", "mean"), n=("value", "size"))),
          warmup=2, runs=5)
    timed("group by category and qty, sum value", lambda: len(df.groupby(["category", "qty"])["value"].sum()),
          warmup=2, runs=5)
    timed("group by again (MOLAP views cached)", lambda: len(df.groupby("category")["value"].sum()),
          note="pandas computes again")
    timed("distinct categories", lambda: len(df.drop_duplicates("category")), warmup=2, runs=5)

    lookup = pd.DataFrame({
        "category": [f"cat-{i}" for i in range(categories)],
        "region": [f"region-{i % 7}" for i in range(categories)],
        "weight": np.arange(categories) / 10.0,
    })
    timed("inner join on category (rows)", lambda: len(df.merge(lookup, on="category")), warmup=2, runs=5)
    timed("inner join on category, then copy", lambda: len(df.merge(lookup, on="category").copy()), warmup=2, runs=5)
    timed("inner join on category, sum a joined column", lambda: df.merge(lookup, on="category")["weight"].sum(),
          warmup=2, runs=5)

    if not skip_slow:
        timed("add value * qty (row lambda), sum it",
              lambda: df.assign(total=df.apply(lambda r: r["value"] * r["qty"], axis=1))["total"].sum(),
              warmup=0, runs=1, note="apply(axis=1)")
    timed("add value * qty (column expression), sum it",
          lambda: df.assign(total=df["value"] * df["qty"])["total"].sum(), warmup=2, runs=5)

    timed("describe", lambda: len(df.describe(include="all")), warmup=2, runs=5)
    timed("value counts of category", lambda: len(df["category"].value_counts()), warmup=2, runs=5)
    timed("pivot counts category × qty", lambda: len(df.groupby(["category", "qty"]).size().unstack(fill_value=0)),
          warmup=2, runs=5)

    half = lookup[["category"]].iloc[: categories // 2]
    half_set = half["category"]
    timed("left join on category, sum a joined column",
          lambda: df.merge(lookup, on="category", how="left")["weight"].sum(), warmup=2, runs=5)
    timed("semi join (filterJoin) on half the categories", lambda: len(df[df["category"].isin(half_set)]),
          warmup=2, runs=5)
    timed("anti join (excludeJoin) on half the categories", lambda: len(df[~df["category"].isin(half_set)]),
          warmup=2, runs=5)

    few = rows // 100
    few_df = df.iloc[:few]
    bands = pd.DataFrame({"lo": np.arange(100) / 100.0, "hi": (np.arange(100) + 1) / 100.0, "band": np.arange(100)})

    def condition_join():
        j = few_df.merge(bands, how="cross")
        return len(j[(j["value"] >= j["lo"]) & (j["value"] < j["hi"])])

    timed(f"join with a condition ({few} rows × 100 ranges)", condition_join, warmup=2, runs=5,
          note="cross merge + mask")
    assert condition_join() == few

    timed("sort by category ascending, value descending",
          lambda: len(df.sort_values(["category", "value"], ascending=[True, False])), warmup=2, runs=5)
    timed("update where value > 0.5, sum it",
          lambda: df.assign(value=df["value"].mask(df["value"] > 0.5, 0.0))["value"].sum(), warmup=2, runs=5)
    timed("convert qty to Double, sum it", lambda: df.assign(qty=df["qty"].astype("float64"))["qty"].sum(),
          warmup=2, runs=5)
    timed("gather value and qty into rows",
          lambda: len(df.melt(id_vars=["id", "category"], value_vars=["value", "qty"], var_name="key", value_name="v")),
          warmup=2, runs=5)

    timed("median of a column", lambda: df["value"].median(), warmup=2, runs=5)
    timed("standard deviation of a column", lambda: df["value"].std(), warmup=2, runs=5)
    timed("group by category: median value", lambda: len(df.groupby("category")["value"].median()), warmup=2, runs=5)
    timed("group by category: std value", lambda: len(df.groupby("category")["value"].std()), warmup=2, runs=5)
    timed("group by category: first row of each", lambda: len(df.groupby("category").head(1)), warmup=2, runs=5)
    timed("group by category: row of the smallest value",
          lambda: len(df.loc[df.groupby("category")["value"].idxmin()]), warmup=2, runs=5)
    timed("pivot matches category × qty", lambda: len(df.groupby(["category", "qty"]).size().unstack(fill_value=0) > 0),
          warmup=2, runs=5)
    timed("group by category: sort within, first row",
          lambda: len(df.sort_values("value", ascending=False, kind="stable").drop_duplicates("category")),
          warmup=2, runs=5, note="sort_values + drop_duplicates")
    timed("sum across value and qty per row (rowSum)", lambda: df[["value", "qty"]].sum(axis=1).sum(), warmup=2, runs=5)

    timed("cumulative sum of value", lambda: df["value"].cumsum().sum(), warmup=2, runs=5)
    timed("correlation of value and qty", lambda: len(df[["value", "qty"]].corr()), warmup=2, runs=5)
    timed("shuffle, then copy", lambda: len(df.sample(frac=1.0, random_state=1)), warmup=2, runs=5)
    timed("concat with itself, then copy", lambda: len(pd.concat([df, df], ignore_index=True)), warmup=2, runs=5)

    text_rows = min(rows, 200_000)
    texts = pd.Series(df["value"].iloc[:text_rows].astype(str).to_numpy(dtype=object))
    timed(f"parse {text_rows} decimals from strings", lambda: pd.to_numeric(texts).dtype, warmup=2, runs=5)

    # pandas is mutable: the cell changed in place, then the filter, the group-by and the sort computed again
    editable = df.copy()
    edits = [0]

    def edit_and_recompute():
        i = edits[0]
        editable.at[i % rows, "value"] = (i % 100) / 100.0
        edits[0] += 1
        f = editable[editable["value"] > 0.5]
        return len(f.groupby("category")["value"].sum()) + len(f.sort_values("value"))

    timed("edit a cell, read filter + group + sort again", edit_and_recompute, warmup=2, runs=5)

    csv_rows = min(rows, 200_000)
    csv = df.iloc[:csv_rows].to_csv(index=False)
    timed(f"parse CSV ({csv_rows} rows, {len(csv) >> 20} MB)", lambda: len(pd.read_csv(io.StringIO(csv))),
          warmup=2, runs=5, note="C engine")
    csv_bytes = csv.encode()
    timed(f"parse CSV ({csv_rows} rows, pyarrow engine)",
          lambda: len(pd.read_csv(io.BytesIO(csv_bytes), engine="pyarrow")), warmup=2, runs=5, note="pandas only")
    csv_df = pd.read_csv(io.StringIO(csv))
    timed(f"write CSV ({csv_rows} rows)", lambda: len(csv_df.to_csv(index=False)), warmup=2, runs=5)
    timed(f"write JSON ({csv_rows} rows)", lambda: len(csv_df.to_json(orient="records")), warmup=2, runs=5)

    parquet_ops(out, rows, df, lambda path: len(pd.read_parquet(path)),
                lambda buffer: df.to_parquet(buffer, compression="snappy", index=False), "pyarrow")
    molap_written = out / "molap-written.parquet"
    if molap_written.exists():  # the file MOLAP wrote (DataFrameComparisonBenchmark), read by pyarrow
        import pyarrow.parquet as pq
        table = pq.read_table(molap_written)
        assert table.num_rows == rows, f"{molap_written}: {table.num_rows} rows"
        assert abs(table.column("value").to_pandas().sum() - df["value"].sum()) < 1e-6 * rows
        print(f"{molap_written.name}: read by pyarrow, {table.num_rows} rows, the same sum of value")

    # a key of many distinct values: about half as many as rows
    rng = np.random.default_rng(7)
    users = np.array([f"user-{u}" for u in rng.integers(0, rows // 2, rows)], dtype=object)
    wide = pd.DataFrame({"user": users, "value": values})
    lookup_users = pd.DataFrame({"user": [f"user-{u}" for u in range(rows // 10)], "w": 1.0})
    timed("many keys: group by user, sum value", lambda: len(wide.groupby("user")["value"].sum()), warmup=2, runs=5)
    timed("many keys: distinct users", lambda: len(wide.drop_duplicates("user")), warmup=2, runs=5)
    timed("many keys: sort by user", lambda: len(wide.sort_values("user")), warmup=2, runs=5)
    timed("many keys: inner join on user", lambda: wide.merge(lookup_users, on="user")["w"].sum(), warmup=2, runs=5)

    # the retained memory, as close as pandas tells it: the columns' bytes, strings included
    results.append(("retained heap (MB)", float(df.memory_usage(deep=True).sum() >> 20), "memory_usage(deep=True)"))
    print(f"{'retained heap (MB)':<55} {df.memory_usage(deep=True).sum() >> 20:10d} MB")

    write_results(out / "results-pandas.csv", "pandas")
    environment(out, "environment-pandas.txt", f", rows {rows}")


# ----------------------------------------------------------------------------------------------------------------------
# Polars


def polars_tabular(out: Path, skip_slow: bool, threads: int | None) -> None:
    """
    The operations of tabular() with Polars' eager API, written as Polars is meant to be used (expressions, not row
    lambdas, but where the operation is a lambda). Strings stay pl.String (as read_csv gives them; MOLAP dictionary-
    encodes them, pandas 3 holds Arrow strings). Polars uses all the cores unless POLARS_MAX_THREADS (--threads) says
    otherwise. Results are checked against NumPy or pandas where that is cheap.
    """
    import polars as pl

    rows_wanted = int(os.environ.get("DATAFRAME_BENCHMARK_ROWS", 1_000_000))
    df = pl.from_pandas(load_dataset(out, rows_wanted)) if not (out / "dataset.csv").exists() \
        else pl.read_csv(out / "dataset.csv")
    reference = df.to_pandas()
    rows = df.height
    categories = df["category"].n_unique()
    print(f"Rows: {rows}, categories: {categories}, polars {pl.__version__}, threads {pl.thread_pool_size()}")

    ids = df["id"].to_numpy()
    values = df["value"].to_numpy()
    qtys = df["qty"].to_numpy()
    cat_list = df["category"].to_list()
    tuples = list(zip(ids.tolist(), cat_list, values.tolist(), qtys.tolist()))

    timed("build from columns", lambda: pl.DataFrame({"id": ids, "category": cat_list, "value": values, "qty": qtys}))
    timed("build from objects",
          lambda: pl.DataFrame(tuples, schema=["id", "category", "value", "qty"], orient="row"), warmup=2, runs=5)
    df = pl.DataFrame({"id": ids, "category": cat_list, "value": values, "qty": qtys})

    timed("sum of a column", lambda: df["value"].sum())
    timed("sum of a column (both cached)", lambda: df["value"].sum(), note="Polars caches nothing")
    timed("mean, min and max of a column", lambda: (df["value"].mean(), df["value"].min(), df["value"].max()))
    assert abs(df["value"].sum() - values.sum()) < 1e-6

    def read_cells():
        s = 0.0
        for v in df["value"].to_numpy():
            s += v
        return s

    timed("read every cell of a column (by key)", read_cells, note="Python loop over the NumPy array")
    if not skip_slow:
        def read_rowwise():
            s = 0.0
            for r in range(rows):
                s += df[r, "value"]
            return s

        timed("read every cell (row-wise df[r][c])", read_rowwise, warmup=0, runs=1, note="df[r, c]")

    value = pl.col("value")
    if not skip_slow:
        timed("filter value > 0.5 (row predicate)",
              lambda: df.filter(df.map_rows(lambda r: r[2] > 0.5).to_series()).height, warmup=0, runs=1,
              note="map_rows")
    timed("filter value > 0.5 (column predicate)", lambda: df.filter(value > 0.5).height)
    timed("filter (column predicate), then copy", lambda: df.filter(value > 0.5).height, note="filter copies already")
    assert df.filter(value > 0.5).height == int((values > 0.5).sum())

    timed("sort by value", lambda: df.sort("value").height, warmup=2, runs=5)
    timed("sort by value, then copy (toColumnStore)", lambda: df.sort("value").height, warmup=2, runs=5,
          note="sort copies already")
    timed("sort by category (strings)", lambda: df.sort("category", maintain_order=True).height, warmup=2, runs=5,
          note="stable")
    timed("sort by category, value descending", lambda: df.sort(["category", "value"], descending=True).height,
          warmup=2, runs=5)
    assert (df.sort("value")["id"].to_numpy() == reference.sort_values("value", kind="stable")["id"].to_numpy()).all()
    assert (df.sort("category", maintain_order=True)["id"].to_numpy()
            == reference.sort_values("category", kind="stable")["id"].to_numpy()).all()

    timed("group by category, sum value", lambda: df.group_by("category").agg(value.sum()).height, warmup=2, runs=5)
    sums = df.group_by("category").agg(value.sum()).sort("category")
    expected = reference.groupby("category")["value"].sum().sort_index()
    assert sums.height == categories and np.allclose(sums["value"].to_numpy(), expected.to_numpy())
    timed("group by category: sum, mean, count",
          lambda: df.group_by("category").agg(value.sum().alias("sum"), value.mean().alias("mean"),
                                              pl.len().alias("n")).height, warmup=2, runs=5)
    timed("group by category and qty, sum value", lambda: df.group_by("category", "qty").agg(value.sum()).height,
          warmup=2, runs=5)
    assert df.group_by("category", "qty").agg(value.sum()).height == len(reference.groupby(["category", "qty"]))
    timed("group by again (MOLAP views cached)", lambda: df.group_by("category").agg(value.sum()).height,
          note="Polars computes again")
    timed("distinct categories", lambda: df.unique("category", keep="first", maintain_order=True).height,
          warmup=2, runs=5, note="keep first, in order (as MOLAP and pandas)")
    assert df.unique("category", keep="first", maintain_order=True)["id"].to_list() \
        == reference.drop_duplicates("category")["id"].tolist()

    lookup = pl.DataFrame({
        "category": [f"cat-{i}" for i in range(categories)],
        "region": [f"region-{i % 7}" for i in range(categories)],
        "weight": np.arange(categories) / 10.0,
    })
    timed("inner join on category (rows)", lambda: df.join(lookup, on="category").height, warmup=2, runs=5)
    timed("inner join on category, then copy", lambda: df.join(lookup, on="category").height, warmup=2, runs=5,
          note="join copies already")
    timed("inner join on category, sum a joined column", lambda: df.join(lookup, on="category")["weight"].sum(),
          warmup=2, runs=5)
    assert abs(df.join(lookup, on="category")["weight"].sum()
               - reference.merge(lookup.to_pandas(), on="category")["weight"].sum()) < 1e-6

    if not skip_slow:
        timed("add value * qty (row lambda), sum it",
              lambda: df.with_columns(total=df.map_rows(lambda r: r[2] * r[3]).to_series())["total"].sum(),
              warmup=0, runs=1, note="map_rows")
    timed("add value * qty (column expression), sum it",
          lambda: df.with_columns(total=value * pl.col("qty"))["total"].sum(), warmup=2, runs=5)

    timed("describe", lambda: df.describe().height, warmup=2, runs=5)
    timed("value counts of category", lambda: df["category"].value_counts().height, warmup=2, runs=5)
    assert df["category"].value_counts().height == categories

    def pivot_counts():
        return df.pivot(on="qty", index="category", values="id", aggregate_function="len").fill_null(0)

    timed("pivot counts category × qty", lambda: pivot_counts().height, warmup=2, runs=5)
    assert pivot_counts().shape == (categories, reference["qty"].nunique() + 1)

    half = lookup.select("category").head(categories // 2)
    timed("left join on category, sum a joined column",
          lambda: df.join(lookup, on="category", how="left")["weight"].sum(), warmup=2, runs=5)
    timed("semi join (filterJoin) on half the categories", lambda: df.join(half, on="category", how="semi").height,
          warmup=2, runs=5)
    timed("anti join (excludeJoin) on half the categories", lambda: df.join(half, on="category", how="anti").height,
          warmup=2, runs=5)
    assert df.join(half, on="category", how="semi").height \
        == int(reference["category"].isin(half["category"].to_list()).sum())

    few = rows // 100
    few_df = df.head(few)
    bands = pl.DataFrame({"lo": np.arange(100) / 100.0, "hi": (np.arange(100) + 1) / 100.0, "band": np.arange(100)})

    def condition_join():
        return few_df.join_where(bands, value >= pl.col("lo"), value < pl.col("hi")).height

    timed(f"join with a condition ({few} rows × 100 ranges)", condition_join, warmup=2, runs=5, note="join_where")
    assert condition_join() == few

    timed("sort by category ascending, value descending",
          lambda: df.sort(["category", "value"], descending=[False, True]).height, warmup=2, runs=5)
    assert (df.sort(["category", "value"], descending=[False, True])["id"].to_numpy()
            == reference.sort_values(["category", "value"], ascending=[True, False], kind="stable")["id"].to_numpy()).all()
    timed("update where value > 0.5, sum it",
          lambda: df.with_columns(pl.when(value > 0.5).then(0.0).otherwise(value).alias("value"))["value"].sum(),
          warmup=2, runs=5, note="when/then/otherwise")
    timed("convert qty to Double, sum it", lambda: df.with_columns(pl.col("qty").cast(pl.Float64))["qty"].sum(),
          warmup=2, runs=5)
    timed("gather value and qty into rows",
          lambda: df.unpivot(on=["value", "qty"], index=["id", "category"], variable_name="key", value_name="v").height,
          warmup=2, runs=5, note="unpivot")

    timed("median of a column", lambda: df["value"].median(), warmup=2, runs=5)
    timed("standard deviation of a column", lambda: df["value"].std(), warmup=2, runs=5)
    assert abs(df["value"].median() - reference["value"].median()) < 1e-12
    timed("group by category: median value", lambda: df.group_by("category").agg(value.median()).height,
          warmup=2, runs=5)
    timed("group by category: std value", lambda: df.group_by("category").agg(value.std()).height, warmup=2, runs=5)
    timed("group by category: first row of each",
          lambda: df.group_by("category", maintain_order=True).first().height, warmup=2, runs=5)

    def smallest():
        return df.group_by("category").agg(pl.all().get(value.arg_min()))

    timed("group by category: row of the smallest value", lambda: smallest().height, warmup=2, runs=5,
          note="all().get(arg_min())")
    assert sorted(smallest()["id"].to_list()) \
        == sorted(reference.loc[reference.groupby("category")["value"].idxmin()]["id"].tolist())
    timed("pivot matches category × qty",
          lambda: pivot_counts().with_columns(pl.exclude("category") > 0).height, warmup=2, runs=5)
    timed("group by category: sort within, first row",
          lambda: df.group_by("category").agg(pl.all().sort_by("value", descending=True).first()).height,
          warmup=2, runs=5, note="all().sort_by().first()")
    timed("sum across value and qty per row (rowSum)",
          lambda: df.select(pl.sum_horizontal("value", "qty")).to_series().sum(), warmup=2, runs=5)

    timed("cumulative sum of value", lambda: df["value"].cum_sum().sum(), warmup=2, runs=5)
    timed("correlation of value and qty", lambda: df.select("value", "qty").corr().height, warmup=2, runs=5)
    assert abs(df.select("value", "qty").corr()[0, 1] - np.corrcoef(values, qtys)[0, 1]) < 1e-9
    timed("shuffle, then copy", lambda: df.sample(fraction=1.0, shuffle=True, seed=1).height, warmup=2, runs=5)
    timed("concat with itself, then copy", lambda: pl.concat([df, df], rechunk=True).height, warmup=2, runs=5,
          note="rechunk=True (a copy)")

    text_rows = min(rows, 200_000)
    texts = pl.Series(reference["value"].iloc[:text_rows].astype(str).tolist(), dtype=pl.String)
    timed(f"parse {text_rows} decimals from strings", lambda: texts.cast(pl.Float64).dtype, warmup=2, runs=5)
    assert np.array_equal(texts.cast(pl.Float64).to_numpy(), values[:text_rows])

    # Polars' DataFrame allows setting a cell (copy-on-write of the column); the filter, the group-by and the sort
    # computed again
    editable = df.clone()
    edits = [0]

    def edit_and_recompute():
        i = edits[0]
        editable[i % rows, "value"] = (i % 100) / 100.0
        edits[0] += 1
        f = editable.filter(value > 0.5)
        return f.group_by("category").agg(value.sum()).height + f.sort("value").height

    timed("edit a cell, read filter + group + sort again", edit_and_recompute, warmup=2, runs=5)

    csv_rows = min(rows, 200_000)
    csv_bytes = df.head(csv_rows).write_csv().encode()
    timed(f"parse CSV ({csv_rows} rows, {len(csv_bytes) >> 20} MB)", lambda: pl.read_csv(io.BytesIO(csv_bytes)).height,
          warmup=2, runs=5)
    csv_df = pl.read_csv(io.BytesIO(csv_bytes))
    assert csv_df.height == csv_rows and csv_df.schema["value"] == pl.Float64 and csv_df.schema["qty"] == pl.Int64
    timed(f"write CSV ({csv_rows} rows)", lambda: len(csv_df.write_csv()), warmup=2, runs=5)
    timed(f"write JSON ({csv_rows} rows)", lambda: len(csv_df.write_json()), warmup=2, runs=5)

    parquet_ops(out, rows, df, lambda path: pl.read_parquet(path).height,
                lambda buffer: df.write_parquet(buffer, compression="snappy"), "")

    # a key of many distinct values: about half as many as rows (the same keys as pandas')
    rng = np.random.default_rng(7)
    users = [f"user-{u}" for u in rng.integers(0, rows // 2, rows)]
    wide = pl.DataFrame({"user": users, "value": values})
    lookup_users = pl.DataFrame({"user": [f"user-{u}" for u in range(rows // 10)], "w": 1.0})
    timed("many keys: group by user, sum value", lambda: wide.group_by("user").agg(value.sum()).height,
          warmup=2, runs=5)
    assert wide.group_by("user").agg(value.sum()).height == len(set(users))
    timed("many keys: distinct users", lambda: wide.unique("user", keep="first", maintain_order=True).height,
          warmup=2, runs=5)
    timed("many keys: sort by user", lambda: wide.sort("user").height, warmup=2, runs=5)
    timed("many keys: inner join on user", lambda: wide.join(lookup_users, on="user")["w"].sum(), warmup=2, runs=5)

    size = df.estimated_size("mb")
    results.append(("retained heap (MB)", float(int(size)), "estimated_size()"))
    print(f"{'retained heap (MB)':<55} {size:10.0f} MB")

    suffix = f"-{threads}t" if threads else ""
    write_results(out / f"results-polars{suffix}.csv", f"polars{suffix.replace('-', '_')}")
    (out / f"environment-polars{suffix}.txt").write_text(
        f"Python {platform.python_version()}, polars {pl.__version__} ({pl.thread_pool_size()} threads), "
        f"{platform.system()} {platform.machine()}, {os.cpu_count()} processors, rows {rows}\n")


# ----------------------------------------------------------------------------------------------------------------------
# Geo

LV95 = "EPSG:2056"
CANTONS = ["AG", "AI", "AR", "BE", "BL", "BS", "FR", "GE", "GL", "GR", "JU", "LU", "NE",
           "NW", "OW", "SG", "SH", "SO", "SZ", "TG", "TI", "UR", "VD", "VS", "ZG", "ZH"]


def generate_geo(out: Path, polygons: int, points: int) -> None:
    import geopandas as gpd
    import shapely

    rng = np.random.default_rng(2056)
    # irregular hexagons of 20 to 200 m radius, in the extent of Switzerland in LV95
    cx = rng.uniform(2_485_000, 2_834_000, polygons)
    cy = rng.uniform(1_075_000, 1_296_000, polygons)
    radius = rng.uniform(20, 200, (polygons, 1)) * rng.uniform(0.7, 1.0, (polygons, 6))
    angles = np.linspace(0, 2 * np.pi, 6, endpoint=False) + rng.uniform(0, 1, (polygons, 1))
    xs = cx[:, None] + radius * np.cos(angles)
    ys = cy[:, None] + radius * np.sin(angles)
    rings = np.stack([np.concatenate([xs, xs[:, :1]], axis=1), np.concatenate([ys, ys[:, :1]], axis=1)], axis=2)
    geometry = shapely.polygons(rings)
    gdf = gpd.GeoDataFrame({
        "id": np.arange(polygons, dtype=np.int32),
        "canton": rng.choice(CANTONS, polygons),
        "value": rng.random(polygons).round(6),
    }, geometry=geometry, crs=LV95)

    out.mkdir(parents=True, exist_ok=True)
    gdf.to_file(out / "parcels.shp", engine="pyogrio", encoding="UTF-8")
    gdf.to_crs(4326).to_file(out / "polygons.geojson", driver="GeoJSON", engine="pyogrio")
    # the same polygons in WGS84 as GeoParquet (WKB, Snappy), the file both read
    gdf.to_crs(4326).to_parquet(out / "polygons.parquet", compression="snappy")
    # points over the same extent; a fifth of them dropped inside polygons so that the join finds something
    px = rng.uniform(2_485_000, 2_834_000, points)
    py = rng.uniform(1_075_000, 1_296_000, points)
    inside = rng.choice(polygons, points // 5)
    px[: points // 5] = cx[inside]
    py[: points // 5] = cy[inside]
    pd.DataFrame({"x": px.round(3), "y": py.round(3)}).to_csv(out / "points.csv", index=False)
    print(f"{polygons} polygons, {points} points → {out}")


def geo(out: Path) -> None:
    import geopandas as gpd
    import pyproj
    import shapely

    parcels = gpd.read_file(out / "parcels.shp", engine="pyogrio")
    n = len(parcels)
    print(f"geopandas {gpd.__version__}, shapely {shapely.__version__}, pyproj {pyproj.__version__}, {n} polygons")

    timed(f"read GeoJSON ({n} polygons)", lambda: len(gpd.read_file(out / "polygons.geojson", engine="pyogrio")),
          warmup=2, runs=5, note="pyogrio (GDAL)")
    timed(f"read Shapefile ({n} polygons, LV95)", lambda: len(gpd.read_file(out / "parcels.shp", engine="pyogrio")),
          warmup=2, runs=5, note="pyogrio (GDAL)")
    timed("read Shapefile, convert to WGS84",
          lambda: len(gpd.read_file(out / "parcels.shp", engine="pyogrio").to_crs(4326)), warmup=2, runs=5,
          note="to_crs (PROJ)")

    timed(f"reproject {n} polygons LV95 to WGS84", lambda: len(parcels.to_crs(4326)), warmup=2, runs=5, note="to_crs (PROJ)")
    timed("total area", lambda: parcels.area.sum(), warmup=2, runs=5, note="vectorized (GEOS)")
    timed("centroids", lambda: parcels.centroid.x.sum(), warmup=2, runs=5, note="vectorized (GEOS)")
    timed("bounds of all geometries", lambda: parcels.total_bounds, warmup=2, runs=5, note="vectorized (GEOS)")

    minx, miny, maxx, maxy = parcels.total_bounds
    w, h = maxx - minx, maxy - miny
    query = shapely.box(minx + w * 0.4, miny + h * 0.4, minx + w * 0.6, miny + h * 0.6)
    timed("intersects a query rectangle (no index)", lambda: int(parcels.intersects(query).sum()), warmup=2, runs=5,
          note="vectorized (GEOS)")
    geoms = parcels.geometry.values

    def tree_query():
        return len(shapely.STRtree(geoms).query(query, predicate="intersects"))

    timed("intersects a query rectangle (build STRtree + query)", tree_query, warmup=2, runs=5,
          note="shapely STRtree")
    timed("buffer 10 m, total area", lambda: parcels.buffer(10.0).area.sum(), warmup=1, runs=3,
          note="vectorized (GEOS)")

    xy = pd.read_csv(out / "points.csv")
    points = gpd.GeoDataFrame(geometry=gpd.points_from_xy(xy["x"], xy["y"]), crs=parcels.crs)
    timed(f"spatial join {len(points)} points within polygons",
          lambda: len(gpd.sjoin(points, parcels, predicate="within")), warmup=1, runs=3, note="sjoin (STRtree)")

    nearest = min(len(points), 20_000)
    some = points.iloc[:nearest]
    timed(f"nearest join {nearest} points to polygons", lambda: len(gpd.sjoin_nearest(some, parcels)), warmup=1, runs=3,
          note="sjoin_nearest")

    few = min(n, 5000)
    head = parcels.iloc[:few]
    timed(f"dissolve {few} polygons by canton (union)", lambda: len(head.dissolve(by="canton")), warmup=1, runs=3,
          note="dissolve")
    cells = [shapely.box(minx + w * (k % 20) / 20, miny + h * (k // 20) / 20, minx + w * (k % 20 + 1) / 20, miny + h * (k // 20 + 1) / 20)
             for k in range(400)]
    grid = gpd.GeoDataFrame({"cell": range(400)}, geometry=cells, crs=parcels.crs)
    timed(f"overlay {few} polygons with a grid of 400 cells (intersection)", lambda: len(gpd.overlay(head, grid)),
          warmup=1, runs=3, note="overlay")
    timed(f"clip {n} polygons to a rectangle", lambda: len(parcels.clip(query)), warmup=1, runs=3, note="clip")
    timed(f"write GeoJSON ({n} polygons)", lambda: len(parcels.to_json()), warmup=2, runs=5, note="to_json")

    # GeoParquet: polygons.parquet (the polygons in WGS84, written by generate-geo) read whole, then written with
    # Snappy in memory, as the Kotlin benchmark
    geoparquet = out / "polygons.parquet"
    if geoparquet.exists():
        timed(f"read GeoParquet ({n} polygons)", lambda: len(gpd.read_parquet(geoparquet)), warmup=2, runs=5,
              note="read_parquet (pyarrow)")
        polygons = gpd.read_parquet(geoparquet)

        def write_geoparquet():
            buffer = io.BytesIO()
            polygons.to_parquet(buffer, compression="snappy")
            return buffer.tell()

        timed(f"write GeoParquet ({n} polygons)", write_geoparquet, warmup=2, runs=5, note="to_parquet (pyarrow)")
        molap_written = out / "molap-written-polygons.parquet"
        if molap_written.exists():  # the file MOLAP wrote (GeoComparisonBenchmark), read by GeoPandas
            back = gpd.read_parquet(molap_written)
            assert len(back) == n and abs(back.geometry.area.sum() - polygons.geometry.area.sum()) < 1e-9 * n, \
                f"{molap_written}: {len(back)} rows, area {back.geometry.area.sum()} instead of {polygons.geometry.area.sum()}"
            print(f"{molap_written.name}: read by GeoPandas, {len(back)} polygons, the same area, crs {back.crs}")

    write_results(out / "results-geo-python.csv", "geopandas")
    environment(out, "environment-geopandas.txt",
                f", geopandas {gpd.__version__}, shapely {shapely.__version__} (GEOS {shapely.geos_version_string})")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["generate-geo", "parquet", "tabular", "polars", "geo"])
    parser.add_argument("out", type=Path, help="the directory of the data and the results")
    parser.add_argument("--skip-slow", action="store_true", help="leave out the row lambdas (seconds each in pandas)")
    parser.add_argument("--threads", type=int, default=None,
                        help="polars: the threads of its pool (POLARS_MAX_THREADS); results-polars-<n>t.csv")
    parser.add_argument("--polygons", type=int, default=int(os.environ.get("GEO_BENCHMARK_POLYGONS", 50_000)))
    parser.add_argument("--points", type=int, default=int(os.environ.get("GEO_BENCHMARK_POINTS", 200_000)))
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    if args.command == "generate-geo":
        generate_geo(args.out, args.polygons, args.points)
    elif args.command == "parquet":
        write_parquet_dataset(args.out)
    elif args.command == "tabular":
        tabular(args.out, args.skip_slow)
    elif args.command == "polars":
        if args.threads:
            os.environ["POLARS_MAX_THREADS"] = str(args.threads)  # read when polars is first imported
        polars_tabular(args.out, args.skip_slow, args.threads)
    else:
        geo(args.out)


if __name__ == "__main__":
    main()
