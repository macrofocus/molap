# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

import sys, os, datetime, decimal
import pyarrow as pa, pyarrow.parquet as pq
out = sys.argv[1]
os.makedirs(out, exist_ok=True)
n = 1200
cats = ["alpha", "beta", "gamma"]
cols = {
  "i32": pa.array([i * 7 - 1000 for i in range(n)], pa.int32()),
  "i64": pa.array([i * 1000000007 for i in range(n)], pa.int64()),
  "f32": pa.array([i / 4.0 for i in range(n)], pa.float32()),
  "f64": pa.array([None if i % 11 == 0 else i * 0.5 - 3.25 for i in range(n)], pa.float64()),
  "b": pa.array([i % 3 == 0 for i in range(n)], pa.bool_()),
  "s": pa.array([None if i % 7 == 0 else "row" + str(i) for i in range(n)], pa.string()),
  "cat": pa.array([cats[i % 3] for i in range(n)], pa.string()),
  "d": pa.array([datetime.date(2000, 1, 1) + datetime.timedelta(days=i) for i in range(n)], pa.date32()),
  "ts": pa.array([1600000000000 + i * 1000 for i in range(n)], pa.timestamp("ms", tz="UTC")),
  "tsu": pa.array([(1600000000000 + i) * 1000 + 123 for i in range(n)], pa.timestamp("us", tz="UTC")),
  "tsn": pa.array([(1600000000000 + i) * 1000000 for i in range(n)], pa.timestamp("ns")),
  "dec": pa.array([decimal.Decimal(i * 125) / 100 for i in range(n)], pa.decimal128(10, 2)),
  "li": pa.array([None if i % 13 == 0 else list(range(i, i + i % 4)) for i in range(n)], pa.list_(pa.int32())),
  "ls": pa.array([["a" + str(i), None] if i % 2 == 0 else ["b"] for i in range(n)], pa.list_(pa.string())),
  "bin": pa.array([bytes([i % 256, (i * 7) % 256]) for i in range(n)], pa.binary()),
  "i8": pa.array([(i % 256) - 128 for i in range(n)], pa.int8()),
  "i16": pa.array([i - 2500 for i in range(n)], pa.int16()),
  "u32": pa.array([4000000000 + i for i in range(n)], pa.uint32()),
}
table = pa.table(cols)
for codec in ["none", "gzip", "snappy", "zstd", "lz4", "brotli"]:
  for version in ["1.0", "2.0"]:
    pq.write_table(table, f"{out}/types_{codec}_v{version[0]}.parquet", compression=codec, data_page_version=version, data_page_size=1024, row_group_size=500)
pq.write_table(table, f"{out}/types_plain_v1.parquet", compression="none", use_dictionary=False, data_page_size=1024, row_group_size=500)
enc = {"i32": "DELTA_BINARY_PACKED", "i64": "DELTA_BINARY_PACKED", "s": "DELTA_LENGTH_BYTE_ARRAY", "cat": "DELTA_BYTE_ARRAY", "f64": "BYTE_STREAM_SPLIT", "f32": "BYTE_STREAM_SPLIT", "u32": "DELTA_BINARY_PACKED"}
for version in ["1.0", "2.0"]:
  pq.write_table(table, f"{out}/types_delta_v{version[0]}.parquet", compression="none", use_dictionary=False, column_encoding=enc, data_page_version=version, data_page_size=1024, row_group_size=500)
print("ok", sorted(os.listdir(out)))
