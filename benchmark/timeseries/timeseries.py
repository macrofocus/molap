# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The pandas, Polars and DuckDB solutions of the time-series benchmark (README.md).

    python timeseries.py <pandas|polars|duckdb> <data name> <data dir> <time.csv>

e.g. `polars T1_1e7 build/timeseries-benchmark/data build/timeseries-benchmark/time.csv`. Each question is answered
twice (run 1, run 2), its answer materialised inside the timing, and its time and check values appended to the
time.csv in db-benchmark's format, as MOLAP's solution (jvm/) and data.table's (timeseries-datatable.R) do. Loading
the CSV and turning the times into each library's time type is not timed.
"""
from __future__ import annotations

import csv
import gc
import os
import platform
import socket
import sys
import time
from pathlib import Path

HEADER = ("nodename,batch,timestamp,task,data,in_rows,question,out_rows,out_cols,solution,version,git,fun,run,time_sec,"
          "mem_gb,cache,chk,chk_time_sec,comment,on_disk,machine_type").split(",")

QUESTIONS = [
    "diff price by id",
    "rolling mean 100 rows by id",
    "rolling sum 1 hour by id",
    "ewm mean span 20 by id",
    "resample 1 hour ohlcv by id",
    "asof join quotes by id",
]


def fmt(v) -> str:
    """A check value as db-benchmark's helpers write it: a float rounded to 3 decimals, an integer as it is."""
    if isinstance(v, float) or hasattr(v, "is_integer") and not isinstance(v, int):
        f = float(v)
        if f.is_integer() and abs(f) < 2**53:
            return str(int(f))
        return f"{f:.3f}".rstrip("0").rstrip(".")
    return str(int(v))


class Bench:
    def __init__(self, solution: str, version: str, data: str, time_csv: Path, in_rows: int):
        self.solution, self.version, self.data, self.time_csv, self.in_rows = solution, version, data, time_csv, in_rows

    def question(self, name: str, answer, check, shape):
        for run in (1, 2):
            gc.collect()
            start = time.perf_counter()
            ans = answer()
            t = time.perf_counter() - start
            c0 = time.perf_counter()
            chk = check(ans)
            rows, cols = shape(ans)
            ct = time.perf_counter() - c0
            self.log(name, rows, cols, run, t, ";".join(fmt(v) for v in chk), ct)
            print(f"{name}, run {run}: {t:.3f} s, {rows} rows, chk {';'.join(fmt(v) for v in chk)}", flush=True)
            del ans

    def log(self, question, out_rows, out_cols, run, t, chk, chk_time):
        new = not self.time_csv.exists() or self.time_csv.stat().st_size == 0
        self.time_csv.parent.mkdir(parents=True, exist_ok=True)
        with open(self.time_csv, "a", newline="") as f:
            w = csv.writer(f)
            if new:
                w.writerow(HEADER)
            w.writerow([socket.gethostname(), os.environ.get("BATCH", ""), f"{time.time():.3f}", "timeseries", self.data,
                        self.in_rows, question, out_rows, out_cols, self.solution, self.version, "", "", run, f"{t:.3f}",
                        "", "TRUE", chk, f"{chk_time:.3f}", "", "FALSE", os.environ.get("MACHINE_TYPE", "local")])


# ---- pandas ----------------------------------------------------------------------------------------------------------

def pandas_solution(data: str, d: Path, time_csv: Path):
    import pandas as pd

    def read(name):
        df = pd.read_csv(d / f"{data}_{name}.csv", engine="pyarrow")
        df["time"] = pd.to_datetime(df["time"], unit="ms")
        return df

    x, q = read("ticks"), read("quotes")
    b = Bench("pandas", pd.__version__, data, time_csv, len(x))
    s = lambda col: lambda a: [a[col].sum(), int(a[col].count())]
    shape = lambda a: (len(a), a.shape[1] if a.ndim > 1 else 1)

    b.question(QUESTIONS[0], lambda: x.groupby("id", sort=False)["price"].diff().rename("d").to_frame(), s("d"), shape)
    b.question(QUESTIONS[1], lambda: x.groupby("id", sort=False)["price"].rolling(100).mean().rename("r").to_frame(), s("r"), shape)
    b.question(QUESTIONS[2], lambda: x.groupby("id", sort=False).rolling("1h", on="time")["qty"].sum().rename("s").to_frame(), s("s"), shape)
    b.question(QUESTIONS[3], lambda: x.groupby("id", sort=False)["price"].ewm(span=20).mean().rename("e").to_frame(), s("e"), shape)
    b.question(QUESTIONS[4], lambda: x.groupby(["id", pd.Grouper(key="time", freq="1h")]).agg(
        open=("price", "first"), high=("price", "max"), low=("price", "min"), close=("price", "last"), volume=("qty", "sum")),
        lambda a: [a[c].sum() for c in ("open", "high", "low", "close", "volume")], shape)
    b.question(QUESTIONS[5], lambda: pd.merge_asof(x, q, on="time", by="id"), s("bid"), shape)


# ---- Polars ----------------------------------------------------------------------------------------------------------

def polars_solution(data: str, d: Path, time_csv: Path):
    import polars as pl

    def read(name):
        return pl.read_csv(d / f"{data}_{name}.csv").with_columns(pl.col("time").cast(pl.Datetime("ms")))

    x, q = read("ticks"), read("quotes")
    b = Bench("polars", pl.__version__, data, time_csv, x.height)
    s = lambda col: lambda a: [a[col].sum(), a[col].count()]
    shape = lambda a: (a.height, a.width)

    b.question(QUESTIONS[0], lambda: x.with_columns(d=pl.col("price").diff().over("id")), s("d"), shape)
    b.question(QUESTIONS[1], lambda: x.with_columns(r=pl.col("price").rolling_mean(100).over("id")), s("r"), shape)
    b.question(QUESTIONS[2], lambda: x.with_columns(s=pl.col("qty").rolling_sum_by("time", "1h").over("id")), s("s"), shape)
    b.question(QUESTIONS[3], lambda: x.with_columns(e=pl.col("price").ewm_mean(span=20).over("id")), s("e"), shape)
    b.question(QUESTIONS[4], lambda: x.group_by_dynamic("time", every="1h", group_by="id").agg(
        open=pl.col("price").first(), high=pl.col("price").max(), low=pl.col("price").min(), close=pl.col("price").last(),
        volume=pl.col("qty").sum()),
        lambda a: [a[c].sum() for c in ("open", "high", "low", "close", "volume")], shape)
    b.question(QUESTIONS[5], lambda: x.join_asof(q, on="time", by="id"), s("bid"), shape)


# ---- DuckDB ----------------------------------------------------------------------------------------------------------

def duckdb_solution(data: str, d: Path, time_csv: Path):
    import duckdb

    con = duckdb.connect()
    for name in ("ticks", "quotes"):
        con.execute(f"CREATE TABLE {name} AS SELECT * REPLACE (epoch_ms(time) AS time) FROM read_csv('{d / f'{data}_{name}.csv'}')")
    n = con.execute("SELECT count(*) FROM ticks").fetchone()[0]
    b = Bench("duckdb", duckdb.__version__, data, time_csv, n)

    # as db-benchmark's DuckDB solution: the answer created as a table, its check values queried from it
    def answer(sql):
        def run():
            con.execute(f"CREATE OR REPLACE TABLE ans AS {sql}")
            return "ans"
        return run

    def s(col):
        return lambda a: list(con.execute(f"SELECT sum({col}), count({col}) FROM {a}").fetchone())

    def shape(a):
        rows = con.execute(f"SELECT count(*) FROM {a}").fetchone()[0]
        cols = len(con.execute(f"SELECT * FROM {a} LIMIT 0").description)
        return rows, cols

    by = "PARTITION BY id ORDER BY time"
    b.question(QUESTIONS[0], answer(f"SELECT *, price - lag(price) OVER ({by}) AS d FROM ticks"), s("d"), shape)
    b.question(QUESTIONS[1], answer(
        f"SELECT *, CASE WHEN count(price) OVER w = 100 THEN avg(price) OVER w END AS r FROM ticks "
        f"WINDOW w AS ({by} ROWS BETWEEN 99 PRECEDING AND CURRENT ROW)"), s("r"), shape)
    # (t - 1 h, t]: the times are whole milliseconds, a RANGE frame holds both its bounds
    b.question(QUESTIONS[2], answer(
        f"SELECT *, sum(qty) OVER ({by} RANGE BETWEEN INTERVAL 3599999 MILLISECONDS PRECEDING AND CURRENT ROW) AS s FROM ticks"),
        s("s"), shape)
    b.question(QUESTIONS[4], answer(
        "SELECT id, time_bucket(INTERVAL 1 HOUR, time) AS time, arg_min(price, ticks.time) AS open, max(price) AS high, "
        "min(price) AS low, arg_max(price, ticks.time) AS close, sum(qty) AS volume FROM ticks GROUP BY ALL"),
        lambda a: list(con.execute(f"SELECT sum(open), sum(high), sum(low), sum(close), sum(volume) FROM {a}").fetchone()), shape)
    b.question(QUESTIONS[5], answer(
        "SELECT t.*, q.bid FROM ticks t ASOF LEFT JOIN quotes q ON t.id = q.id AND t.time >= q.time"), s("bid"), shape)


def main():
    solution, data, d, time_csv = sys.argv[1], sys.argv[2], Path(sys.argv[3]), Path(sys.argv[4])
    print(f"{solution} on Python {platform.python_version()}", flush=True)
    {"pandas": pandas_solution, "polars": polars_solution, "duckdb": duckdb_solution}[solution](data, d, time_csv)


if __name__ == "__main__":
    main()
