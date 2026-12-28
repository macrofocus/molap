#!/usr/bin/env python3
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
Lines up the results of the benchmarks of MOLAP, Kotlin DataFrame, pandas, Polars and GeoPandas (standard library
only):

    python3 report.py OUT

reads results-jvm.csv, results-pandas.csv, results-polars.csv (all cores), results-polars-1t.csv (one thread),
results-geo-jvm.csv and results-geo-python.csv in OUT (those missing are left out), writes
results.md (the tables, Markdown) and results-all.csv (one row per operation, a column per library), and prints the
tables. Operations are matched by name, the numbers in a name (rows, megabytes) left out, since each side counts its
own CSV text.
"""

import csv
import re
import sys
from pathlib import Path


def key(name: str) -> str:
    return re.sub(r"\d[\d,.]*", "#", name).strip().lower()


def read(path: Path) -> dict[str, dict[str, str]]:
    if not path.exists():
        return {}
    with path.open(newline="") as f:
        return {key(row["operation"]): row for row in csv.DictReader(f)}


def number(text: str | None) -> float | None:
    try:
        return float(text) if text not in (None, "") else None
    except ValueError:
        return None


def fmt(value: float | None) -> str:
    if value is None:
        return "—"
    return f"{value:,.0f}" if value >= 100 else f"{value:.2f}"


def ratio(a: float | None, b: float | None) -> str:
    return f"{a / b:.2f}×" if a is not None and b else "—"


def main() -> None:
    out = Path(sys.argv[1] if len(sys.argv) > 1 else ".")
    jvm, pandas = read(out / "results-jvm.csv"), read(out / "results-pandas.csv")
    polars, polars_1t = read(out / "results-polars.csv"), read(out / "results-polars-1t.csv")
    geo_jvm, geo_py = read(out / "results-geo-jvm.csv"), read(out / "results-geo-python.csv")

    lines = []
    envs = [p.read_text().strip() for p in sorted(out.glob("environment-*.txt"))]
    if envs:
        lines += ["Environment:", ""] + [f"- {e}" for e in envs] + [""]

    all_rows = []
    if jvm or pandas or polars:
        lines += ["## Tabular operations (ms, median; lower is better)", "",
                  "Ratios above 1 mean MOLAP's column store is faster. Polars on all cores, and on one thread "
                  "(POLARS_MAX_THREADS=1).", "",
                  "| Operation | MOLAP legacy | MOLAP column store | Kotlin DataFrame | pandas | Polars | Polars 1 thread "
                  "| KDF / MOLAP | pandas / MOLAP | Polars / MOLAP | pandas note | Polars note |",
                  "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---|"]
        names = list(jvm) + [k for k in list(pandas) + list(polars) + list(polars_1t) if k not in jvm]
        names = list(dict.fromkeys(names))
        for k in names:
            j, p, q, q1 = jvm.get(k, {}), pandas.get(k, {}), polars.get(k, {}), polars_1t.get(k, {})
            legacy, store, kdf = number(j.get("molap_legacy_ms")), number(j.get("molap_store_ms")), number(j.get("kotlin_dataframe_ms"))
            pd_ms, pl_ms, pl1_ms = number(p.get("pandas_ms")), number(q.get("polars_ms")), number(q1.get("polars_1t_ms"))
            label = j.get("operation") or p.get("operation") or q.get("operation") or q1.get("operation")
            lines.append(f"| {label} | {fmt(legacy)} | {fmt(store)} | {fmt(kdf)} | {fmt(pd_ms)} | {fmt(pl_ms)} | {fmt(pl1_ms)} "
                         f"| {ratio(kdf, store)} | {ratio(pd_ms, store)} | {ratio(pl_ms, store)} | {p.get('pandas_note', '')} "
                         f"| {q.get('polars_note', '')} |")
            all_rows.append({"section": "tabular", "operation": label, "molap_legacy_ms": legacy, "molap_store_ms": store,
                             "kotlin_dataframe_ms": kdf, "pandas_ms": pd_ms, "polars_ms": pl_ms, "polars_1t_ms": pl1_ms,
                             "geopandas_ms": None})
        lines.append("")

    if geo_jvm or geo_py:
        lines += ["## Geospatial operations (ms, median; lower is better)", "",
                  "| Operation | MOLAP | GeoPandas | GeoPandas / MOLAP | How MOLAP does it | How GeoPandas does it |",
                  "|---|---:|---:|---:|---|---|"]
        names = list(geo_jvm) + [k for k in geo_py if k not in geo_jvm]
        for k in names:
            j, p = geo_jvm.get(k, {}), geo_py.get(k, {})
            m, g = number(j.get("molap_ms")), number(p.get("geopandas_ms"))
            label = j.get("operation") or p.get("operation")
            lines.append(f"| {label} | {fmt(m)} | {fmt(g)} | {ratio(g, m)} | {j.get('molap_note', '')} | {p.get('geopandas_note', '')} |")
            all_rows.append({"section": "geo", "operation": label, "molap_legacy_ms": None, "molap_store_ms": m,
                             "kotlin_dataframe_ms": None, "pandas_ms": None, "polars_ms": None, "polars_1t_ms": None,
                             "geopandas_ms": g})
        lines.append("")

    if not all_rows:
        sys.exit(f"no results in {out}")
    text = "\n".join(lines)
    (out / "results.md").write_text(text + "\n")
    with (out / "results-all.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(all_rows[0]))
        writer.writeheader()
        writer.writerows(all_rows)
    print(text)
    print(f"→ {out / 'results.md'}, {out / 'results-all.csv'}")


if __name__ == "__main__":
    main()
