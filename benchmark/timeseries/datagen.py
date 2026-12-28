# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The data of the time-series benchmark (README.md): ticks of 100 series and the quotes to join them with, as CSV.

    python datagen.py <rows> <dir>        e.g. 1e7 build/timeseries-benchmark/data

Writes <dir>/T1_<rows>_ticks.csv (id, time, price, qty) and <dir>/T1_<rows>_quotes.csv (id, time, bid), <rows> and a
fifth as many rows, both sorted by time. The times are milliseconds since the epoch, from 2026-01-05 00:00 UTC, all
different (gaps of 1 to 518 ms between the ticks, five times longer between the quotes: about 30 days for 1e7 rows),
so that no library's handling of ties changes a result; the id of each row one of S00 … S99 at random, so that every
series has a tick in every hour; prices and bids random walks in cents (exact in two decimals), qty 1 … 100.
"""
import sys
from pathlib import Path

import numpy as np
import pyarrow as pa
import pyarrow.csv as pacsv

SERIES = 100
START = 1_767_571_200_000  # 2026-01-05T00:00:00Z


def walk(rng, ids, n, start_cents):
    """A random walk in cents per series, in the order of the rows: steps of -2 … 2 cents."""
    steps = rng.integers(-2, 3, n, dtype=np.int64)
    order = np.argsort(ids, kind="stable")
    sorted_steps = np.cumsum(steps[order])
    counts = np.bincount(ids, minlength=SERIES)
    starts = np.concatenate([[0], np.cumsum(counts)[:-1]])
    before = np.zeros(SERIES, dtype=np.int64)
    nonempty = counts > 0
    before[nonempty] = sorted_steps[starts[nonempty]] - steps[order][starts[nonempty]]
    walked = np.empty(n, dtype=np.int64)
    walked[order] = sorted_steps - np.repeat(before, counts)
    return (start_cents + walked) / 100.0


def table(rng, n, mean_gap):
    ids = rng.integers(0, SERIES, n)
    times = START + np.cumsum(rng.integers(1, 2 * mean_gap, n, dtype=np.int64))
    names = np.array([f"S{i:02d}" for i in range(SERIES)])
    return ids, names[ids], times


def main():
    rows = int(float(sys.argv[1]))
    out = Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    tag = sys.argv[1]
    rng = np.random.default_rng(108)

    ids, names, times = table(rng, rows, 260)
    price = walk(rng, ids, rows, 10_000)
    qty = rng.integers(1, 101, rows, dtype=np.int64)
    pacsv.write_csv(pa.table({"id": names, "time": times, "price": price, "qty": qty}), out / f"T1_{tag}_ticks.csv")

    m = rows // 5
    qids, qnames, qtimes = table(rng, m, 1300)
    bid = walk(rng, qids, m, 10_000)
    pacsv.write_csv(pa.table({"id": qnames, "time": qtimes, "bid": bid}), out / f"T1_{tag}_quotes.csv")
    print(f"{rows} ticks until {np.datetime64(int(times[-1]), 'ms')}, {m} quotes until {np.datetime64(int(qtimes[-1]), 'ms')}")


if __name__ == "__main__":
    main()
