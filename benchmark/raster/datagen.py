# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The data of the raster benchmark (README.md): a raster of two bands, the zones of the zonal statistics and the
points to read values at.

    python datagen.py <cells> <dir>        e.g. 2.4e7 build/raster-benchmark/data

Writes into <dir>, for the data R1_<cells>:

- R1_<cells>.tif: a GeoTIFF of two bands of 32-bit floats on a grid of Swiss LV95 (EPSG:2056) from 2,480,000 to
  2,840,000 east and 1,070,000 to 1,310,000 north (360 by 240 km), of square cells of about <cells> in all (6000 by
  4000 cells of 60 m for 2.4e7), tiled by 256 by 256 and uncompressed; NoData -9999 in both bands in some round lakes.
  Band 1 a smooth field from 0 to 100 (waves of several lengths, and noise), band 2 one from 20 to 100 that falls
  where band 1 rises, so that (b2 - b1) / (b2 + b1) has no division by 0.
- R1_<cells>_zones.csv: id, xmin, ymin, xmax, ymax: 10,000 rectangles of 5 to 100 cells on a side, at random, their
  edges on those of the cells (so that a cell is either inside a zone or not: PostGIS takes the cells whose center is
  inside, MOLAP every cell by the share of it covered, which is then the same), some over the lakes, some overlapping.
- R1_<cells>_points.csv: id, x, y: 1,000,000 points at random inside the grid (in LV95), none on the edge of a cell,
  where PostGIS takes the cell to the west (north) and MOLAP the one to the east (south).

Seed 108, as the other benchmarks.
"""
import math
import sys
from pathlib import Path

import numpy as np
import rasterio
from rasterio.transform import from_origin

WEST, EAST, SOUTH, NORTH = 2_480_000.0, 2_840_000.0, 1_070_000.0, 1_310_000.0
NODATA = -9999.0
ZONES = 10_000
POINTS = 1_000_000


def grid(cells: float) -> tuple[int, int, float]:
    """The columns, rows and size of the cells (m) of about [cells] square cells over the extent, the size a whole
    number of meters."""
    size = round(math.sqrt((EAST - WEST) * (NORTH - SOUTH) / cells))
    return int((EAST - WEST) // size), int((NORTH - SOUTH) // size), float(size)


def main() -> None:
    cells_text, out = sys.argv[1], Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    name = f"R1_{cells_text}"
    width, height, size = grid(float(cells_text))
    rng = np.random.default_rng(108)

    # The fields, row by row from the north (as the GeoTIFF holds them), in strips to bound the memory
    xs = (WEST + (np.arange(width) + 0.5) * size) / 1000.0  # km
    lakes = rng.uniform([WEST, SOUTH, 2_000], [EAST, NORTH, 12_000], (60, 3))
    profile = dict(driver="GTiff", width=width, height=height, count=2, dtype="float32", nodata=NODATA,
                   crs="EPSG:2056", transform=from_origin(WEST, NORTH, size, size), tiled=True, blockxsize=256,
                   blockysize=256, interleave="band", compress="none", BIGTIFF="IF_SAFER")
    strip = 256
    with rasterio.open(out / f"{name}.tif", "w", **profile) as tif:
        for top in range(0, height, strip):
            rows = min(strip, height - top)
            ys = (NORTH - (top + np.arange(rows) + 0.5) * size) / 1000.0
            x, y = np.meshgrid(xs, ys)
            wave = (np.sin(x / 7.0) * np.cos(y / 11.0) + 0.5 * np.sin((x + y) / 3.0) + 0.25 * np.cos(x / 1.3 - y / 2.1)) / 1.75
            b1 = np.clip(50.0 + 45.0 * wave + rng.normal(0.0, 3.0, x.shape), 0.0, 99.99)
            b2 = np.clip(100.0 - 0.6 * b1 + rng.normal(0.0, 4.0, x.shape), 20.0, 100.0)
            wet = np.zeros(x.shape, dtype=bool)
            for lx, ly, r in lakes:
                wet |= (x * 1000.0 - lx) ** 2 + (y * 1000.0 - ly) ** 2 < r * r
            b1[wet] = NODATA
            b2[wet] = NODATA
            window = rasterio.windows.Window(0, top, width, rows)
            tif.write(b1.astype(np.float32), 1, window=window)
            tif.write(b2.astype(np.float32), 2, window=window)

    # Zones: rectangles of whole cells
    w = rng.integers(5, 101, ZONES)
    h = rng.integers(5, 101, ZONES)
    c0 = rng.integers(0, width - w + 1)
    r0 = rng.integers(0, height - h + 1)
    with open(out / f"{name}_zones.csv", "w") as f:
        f.write("id,xmin,ymin,xmax,ymax\n")
        for i in range(ZONES):
            xmin = WEST + c0[i] * size
            ymax = NORTH - r0[i] * size
            f.write(f"{i},{xmin:.0f},{ymax - h[i] * size:.0f},{xmin + w[i] * size:.0f},{ymax:.0f}\n")

    # Points: inside the grid, none on the edge of a cell (where the libraries take the cell on either side), written
    # in full (the shortest text that reads back as the same double)
    px = rng.uniform(WEST, WEST + width * size, POINTS)
    py = rng.uniform(NORTH - height * size, NORTH, POINTS)
    on_edge = (np.mod(px - WEST, size) == 0) | (np.mod(NORTH - py, size) == 0)
    assert not on_edge.any(), "a point on the edge of a cell"
    with open(out / f"{name}_points.csv", "w") as f:
        f.write("id,x,y\n")
        f.writelines(f"{i},{x!r},{y!r}\n" for i, (x, y) in enumerate(zip(px.tolist(), py.tolist())))
    print(f"{name}: {width} x {height} cells of {size:.0f} m, {ZONES} zones, {POINTS} points in {out}")


if __name__ == "__main__":
    main()
