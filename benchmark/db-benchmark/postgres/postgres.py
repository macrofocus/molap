#!/usr/bin/env python3
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""PostgreSQL's solution of the db-benchmark (benchmark/db-benchmark/README.md).

The questions of db-benchmark's groupby and join tasks as SQL, the same as its DuckDB solution
(duckdb/groupby-duckdb.py, join-duckdb.py) wherever PostgreSQL has the same function, run on the private server of
pg.sh (port 5499), each twice, the times appended to a time.csv in db-benchmark's format with the same check values.

    uv run --project benchmark/db-benchmark python benchmark/db-benchmark/postgres/postgres.py \\
        <groupby|join> <data name> <data dir> <time.csv>

The data is loaded with COPY into UNLOGGED tables (no write-ahead log), then VACUUM ANALYZE; not timed per question,
as in db-benchmark, but printed. Each answer is a table of its own, CREATE UNLOGGED TABLE ans AS SELECT ..., timed
until its rows are counted (as the DuckDB solution does), its check values computed from it, then dropped.
"""

import os
import platform
import socket
import sys
import time
import timeit
from decimal import Decimal

import psutil
import psycopg

PORT = int(os.environ.get("PG_PORT", "5499"))
assert PORT != 5432, "not the server on 5432"

task, data_name, data_dir, time_csv = sys.argv[1:5]
machine_type = os.environ.get("MACHINE_TYPE", "local")
solution = "postgres"
fun = "GROUP BY" if task == "groupby" else "JOIN"
cache = "TRUE"
on_disk = "FALSE"

con = psycopg.connect(host="localhost", port=PORT, user="postgres", dbname="postgres", autocommit=True,
                       prepare_threshold=None)  # no prepared statements: ans changes its columns
ver = con.execute("SHOW server_version").fetchone()[0].split()[0]
git = ""

HEADER = ["nodename", "batch", "timestamp", "task", "data", "in_rows", "question", "out_rows", "out_cols", "solution",
          "version", "git", "fun", "run", "time_sec", "mem_gb", "cache", "chk", "chk_time_sec", "comment", "on_disk",
          "machine_type"]


def str_round(x):
    """As db-benchmark's helpers: floats rounded to 3 decimals."""
    if isinstance(x, float):
        return str(round(x, 3))
    return str(x)


def number(x):
    """A check value as Python's: an integer (a Decimal of PostgreSQL's sums and counts) as int, else a float."""
    if x is None or isinstance(x, int):
        return x
    if isinstance(x, Decimal) and x == x.to_integral_value():
        return int(x)
    return float(x)


def write_log(question, in_rows, out_rows, out_cols, run, time_sec, mem_gb, chk, chk_time_sec):
    row = [platform.node(), os.environ.get("BATCH", ""), time.time(), task, data_name, in_rows, question, out_rows,
           out_cols, solution, ver, git, fun, run, round(time_sec, 3), round(mem_gb, 3), cache,
           ";".join(str_round(number(x)) for x in chk).replace(",", "_"),
           round(chk_time_sec, 3), "", on_disk, machine_type]
    append = os.path.isfile(time_csv) and os.path.getsize(time_csv) > 0
    with open(time_csv, "a" if append else "w") as f:
        if not append:
            f.write(",".join(HEADER) + "\n")
        f.write(",".join(str(x) for x in row) + "\n")


def server_memory_gb():
    """The resident memory of the server's processes (the postmaster and its children), in GB."""
    total = 0
    for p in psutil.process_iter(["name", "memory_info"]):
        if p.info["name"] and p.info["name"].startswith("postgres"):
            total += p.info["memory_info"].rss
    return total / 1024 ** 3


def load(table, columns, file):
    t = timeit.default_timer()
    con.execute(f"DROP TABLE IF EXISTS {table}")
    con.execute(f"CREATE UNLOGGED TABLE {table} ({columns})")
    con.execute(f"COPY {table} FROM '{os.path.abspath(file)}' (FORMAT csv, HEADER true)")
    con.execute(f"VACUUM ANALYZE {table}")
    n = con.execute(f"SELECT count(*) FROM {table}").fetchone()[0]
    print(f"loaded {table}: {n} rows in {timeit.default_timer() - t:.1f} s", flush=True)
    return n


def question(name, sql, chk_sql, in_rows):
    for run in (1, 2):
        con.execute("DROP TABLE IF EXISTS ans")
        t_start = timeit.default_timer()
        con.execute(f"CREATE UNLOGGED TABLE ans AS {sql}")
        nr = con.execute("SELECT count(*) FROM ans").fetchone()[0]
        nc = len(con.execute("SELECT * FROM ans LIMIT 0").description)
        t = timeit.default_timer() - t_start
        m = server_memory_gb()
        t_start = timeit.default_timer()
        chk = con.execute(chk_sql).fetchone()
        chkt = timeit.default_timer() - t_start
        write_log(name, in_rows, nr, nc, run, t, m, chk, chkt)
        print(f"{name}, run {run}: {t:.3f} s, {nr} rows, {nc} columns, chk {chk}", flush=True)
    con.execute("DROP TABLE IF EXISTS ans")


def join_to_tables(name):
    n = int(float(name.split("_")[1]))
    return [name.replace("NA", "1e%d" % len(str(n // d)[1:])) for d in (10 ** 6, 10 ** 3, 1)]


if task == "groupby":
    in_rows = load("x", "id1 text, id2 text, id3 text, id4 int4, id5 int4, id6 int4, v1 int4, v2 int4, v3 float8",
                   os.path.join(data_dir, data_name + ".csv"))
    Q = [
        ("sum v1 by id1", "SELECT id1, sum(v1) AS v1 FROM x GROUP BY id1",
         "SELECT sum(v1) AS v1 FROM ans"),
        ("sum v1 by id1:id2", "SELECT id1, id2, sum(v1) AS v1 FROM x GROUP BY id1, id2",
         "SELECT sum(v1) AS v1 FROM ans"),
        ("sum v1 mean v3 by id3", "SELECT id3, sum(v1) AS v1, avg(v3) AS v3 FROM x GROUP BY id3",
         "SELECT sum(v1) AS v1, sum(v3) AS v3 FROM ans"),
        ("mean v1:v3 by id4", "SELECT id4, avg(v1) AS v1, avg(v2) AS v2, avg(v3) AS v3 FROM x GROUP BY id4",
         "SELECT sum(v1) AS v1, sum(v2) AS v2, sum(v3) AS v3 FROM ans"),
        ("sum v1:v3 by id6", "SELECT id6, sum(v1) AS v1, sum(v2) AS v2, sum(v3) AS v3 FROM x GROUP BY id6",
         "SELECT sum(v1) AS v1, sum(v2) AS v2, sum(v3) AS v3 FROM ans"),
        ("median v3 sd v3 by id4 id5",
         "SELECT id4, id5, percentile_cont(0.5) WITHIN GROUP (ORDER BY v3) AS median_v3, stddev(v3) AS sd_v3 "
         "FROM x GROUP BY id4, id5",
         "SELECT sum(median_v3) AS median_v3, sum(sd_v3) AS sd_v3 FROM ans"),
        ("max v1 - min v2 by id3", "SELECT id3, max(v1) - min(v2) AS range_v1_v2 FROM x GROUP BY id3",
         "SELECT sum(range_v1_v2) AS range_v1_v2 FROM ans"),
        # PostgreSQL has no max(v3, 2): the two first of each group by a window function, as db-benchmark's ClickHouse
        # and Spark solutions do
        ("largest two v3 by id6",
         "SELECT id6, largest2_v3 FROM (SELECT id6, v3 AS largest2_v3, "
         "row_number() OVER (PARTITION BY id6 ORDER BY v3 DESC) AS order_v3 FROM x WHERE v3 IS NOT NULL) sub "
         "WHERE order_v3 <= 2",
         "SELECT sum(largest2_v3) AS largest2_v3 FROM ans"),
        ("regression v1 v2 by id2 id4", "SELECT id2, id4, power(corr(v1, v2), 2) AS r2 FROM x GROUP BY id2, id4",
         "SELECT sum(r2) AS r2 FROM ans"),
        ("sum v3 count by id1:id6",
         "SELECT id1, id2, id3, id4, id5, id6, sum(v3) AS v3, count(*) AS count FROM x "
         "GROUP BY id1, id2, id3, id4, id5, id6",
         "SELECT sum(v3) AS v3, sum(count) AS count FROM ans"),
    ]
elif task == "join":
    small, medium, big = join_to_tables(data_name)
    f = lambda name: os.path.join(data_dir, name + ".csv")
    in_rows = load("x", "id1 int8, id2 int8, id3 int8, id4 text, id5 text, id6 text, v1 float8", f(data_name))
    load("small", "id1 int8, id4 text, v2 float8", f(small))
    load("medium", "id1 int8, id2 int8, id4 text, id5 text, v2 float8", f(medium))
    load("big", "id1 int8, id2 int8, id3 int8, id4 text, id5 text, id6 text, v2 float8", f(big))
    chk = "SELECT sum(v1) AS v1, sum(v2) AS v2 FROM ans"
    Q = [
        ("small inner on int", "SELECT x.*, small.id4 AS small_id4, v2 FROM x JOIN small USING (id1)", chk),
        ("medium inner on int",
         "SELECT x.*, medium.id1 AS medium_id1, medium.id4 AS medium_id4, medium.id5 AS medium_id5, v2 "
         "FROM x JOIN medium USING (id2)", chk),
        ("medium outer on int",
         "SELECT x.*, medium.id1 AS medium_id1, medium.id4 AS medium_id4, medium.id5 AS medium_id5, v2 "
         "FROM x LEFT JOIN medium USING (id2)", chk),
        ("medium inner on factor",
         "SELECT x.*, medium.id1 AS medium_id1, medium.id2 AS medium_id2, medium.id4 AS medium_id4, v2 "
         "FROM x JOIN medium USING (id5)", chk),
        ("big inner on int",
         "SELECT x.*, big.id1 AS big_id1, big.id2 AS big_id2, big.id4 AS big_id4, big.id5 AS big_id5, "
         "big.id6 AS big_id6, v2 FROM x JOIN big USING (id3)", chk),
    ]
else:
    sys.exit(f"unknown task {task}")

print(f"{solution} {ver} on port {PORT}, {task} {data_name}: {in_rows} rows", flush=True)
for name, sql, chk_sql in Q:
    question(name, sql, chk_sql, in_rows)

for table in ("x", "small", "medium", "big", "ans"):
    con.execute(f"DROP TABLE IF EXISTS {table}")
con.close()
