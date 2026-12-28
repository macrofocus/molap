# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
The Zarr stores read by ZarrReaderTest, written by zarr-python 3 (Zarr format 2 and 3), numcodecs and xarray:

    uv venv zarr-venv && VIRTUAL_ENV=zarr-venv uv pip install zarr numcodecs numpy xarray pandas
    zarr-venv/bin/python generate.py

Every array holds values computable from the flat index (C order) of the element, see value() and ZarrReaderTest:

- codecs_v2.zarr: Zarr 2, one array per compressor (Blosc with lz4, blosclz, lz4hc, zlib, zstd and no, byte or bit
  shuffle, with blocks smaller than the chunks; Zstd, GZip, Zlib, LZ4), per filter (Delta, FixedScaleOffset, Shuffle),
  big-endian, Fortran order, "/" separator, a missing chunk (fill value); consolidated metadata (.zmetadata)
- codecs_v3.zarr: Zarr 3, the same with the codecs of Zarr 3 (bytes, transpose, blosc, gzip, zstd, crc32c,
  sharding_indexed with the index at the end and at the start), dimension names; consolidated metadata
- climate_v2.zarr, climate_v3.zarr: an xarray dataset (time, lat, lon) of a temperature packed as int16 with
  scale_factor, add_offset and _FillValue, a time coordinate in "hours since 2024-01-01", and a precipitation in float32
- climate_v3.zip: climate_v3.zarr in a zip (a ZipStore)
- global_v2.zarr: a global grid laid out as ERA5 on Google Cloud: (time, longitude, latitude), latitudes from the
  south, longitudes from 0 to 357.5 every 2.5 degrees; value = latitude + longitude / 1000 + 100 time
- pacific_v2.zarr: a regional grid across the antimeridian, longitudes 100 to 260 east, latitudes 60 to -40; value =
  longitude
"""
import os
import shutil
import zipfile

import numcodecs
import numpy as np
import pandas as pd
import xarray as xr
import zarr
from zarr.codecs import (BloscCodec, BytesCodec, Crc32cCodec, GzipCodec, ShardingCodec, TransposeCodec, ZstdCodec)

HERE = os.path.dirname(os.path.abspath(__file__))
SHAPE = (20, 30)
CHUNKS = (16, 17)  # edge chunks are partial; 17 * 16 * 8 is not a multiple of the small Blosc blocks below


def value(shape, dtype):
    """Element i (flat, C order): i * 0.25 for floats, (i % 120) - 60 for signed integers, i % 120 for unsigned ones."""
    n = int(np.prod(shape))
    i = np.arange(n)
    dtype = np.dtype(dtype)
    if dtype.kind == "f":
        return (i * 0.25).astype(dtype).reshape(shape)
    if dtype.kind == "b":
        return (i % 3 == 0).reshape(shape)
    # Within the range of every integer type (int8 included), negative ones too for the signed types
    signed = dtype.kind == "i"
    return ((i % 120) - (60 if signed else 0)).astype(dtype).reshape(shape)


def fresh(name):
    path = os.path.join(HERE, name)
    shutil.rmtree(path, ignore_errors=True)
    return path


def codecs_v2():
    path = fresh("codecs_v2.zarr")
    root = zarr.open_group(path, mode="w", zarr_format=2)

    def array(name, dtype="float32", **kwargs):
        a = root.create_array(name, shape=SHAPE, chunks=CHUNKS, dtype=dtype, **kwargs)
        a[...] = value(SHAPE, dtype)

    for cname in ["lz4", "blosclz", "lz4hc", "zlib", "zstd"]:
        for shuffle, label in [(0, "noshuffle"), (1, "shuffle"), (2, "bitshuffle")]:
            for dtype in ["float32", "int16", "uint8", "float64"]:
                array(f"blosc_{cname}_{label}_{dtype}", dtype, compressors=numcodecs.Blosc(cname=cname, clevel=5, shuffle=shuffle))
        # Several blocks per chunk, the last one shorter
        array(f"blosc_{cname}_shuffle_blocks", "float64", compressors=numcodecs.Blosc(cname=cname, clevel=5, shuffle=1, blocksize=256))
        array(f"blosc_{cname}_bitshuffle_blocks", "int32", compressors=numcodecs.Blosc(cname=cname, clevel=5, shuffle=2, blocksize=256))
    array("zstd", compressors=numcodecs.Zstd(level=3))
    array("gzip", compressors=numcodecs.GZip(level=5))
    array("zlib", compressors=numcodecs.Zlib(level=5))
    array("lz4", compressors=numcodecs.LZ4())
    array("none", "int64", compressors=None)
    array("bigendian", ">f8", compressors=numcodecs.Zstd())
    array("fortran", "int32", compressors=numcodecs.Zstd(), order="F")
    array("slash", "float32", compressors=numcodecs.Zstd(), chunk_key_encoding={"name": "v2", "separator": "/"})
    array("delta", "int32", filters=[numcodecs.Delta(dtype="int32")], compressors=numcodecs.Zstd())
    array("fixedscaleoffset", "float64", filters=[numcodecs.FixedScaleOffset(offset=0, scale=4, dtype="float64", astype="int32")],
          compressors=numcodecs.Zstd())
    array("shufflefilter", "float32", filters=[numcodecs.Shuffle(elementsize=4)], compressors=numcodecs.Zlib())
    array("bool", "bool", compressors=numcodecs.Zstd())
    # Only the first chunk written: the others are the fill value
    a = root.create_array("missing", shape=SHAPE, chunks=CHUNKS, dtype="float32", fill_value=-1.5, compressors=numcodecs.Zstd())
    a[0:16, 0:17] = value(SHAPE, "float32")[0:16, 0:17]
    zarr.consolidate_metadata(path)


def codecs_v3():
    path = fresh("codecs_v3.zarr")
    root = zarr.open_group(path, mode="w", zarr_format=3)

    def array(name, dtype="float32", **kwargs):
        a = root.create_array(name, shape=SHAPE, chunks=CHUNKS, dtype=dtype, dimension_names=["y", "x"], **kwargs)
        a[...] = value(SHAPE, dtype)

    for cname in ["lz4", "blosclz", "zstd", "zlib"]:
        for shuffle in ["noshuffle", "shuffle", "bitshuffle"]:
            array(f"blosc_{cname}_{shuffle}", "float32", compressors=[BloscCodec(cname=cname, clevel=5, shuffle=shuffle)])
    array("zstd", compressors=[ZstdCodec(level=3)])
    array("gzip", "int16", compressors=[GzipCodec(level=5)])
    array("crc32c", "float64", compressors=[ZstdCodec(), Crc32cCodec()])
    array("bigendian", "float64", serializer=BytesCodec(endian="big"), compressors=[ZstdCodec()])
    array("transpose", "int32", filters=[TransposeCodec(order=(1, 0))], compressors=[ZstdCodec()])
    array("none", "uint16", compressors=None)
    array("int64", "int64", compressors=[ZstdCodec()])
    # Sharded: shards of 2 x 2 chunks of (8, 9), the index at the end (default) and at the start; the inner chunks
    # compressed, the shards not (their inner chunks are then read by ranges), and a shard compressed again as a whole
    for location in ["end", "start"]:
        a = root.create_array(f"sharded_{location}", shape=SHAPE, dtype="float32", dimension_names=["y", "x"],
                              chunks=(16, 18), compressors=None,
                              serializer=ShardingCodec(chunk_shape=(8, 9), codecs=[BytesCodec(), ZstdCodec()],
                                                       index_location=location))
        a[...] = value(SHAPE, "float32")
    a = root.create_array("sharded_compressed", shape=SHAPE, dtype="float32", dimension_names=["y", "x"],
                          chunks=(16, 18), compressors=[ZstdCodec()],
                          serializer=ShardingCodec(chunk_shape=(8, 9), codecs=[BytesCodec(), ZstdCodec()]))
    a[...] = value(SHAPE, "float32")
    a = root.create_array("sharded_missing", shape=SHAPE, dtype="float32", dimension_names=["y", "x"], fill_value=-1.5,
                          chunks=(16, 18), compressors=None,
                          serializer=ShardingCodec(chunk_shape=(8, 9), codecs=[BytesCodec(), ZstdCodec()]))
    a[0:8, 0:9] = value(SHAPE, "float32")[0:8, 0:9]
    a = root.create_array("missing", shape=SHAPE, chunks=CHUNKS, dtype="float32", fill_value=-1.5, compressors=[ZstdCodec()])
    a[0:16, 0:17] = value(SHAPE, "float32")[0:16, 0:17]
    nested = root.create_group("nested")
    b = nested.create_array("inner", shape=(5,), chunks=(2,), dtype="int8", compressors=[ZstdCodec()])
    b[...] = value((5,), "int8")
    zarr.consolidate_metadata(path)


def climate():
    times = pd.date_range("2024-01-01", periods=6, freq="6h")
    lat = np.linspace(48.0, 45.5, 11)  # north to south, as most grids
    lon = np.linspace(5.75, 10.75, 21)
    t, y, x = np.meshgrid(np.arange(len(times)), np.arange(len(lat)), np.arange(len(lon)), indexing="ij")
    temperature = (10.0 + 0.5 * t - 0.25 * y + 0.1 * x).astype("float64")
    temperature[0, 0, 0] = np.nan  # a missing value, written as the _FillValue
    precipitation = (0.01 * (t * 1000 + y * 100 + x)).astype("float32")
    ds = xr.Dataset(
        {
            "t2m": (("time", "lat", "lon"), temperature,
                    {"units": "degC", "long_name": "2 metre temperature", "standard_name": "air_temperature"}),
            "tp": (("time", "lat", "lon"), precipitation, {"units": "mm", "long_name": "Total precipitation"}),
        },
        coords={
            "time": times,
            "lat": ("lat", lat, {"units": "degrees_north", "standard_name": "latitude"}),
            "lon": ("lon", lon, {"units": "degrees_east", "standard_name": "longitude"}),
        },
        attrs={"title": "Synthetic Swiss temperature", "Conventions": "CF-1.8"},
    )
    encoding = {
        "t2m": {"dtype": "int16", "scale_factor": 0.01, "add_offset": 10.0, "_FillValue": -32768, "chunks": (2, 6, 8)},
        "tp": {"chunks": (3, 11, 21)},
        "time": {"units": "hours since 2024-01-01 00:00:00", "calendar": "proleptic_gregorian", "dtype": "int64"},
    }
    for fmt in [2, 3]:
        path = fresh(f"climate_v{fmt}.zarr")
        ds.to_zarr(path, mode="w", zarr_format=fmt, consolidated=True, encoding=encoding)
    zip_path = os.path.join(HERE, "climate_v3.zip")
    if os.path.exists(zip_path):
        os.remove(zip_path)
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_STORED) as z:
        root = os.path.join(HERE, "climate_v3.zarr")
        for folder, _, files in os.walk(root):
            for f in sorted(files):
                full = os.path.join(folder, f)
                z.write(full, os.path.relpath(full, root))


def global_grid():
    lon = np.arange(0, 360, 2.5)
    lat = np.arange(-90, 90.1, 2.5)
    t, x, y = np.meshgrid(np.arange(2), lon, lat, indexing="ij")
    value = (y + x / 1000 + 100 * t).astype("float32")
    ds = xr.Dataset(
        {"value": (("time", "longitude", "latitude"), value, {"units": "1"})},
        coords={"time": pd.date_range("2016-01-15", periods=2, freq="h"),
                "longitude": ("longitude", lon, {"units": "degrees_east"}),
                "latitude": ("latitude", lat, {"units": "degrees_north"})},
    )
    ds.to_zarr(fresh("global_v2.zarr"), mode="w", zarr_format=2, consolidated=True)


def pacific_grid():
    lon = np.arange(100, 260.1, 2.5)
    lat = np.arange(60, -40.1, -2.5)
    value = np.broadcast_to(lon, (len(lat), len(lon))).astype("float32")
    ds = xr.Dataset(
        {"value": (("lat", "lon"), value, {"units": "degrees_east"})},
        coords={"lat": ("lat", lat, {"units": "degrees_north"}), "lon": ("lon", lon, {"units": "degrees_east"})},
    )
    ds.to_zarr(fresh("pacific_v2.zarr"), mode="w", zarr_format=2, consolidated=True)


if __name__ == "__main__":
    codecs_v2()
    codecs_v3()
    climate()
    global_grid()
    pacific_grid()
    print("zarr", zarr.__version__, "numcodecs", numcodecs.__version__, "xarray", xr.__version__)
