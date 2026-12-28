/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalEncodingApi::class)

package org.molap.geometry

import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKTReader
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.toCrs
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * GeoTIFF grids of PROJ: three made for the test (the shifts of the NTv2 test, over Switzerland) in the variants of
 * TIFF a grid may take, and the longitudes and latitudes PROJ 9.8 gives with the same files (+nadgrids). PROJ's own
 * CHENyx06 and OSTN15 (cdn.proj.org) were read the same, within 0.01 mm of PROJ at 50 points, forward and back.
 * - A: two sub-grids (0.5° and 0.1° around Bern) in two images, DEFLATE with the floating-point predictor, tiles of
 *   16, bands separate, Float32, longitudes positive west (said in the first image only), little-endian;
 * - B: big-endian, LZW with the horizontal predictor, Int16 with a scale and offsets, strips of 3 rows, bands
 *   interleaved, the tie point at the corner of the first pixel (PixelIsArea);
 * - C: BigTIFF, uncompressed Float64, strips of 2 rows, bands separate.
 */
class GeoTiffGridTest {
    private val a = Base64.decode(A)
    private val b = Base64.decode(B)
    private val c = Base64.decode(GeoTiffGridTestFiles.C)

    /** For each file: a longitude and latitude, and those PROJ gives through the grid. */
    private val references = mapOf(
        "A" to listOf(
            doubleArrayOf(7.43863, 46.95108, 7.439476618272, 46.951585778974),
            doubleArrayOf(9.9, 45.3, 9.900756509224, 45.300362961571),
            doubleArrayOf(5.2, 47.75, 5.200905584940, 47.750572695739),
            doubleArrayOf(7.55, 46.25, 7.550819780894, 46.250480229828),
            doubleArrayOf(10.6, 47.1, 10.600808044342, 47.100388493611),
        ),
        "B" to listOf(
            doubleArrayOf(7.43863, 46.95108, 7.439476608153, 46.951580645857),
            doubleArrayOf(9.9, 45.3, 9.900756255541, 45.300362922228),
            doubleArrayOf(5.2, 47.75, 5.200905777779, 47.750573027765),
            doubleArrayOf(7.55, 46.25, 7.550819777801, 46.250477444428),
            doubleArrayOf(10.6, 47.1, 10.600808072216, 47.100388399989),
        ),
        "C" to listOf(
            doubleArrayOf(7.43863, 46.95108, 7.439476643500, 46.951579847980),
            doubleArrayOf(9.9, 45.3, 9.900757146034, 45.300363020200),
            doubleArrayOf(5.2, 47.75, 5.200905287937, 47.750572061232),
            doubleArrayOf(7.55, 46.25, 7.550820022798, 46.250476651717),
            doubleArrayOf(10.6, 47.1, 10.600807925600, 47.100389168810),
        ),
    )

    @Test
    fun shiftsAsProjInEveryVariant() {
        val result = DoubleArray(2)
        for ((name, bytes) in listOf("A" to a, "B" to b, "C" to c)) {
            val grid = GeoTiffGrid.parse(bytes)
            for (r in references.getValue(name)) {
                assertTrue(grid.forward(r[0], r[1], result), "$name: ${r[0]}, ${r[1]} in the grid")
                assertEquals(r[2], result[0], 1e-9, "$name: longitude of ${r[0]}, ${r[1]}")
                assertEquals(r[3], result[1], 1e-9, "$name: latitude of ${r[0]}, ${r[1]}")
            }
        }
    }

    @Test
    fun readsSubGridsAndMetadata() {
        val grid = GeoTiffGrid.parse(a)
        assertEquals(2, grid.subGridCount)
        assertEquals("TEST", grid.metadata["grid_name"])
        assertEquals("HORIZONTAL_OFFSET", grid.metadata["TYPE"])
        assertTrue(grid.contains(7.5, 46.5))
        assertFalse(grid.contains(11.5, 46.5))
        assertEquals(1, GeoTiffGrid.parse(c).subGridCount)
    }

    @Test
    fun inverseOfTheShift() {
        val shifted = DoubleArray(2)
        val back = DoubleArray(2)
        for (grid in listOf(GeoTiffGrid.parse(a), GeoTiffGrid.parse(b))) {
            for (lon in listOf(5.2, 7.43863, 7.95, 10.8)) for (lat in listOf(45.1, 46.5, 46.95108, 47.9)) {
                assertTrue(grid.forward(lon, lat, shifted))
                assertTrue(grid.inverse(shifted[0], shifted[1], back))
                assertEquals(lon, back[0], 1e-11)
                assertEquals(lat, back[1], 1e-11)
            }
        }
    }

    @Test
    fun theSameShiftsAsTheNtv2GridOfTheSameField() {
        // the NTv2 test grid holds the same shifts (in seconds, longitudes positive west): the same results, within
        // the rounding of the shifts to Float32
        val ntv2 = Ntv2Grid.parse(Base64.decode(Ntv2GridTestFiles.LITTLE))
        val tiff = GeoTiffGrid.parse(a)
        val x = DoubleArray(2)
        val y = DoubleArray(2)
        for (lon in listOf(5.3, 7.43863, 7.77, 10.9)) for (lat in listOf(45.2, 46.33, 46.95108, 47.8)) {
            assertTrue(ntv2.forward(lon, lat, x))
            assertTrue(tiff.forward(lon, lat, y))
            assertEquals(x[0], y[0], 1e-9)
            assertEquals(x[1], y[1], 1e-9)
        }
    }

    @Test
    fun coordinateSystemsAndDataFramesThroughTheGrid() {
        val bessel = CoordinateSystem.parse(
            """GEOGCS["Bessel",DATUM["Bessel",SPHEROID["Bessel 1841",6377397.155,299.1528128]],PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433]]""",
        )!!.withGrid(GeoTiffGrid.parse(a))
        val r = references.getValue("A")[0]
        val wgs84 = bessel.toWgs84(r[0], r[1])
        assertEquals(r[2], wgs84[0], 1e-9)
        assertEquals(r[3], wgs84[1], 1e-9)
        val back = bessel.fromWgs84(r[2], r[3])
        assertEquals(r[0], back[0], 1e-10)
        assertEquals(r[1], back[1], 1e-10)

        val editable = MutableColumnStoreDataFrame(columnStoreOf("geometry" to dataColumnOf(Geometry::class, listOf(WKTReader().read("POINT (${r[0]} ${r[1]})")))))
        val shifted = editable.toCrs("geometry", CoordinateSystem.WGS84_DEGREES, bessel)
        assertEquals(r[2], (shifted.getValueAt(0, "geometry") as Geometry).coordinate!!.x, 1e-9)
        val s = references.getValue("A")[3]
        editable.setValueAt(0, "geometry", WKTReader().read("POINT (${s[0]} ${s[1]})"))
        assertEquals(s[3], (shifted.getValueAt(0, "geometry") as Geometry).coordinate!!.y, 1e-9)
    }

    @Test
    fun rejectsWhatIsNotAGridOfShifts() {
        assertFailsWith<IllegalArgumentException> { GeoTiffGrid.parse(ByteArray(4)) }
        assertFailsWith<IllegalArgumentException> { GeoTiffGrid.parse("NOT A TIFF FILE AT ALL".encodeToByteArray()) }
        assertFailsWith<IllegalArgumentException> { GeoTiffGrid.parse(a.copyOf(a.size / 2)) }
        // a grid of another TYPE: the metadata of A said otherwise
        val pattern = "HORIZONTAL_OFFSET".encodeToByteArray()
        val at = (0..a.size - pattern.size).first { i -> pattern.indices.all { a[i + it] == pattern[it] } }
        val other = a.copyOf().also { "VERTICAL_OFFSET__".encodeToByteArray().copyInto(it, at) }
        assertFailsWith<IllegalArgumentException> { GeoTiffGrid.parse(other) }
    }

    private companion object {
        const val A = "SUkqAAgAAAAWAAABBAABAAAADQAAAAEBBAABAAAABwAAAAIBAwACAAAAIAAgAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAgAAAB" +
            "oBBQABAAAAFgEAABsBBQABAAAAHgEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAAJgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAACAAAAMgEAAEUBAwACAAAAGQGnAFIBAwABAAAAAAAAAFMBAwACAAAAAwADAA6DDAADAAAAOgEAAIKEDAAGAAAAUg" +
            "EAAK+HAwAQAAAAggEAAICkAgDRAQAAogEAAEAFAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAgAMAAJkEAAAAAAAAAADgPwAAAAAAAOA/" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAUQAAAAAAAAEhAAAAAAAAAAAABAAEAAAADAAAEAAABAAIAAQQAAAEAAgAACA" +
            "AAAQDmEDxHREFMTWV0YWRhdGE+CiAgPEl0ZW0gbmFtZT0iVFlQRSI+SE9SSVpPTlRBTF9PRkZTRVQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iZ3Jp" +
            "ZF9uYW1lIj5URVNUPC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5hcmMtc2Vjb25kPC" +
            "9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjAiIHJvbGU9ImRlc2NyaXB0aW9uIj5sYXRpdHVkZV9vZmZzZXQ8L0l0" +
            "ZW0+CiAgPEl0ZW0gbmFtZT0icG9zaXRpdmVfdmFsdWUiIHNhbXBsZT0iMSI+d2VzdDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2" +
            "FtcGxlPSIxIiByb2xlPSJ1bml0dHlwZSI+YXJjLXNlY29uZDwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxlPSIxIiBy" +
            "b2xlPSJkZXNjcmlwdGlvbiI+bG9uZ2l0dWRlX29mZnNldDwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAAAAAAAAAAAAAAAAAB4nO2QIU/DQACFX5" +
            "bAD8AR2jl+AwQEUwRFSLYKguoEQUATWCfQCCr4AygEjiLuDJaQ4EkQBBSBZeKaqSVbr+163V23rtsqZ/f8976XVwGQYJw3YFUIEQbc933O+QFQ" +
            "+tEv1ykzNc30yBHwZWy939s1vd/Ta/YdUMnplC8lIgolqgqCQ+Dju/VHiad4Rl+AR+PUadjVcq8v+S6wh6lIPonjKMj8BrBNd/5J5teBX9e6ba" +
            "T+ctU+LvJcDKIw8Ef+E+Az5xm9Aa7dC0fxqf+1yHclr/xc8SZwTnblflbXNuqMeMCaazlXTblf+pubRb4TK/94/xmwMr1f/vc82T/6b55vq/3Z" +
            "fxbwkPrz//afrJn/lllmkQwBMzLHAXic7dAhCgJBFMbxf1LxBAZPoGJZMAkKIgoGgwewvTmH0eoNrFYvMMFgMQgbvIPgDZy1LOyHL27dFwY+eD" +
            "++mYnIzGGXipSK8oiQWTAL5QFkEg2If36r/gZ73c/hXCULJ+836u+wlHX7wFf9xPtVpVN6QE/qrQ9dzQPvF+qf0NG+IRzUX72f6f1zWOv733DR" +
            "fPR+qv0vaGnfGNr6HyOaaabW/ADp+q8BFQAAAQQAAQAAAAsAAAABAQQAAQAAAAsAAAACAQMAAgAAACAAIAADAQMAAQAAAAgAAAAGAQMAAQAAAA" +
            "EAAAAVAQMAAQAAAAIAAAAaAQUAAQAAAEIGAAAbAQUAAQAAAEoGAAAcAQMAAQAAAAIAAAAoAQMAAQAAAAEAAAAxAQIADAAAAFIGAAA9AQMAAQAA" +
            "AAMAAABCAQQAAQAAABAAAABDAQQAAQAAABAAAABEAQQAAgAAAF4GAABFAQMAAgAAADgB7ABSAQMAAQAAAAAAAABTAQMAAgAAAAMAAwAOgwwAAw" +
            "AAAGYGAACChAwABgAAAH4GAACvhwMAEAAAAK4GAAAAAAAAAQAAAAEAAAABAAAAAQAAAHRpZmZmaWxlLnB5ANAGAAAICAAAmpmZmZmZuT+amZmZ" +
            "mZm5PwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAHEAAAAAAAIBHQAAAAAAAAAAAAQABAAAAAwAABAAAAQACAAEEAAABAA" +
            "IAAAgAAAEA5hAAAHics2eAg4Mg4vV/Rob///7+/fvvvwqI77LeU1zr7efVZv457CD+08jVnxapxDdEhe8WAfHt0fS/ZGBgBOr/8/f/f1UQ/+86" +
            "L3FNoH5zv1w/EN8cqH+hKlj/IWz6XwAxxH4GNRB/K1C/1ttPa8z8cqeB+J1g/XGNQP0F2PQ/R+hXB/Fzwe4H6vfPuQfi345YA9LfEB2+Ww6b/m" +
            "cQ///59++/JoivhnA/2D+6CP1nsOl/AiL+/fkL9L8WiHkP4f5cEL8eob8Km/7HCPdrg/jTEO7fCuJfiITr18Cm/xE8/hh0QHx/hPv/gPhKCP3X" +
            "sOl/+B8Sf0D/64H47Aj3u4D4JZGrP0P1t2DTfx/m/v//9UH8/Qj394D4xxD6jbDpv4fwvwGIX4Fw/2UQXwKuf9dDhlFAMQAAOJjiAXic7ZC7Dg" +
            "FREIZPJyI6W/AAIqJTul8eQTR0Ep2XEFGLRkg01GbjCdypJDoa8Rwq8p9dM4lMpzW7meTLOd/M7r82XEW0qjEv/12BH4Ry0WrgUSTi+M8UvP72" +
            "XzzAHgXFT4LHML0BE82vsO8dpelTrr2Udni/0fwyf77ZgJv+ciK6gs/itzW/JP4W3Bd/Ab6w7rQ0vyj57cBL/n3qgueyf6D5BfH34DvrVAe74v" +
            "dUX/I/gEMcHyXADc9Fu2l+XvK3foa4nuCw7I9rfk7yO4I74p/AKckvoPlZu9oOsPdn4g/BMdkfNf/6ud5WeKAB"
        const val B = "TU0AKgAAAAgAFQEAAAQAAAABAAAAGQEBAAQAAAABAAAADQECAAMAAAACABAAEAEDAAMAAAABAAUAAAEGAAMAAAABAAEAAAERAAQAAAAFAAABCg" +
            "EVAAMAAAABAAIAAAEWAAQAAAABAAAAAwEXAAMAAAAFAAABHgEaAAUAAAABAAABKAEbAAUAAAABAAABMAEcAAMAAAABAAEAAAEoAAMAAAABAAEA" +
            "AAExAAIAAAAMAAABOAE9AAMAAAABAAIAAAFSAAMAAAABAAAAAAFTAAMAAAACAAIAAoMOAAwAAAADAAABRISCAAwAAAAGAAABXIevAAMAAAAQAA" +
            "ABjKSAAAIAAAJhAAABrAAAAAAAAAQQAAAEnQAABSoAAAW3AAAGRACNAI0AjQCNADoAAAABAAAAAQAAAAEAAAABdGlmZmZpbGUucHkAP9AAAAAA" +
            "AAA/0AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAQBOAAAAAAABASBAAAAAAAAAAAAAAAAAAAAEAAQAAAAMEAAAAAAEAAg" +
            "QBAAAAAQABCAAAAAABEOY8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbWU9IlRZUEUiPkhPUklaT05UQUxfT0ZGU0VUPC9JdGVtPgogIDxJdGVt" +
            "IG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5hcmMtc2Vjb25kPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSV" +
            "BUSU9OIiBzYW1wbGU9IjAiIHJvbGU9ImRlc2NyaXB0aW9uIj5sYXRpdHVkZV9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUi" +
            "IHNhbXBsZT0iMSIgcm9sZT0idW5pdHR5cGUiPmFyYy1zZWNvbmQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMS" +
            "Igcm9sZT0iZGVzY3JpcHRpb24iPmxvbmdpdHVkZV9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iU0NBTEUiIHNhbXBsZT0iMCIgcm9sZT0i" +
            "c2NhbGUiPjAuMDAwMTwvSXRlbT4KICA8SXRlbSBuYW1lPSJPRkZTRVQiIHNhbXBsZT0iMCIgcm9sZT0ib2Zmc2V0Ij4xLjU8L0l0ZW0+CiAgPE" +
            "l0ZW0gbmFtZT0iU0NBTEUiIHNhbXBsZT0iMSIgcm9sZT0ic2NhbGUiPjAuMDAwMTwvSXRlbT4KICA8SXRlbSBuYW1lPSJPRkZTRVQiIHNhbXBs" +
            "ZT0iMSIgcm9sZT0ib2Zmc2V0Ij4zLjA8L0l0ZW0+CjwvR0RBTE1ldGFkYXRhPgAAAACABcZgtcP9av9Bv9Lwh/nqGF+GEWGCuGBSEP5/xd1xdt" +
            "RdlRdfRdZxdWRdTRdRyiTSSRSCPRyNQgLDkFJSDQyFwmHQmIQmJQmKQmLIOMTGiR2iR+iSGiSOiSWiSeiSmpyuny2ly+j0YKj8EmKbwmcw2HxG" +
            "JxWLxmiRut0mXU2WVGVVW5Ve4Vm3W1/WyAiABQiggSv9av9Bv9Lwh/nqGF+GEWGCuGBSEP5/xd1xdtRdlRdfRdZxdWRdTRdRyiTSSRSCPRyNQg" +
            "JksDOGDQyFwmHQmIQmJQmKQmLIOMTGiR2iR+iSGiSOiSWiSeiSmpyuny2ly+j0YJFECpubwmcw2HxGJxWLxmiRut0mXU2WVGVVW5Ve4Vm3W1/W" +
            "yAiABErgQqP9av9Bv9Lwh/nqGF+GEWGCuGBSEP5/xd1xdtRdlRdfRdZxdWRdTRdRyiTSSRSCPRyNQgIF0BhODQyFwmHQmIQmJQmKQmLIOMTGiR" +
            "2iR+iSGiSOiSWiSeiSmpyuny2ly+j0YHmMAx2Dwmcw2HxGJxWLxmiRut0mXU2WVGVVW5Ve4Vm3W1/WyAiAA40gBWv9av9Bv9Lwh/nqGF+GEWGC" +
            "uGBSEP5/xd1xdtRdlRdfRdZxdWRdTRdRyiTSSRSCPRyNQgGm9/pCDQyFwmHQmIQmJQmKQmLIOMTGiR2iR+iSGiSOiSWiSeiSmpyuny2ly+j0YG" +
            "HV/Iabwmcw2HxGJxWLxmiRut0mXU2WVGVVW5Ve4Vm3W1/WyAiAAs9v1Jv9av9Bv9Lwh/nqGF+GEWGCuGBSEP5/xd1xdtRdlRdfRdZxdWRdTRdR" +
            "yiTSSRSCPRyNQiAg"

    }
}

/** The third GeoTIFF of the tests (a grid of horizontal shifts), shared with VerticalGridTest. */
internal object GeoTiffGridTestFiles {
    const val C = "SUkrAAgAAAAQAAAAAAAAABQAAAAAAAAAAAEEAAEAAAAAAAAABwAAAAAAAAABAQQAAQAAAAAAAAAEAAAAAAAAAAIBAwACAAAAAAAAAEAAQAAAAA" +
        "AAAwEDAAEAAAAAAAAAAQAAAAAAAAAGAQMAAQAAAAAAAAABAAAAAAAAABEBEAAEAAAAAAAAALABAAAAAAAAFQEDAAEAAAAAAAAAAgAAAAAAAAAW" +
        "AQQAAQAAAAAAAAACAAAAAAAAABcBAwAEAAAAAAAAAHAAcABwAHAAGgEFAAEAAAAAAAAAAQAAAAEAAAAbAQUAAQAAAAAAAAABAAAAAQAAABwBAw" +
        "ABAAAAAAAAAAIAAAAAAAAAKAEDAAEAAAAAAAAAAQAAAAAAAAAxAQIADAAAAAAAAADQAQAAAAAAAFIBAwABAAAAAAAAAAAAAAAAAAAAUwEDAAIA" +
        "AAAAAAAAAwADAAAAAAAOgwwAAwAAAAAAAADcAQAAAAAAAIKEDAAGAAAAAAAAAPQBAAAAAAAAr4cDABAAAAAAAAAAJAIAAAAAAACApAIAdwEAAA" +
        "AAAABEAgAAAAAAAAAAAAAAAAAAwAMAAAAAAAAwBAAAAAAAAKAEAAAAAAAAEAUAAAAAAAB0aWZmZmlsZS5weQAAAAAAAADwPwAAAAAAAPA/AAAA" +
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAUQAAAAAAAAEhAAAAAAAAAAAABAAEAAAADAAAEAAABAAIAAQQAAAEAAgAACAAAAQ" +
        "DmEDxHREFMTWV0YWRhdGE+CiAgPEl0ZW0gbmFtZT0iVFlQRSI+SE9SSVpPTlRBTF9PRkZTRVQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZ" +
        "UEUiIHNhbXBsZT0iMCIgcm9sZT0idW5pdHR5cGUiPmFyYy1zZWNvbmQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT" +
        "0iMCIgcm9sZT0iZGVzY3JpcHRpb24iPmxhdGl0dWRlX29mZnNldDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIxIiBy" +
        "b2xlPSJ1bml0dHlwZSI+YXJjLXNlY29uZDwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxlPSIxIiByb2xlPSJkZXNjcm" +
        "lwdGlvbiI+bG9uZ2l0dWRlX29mZnNldDwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAAAAAAAaRxAwVrAAEDeOm9KDF8AQJ83P91XUP8/ZTR02JBj" +
        "/T8zMzMzMzP7PwEy8o3VAvk/xy4niQ4W9z84n+boG+f/PyPcRPt+JP8/Bp6lQ762/T/Mmto+98n7P5qZmZmZmfk/aJhY9Dtp9z8ulY3vdHz1P5" +
        "4FTU+CTf4/iUKrYeWK/T9sBAyqJB38PzIBQaVdMPo/AAAAAAAA+D/O/r5aos/1P5T781Xb4vM/BGyzteiz/D/vqBHIS/H7P9JqchCLg/o/mGen" +
        "C8SW+D9mZmZmZmb2PzRlJcEINvQ/+mFavEFJ8j9mZmZmZmYKQAAAAAAAAApAmZmZmZmZCUAzMzMzMzMJQM3MzMzMzAhAZmZmZmZmCEAAAAAAAA" +
        "AIQJuf7py/aAlANTmINlkCCUDO0iHQ8psIQGhsu2mMNQhAAgZVAybPB0Cbn+6cv2gHQDU5iDZZAgdAwdI6FRBhCEBbbNSuqfoHQPQFbkhDlAdA" +
        "jp8H4twtB0AoOaF7dscGQMHSOhUQYQZAW2zUrqn6BUDqQYPrwIAHQITbHIVaGgdAHXW2HvSzBkC3DlC4jU0GQFGo6VEn5wVA6kGD68CABUCE2x" +
        "yFWhoFQA=="
}
