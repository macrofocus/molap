# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Writes build/dataframe-benchmark/dataset.csv as the JVM benchmark does, if it is missing: 1,000,000 rows of
id, category (cat-0 … cat-999), value (double in [0, 1)) and qty (int in [1, 50]). The values differ from those of the
JVM benchmark (another random generator); the shape and distributions are the same."""
import os
import random
import sys

rows = int(sys.argv[1]) if len(sys.argv) > 1 else 1_000_000
root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
path = os.path.join(root, "build", "dataframe-benchmark", "dataset.csv")
if os.path.exists(path):
    print(f"{path} exists")
    sys.exit(0)
os.makedirs(os.path.dirname(path), exist_ok=True)
rng = random.Random(42)
with open(path, "w") as f:
    f.write("id,category,value,qty\n")
    for i in range(rows):
        f.write(f"{i},cat-{rng.randrange(1000)},{rng.random()!r},{rng.randint(1, 50)}\n")
print(f"wrote {path}")
