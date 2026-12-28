# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""
The TIFF files read by TiffReaderTest, written by GDAL (3.13, its Python bindings and numpy):

    /opt/homebrew/bin/python3 generate.py

Every image is 37 x 23 pixels (blocks of 16 x 16 or strips of 5 rows, so that the last ones are partial) and its
samples are computable from the band, row and column, see value() and TiffReaderTest:

- strips_none_u8.tif: uint8, strips, no compression, one band
- tiles_deflate_i16_pixel.tif: int16 (negative values too), tiles, DEFLATE, horizontal predictor, 3 bands interleaved
- tiles_lzw_f32_band.tif: float32, tiles, LZW, floating-point predictor, 2 bands one after the other (planar)
- strips_zstd_u16.tif: uint16, strips, ZSTD, horizontal predictor, 2 bands
- big_packbits_f64.tif: BigTIFF, float64, tiles, PackBits
- bigendian_lzw_i32.tif: big-endian, int32, LZW, horizontal predictor, 2 bands
- strips_deflate_i8.tif: int8, strips, DEFLATE
- tiles_deflate_f16.tif: float16, tiles, DEFLATE, floating-point predictor
- sparse_nodata_f32.tif: float32, tiles, only the first row of tiles written (the others empty: offset and size 0),
  NoData -9999
- georeferenced_lv95.tif: float32, EPSG:2056 (Swiss LV95), a pixel of 10 m from 2600000, 1200000, NoData -9999, the
  GDAL metadata of a band (description, scale, offset, unit) and of the dataset
- cog_deflate_u16.tif: a Cloud Optimized GeoTIFF of 300 x 200 pixels, tiles of 16, DEFLATE, overviews, EPSG:4326
- jpeg_u8.tif: uint8, JPEG (refused)
- strips_none_u1.tif: samples of 1 bit (NBITS=1, as GDAL's masks), strips, no compression: 1 where the value is a
  multiple of 3, else 0 (rows of 37 bits, each from a byte)
- tiles_deflate_u4_pixel.tif: samples of 4 bits (NBITS=4), tiles, DEFLATE, 2 bands interleaved: the value modulo 16
"""
import os

import numpy as np
from osgeo import gdal, osr

gdal.UseExceptions()

WIDTH, HEIGHT = 37, 23
HERE = os.path.dirname(os.path.abspath(__file__))


def value(band, row, column, dtype):
    """The sample of a band at a row and column, as TiffReaderTest computes it."""
    v = band * 1000 + row * 37 + column
    if dtype == np.uint8:
        return v % 251
    if dtype == np.int8:
        return v % 251 - 125
    if dtype == np.int16 or dtype == np.int32:
        return v - 500
    if dtype in (np.float16, np.float32, np.float64):
        return v + 0.25 if dtype != np.float16 else (v % 500) * 0.25
    return v


def image(bands, dtype, width=WIDTH, height=HEIGHT):
    rows, columns = np.mgrid[0:height, 0:width]
    return [np.vectorize(lambda r, c, b=b: value(b, r, c, dtype))(rows, columns).astype(dtype) for b in range(bands)]


GDAL_TYPES = {
    np.uint8: gdal.GDT_Byte, np.int8: gdal.GDT_Int8, np.int16: gdal.GDT_Int16, np.uint16: gdal.GDT_UInt16,
    np.int32: gdal.GDT_Int32, np.float16: gdal.GDT_Float16, np.float32: gdal.GDT_Float32, np.float64: gdal.GDT_Float64,
}


def write(name, dtype, bands=1, options=(), configure=None):
    path = os.path.join(HERE, name)
    if os.path.exists(path):
        os.remove(path)
    ds = gdal.GetDriverByName("GTiff").Create(path, WIDTH, HEIGHT, bands, GDAL_TYPES[dtype], list(options))
    if configure:
        configure(ds)
    for b, values in enumerate(image(bands, dtype)):
        ds.GetRasterBand(b + 1).WriteArray(values)
    ds = None


write("strips_none_u8.tif", np.uint8, options=["COMPRESS=NONE", "BLOCKYSIZE=5"])
write("tiles_deflate_i16_pixel.tif", np.int16, 3,
      ["TILED=YES", "BLOCKXSIZE=16", "BLOCKYSIZE=16", "COMPRESS=DEFLATE", "PREDICTOR=2", "INTERLEAVE=PIXEL"])
write("tiles_lzw_f32_band.tif", np.float32, 2,
      ["TILED=YES", "BLOCKXSIZE=16", "BLOCKYSIZE=16", "COMPRESS=LZW", "PREDICTOR=3", "INTERLEAVE=BAND"])
write("strips_zstd_u16.tif", np.uint16, 2, ["COMPRESS=ZSTD", "PREDICTOR=2", "BLOCKYSIZE=5"])
write("big_packbits_f64.tif", np.float64, options=["BIGTIFF=YES", "TILED=YES", "BLOCKXSIZE=16", "BLOCKYSIZE=16", "COMPRESS=PACKBITS"])
write("bigendian_lzw_i32.tif", np.int32, 2, ["ENDIANNESS=BIG", "COMPRESS=LZW", "PREDICTOR=2", "BLOCKYSIZE=5"])
write("strips_deflate_i8.tif", np.int8, options=["COMPRESS=DEFLATE", "BLOCKYSIZE=5"])
write("tiles_deflate_f16.tif", np.float16, options=["TILED=YES", "BLOCKXSIZE=16", "BLOCKYSIZE=16", "COMPRESS=DEFLATE", "PREDICTOR=3"])


def sparse():
    path = os.path.join(HERE, "sparse_nodata_f32.tif")
    if os.path.exists(path):
        os.remove(path)
    ds = gdal.GetDriverByName("GTiff").Create(path, WIDTH, HEIGHT, 1, gdal.GDT_Float32,
                                              ["TILED=YES", "BLOCKXSIZE=16", "BLOCKYSIZE=16", "SPARSE_OK=TRUE", "COMPRESS=DEFLATE"])
    band = ds.GetRasterBand(1)
    band.SetNoDataValue(-9999)
    band.WriteArray(image(1, np.float32)[0][0:16, :])
    ds = None


sparse()


def georeferenced(ds):
    srs = osr.SpatialReference()
    srs.ImportFromEPSG(2056)
    ds.SetProjection(srs.ExportToWkt())
    ds.SetGeoTransform([2600000, 10, 0, 1200000, 0, -10])
    ds.SetMetadataItem("TITLE", "A test <grid> & more")
    band = ds.GetRasterBand(1)
    band.SetNoDataValue(-9999)
    band.SetDescription("elevation")
    band.SetScale(0.5)
    band.SetOffset(100)
    band.SetUnitType("m")


write("georeferenced_lv95.tif", np.float32, options=["COMPRESS=DEFLATE", "TILED=YES", "BLOCKXSIZE=16", "BLOCKYSIZE=16"],
      configure=georeferenced)


def cog():
    width, height = 300, 200
    memory = gdal.GetDriverByName("MEM").Create("", width, height, 1, gdal.GDT_UInt16)
    srs = osr.SpatialReference()
    srs.ImportFromEPSG(4326)
    memory.SetProjection(srs.ExportToWkt())
    memory.SetGeoTransform([5, 0.01, 0, 48, 0, -0.01])
    memory.GetRasterBand(1).WriteArray(image(1, np.uint16, width, height)[0])
    path = os.path.join(HERE, "cog_deflate_u16.tif")
    if os.path.exists(path):
        os.remove(path)
    gdal.GetDriverByName("COG").CreateCopy(path, memory, options=["BLOCKSIZE=16", "COMPRESS=DEFLATE", "OVERVIEWS=AUTO", "OVERVIEW_RESAMPLING=NEAREST"])


cog()

write("jpeg_u8.tif", np.uint8, options=["COMPRESS=JPEG", "TILED=YES", "BLOCKXSIZE=16", "BLOCKYSIZE=16"])


def packed(name, bits, bands, options):
    """Samples of fewer than 8 bits, as TiffReaderTest computes them (u1, u4)."""
    path = os.path.join(HERE, name)
    if os.path.exists(path):
        os.remove(path)
    ds = gdal.GetDriverByName("GTiff").Create(path, WIDTH, HEIGHT, bands, gdal.GDT_Byte, [f"NBITS={bits}"] + options)
    rows, columns = np.mgrid[0:HEIGHT, 0:WIDTH]
    for b in range(bands):
        v = b * 1000 + rows * 37 + columns
        ds.GetRasterBand(b + 1).WriteArray(((v % 3 == 0) if bits == 1 else v % (1 << bits)).astype(np.uint8))
    ds = None


packed("strips_none_u1.tif", 1, 1, ["COMPRESS=NONE", "BLOCKYSIZE=5"])
packed("tiles_deflate_u4_pixel.tif", 4, 2, ["TILED=YES", "BLOCKXSIZE=16", "BLOCKYSIZE=16", "COMPRESS=DEFLATE", "INTERLEAVE=PIXEL"])

for name in sorted(os.listdir(HERE)):
    if name.endswith(".tif"):
        info = gdal.Info(os.path.join(HERE, name), format="json")
        print(name, os.path.getsize(os.path.join(HERE, name)), "bytes", info["size"],
              [b["type"] for b in info["bands"]], info.get("metadata", {}).get("IMAGE_STRUCTURE", {}))
