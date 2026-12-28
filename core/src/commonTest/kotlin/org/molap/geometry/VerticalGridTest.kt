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
import kotlin.test.assertTrue

/**
 * Vertical grids and heights: the heights PROJ 9.8 gives with the same files. EGM96 and chgeo2004 cut from PROJ's own
 * grids (cdn.proj.org, a few nodes around Zurich and Bern, their tags kept: PROJ gives the same through the cuts as
 * through the whole grids, which MOLAP read the same, within a micrometre); a coarse global GTX across the antimeridian;
 * a geoid on the datum of LV95 made for the test, as GeoTIFF and GTX; an offset between vertical datums.
 */
class VerticalGridTest {
    private fun grid(text: String) = VerticalGrid.parse(Base64.decode(text))

    /** The longitude, latitude and height of WGS84, and the height above EGM96 PROJ gives (EPSG:4979 to 4326+5773). */
    private val egm96 = listOf(
            doubleArrayOf(8.54, 47.37, 500.0, 8.540000000000, 47.370000000000, 452.658798193),
            doubleArrayOf(8.2, 47.9, 300.0, 8.200000000000, 47.900000000000, 250.955970459),
            doubleArrayOf(8.99, 47.01, 1000.0, 8.990000000000, 47.010000000000, 952.321799353),
        )

    /** Coordinates and heights of LV95 + LHN95, and the longitude, latitude and height of WGS84 PROJ gives (2056+5729). */
    private val lhn95 = listOf(
            doubleArrayOf(2600000.0, 1200000.0, 500.0, 7.438632495275, 46.951082876640, 548.988916701),
            doubleArrayOf(2605000.0, 1195000.0, 1800.0, 7.504259097680, 46.906088835915, 1849.079339520),
        )

    /** Through the global GTX: the longitude, latitude and height of WGS84, and the height above that geoid. */
    private val global = listOf(
            doubleArrayOf(179.9, -16.5, 10.0, 179.900000000000, -16.500000000000, 15.325414576),
            doubleArrayOf(-179.99, 65.0, 100.0, -179.990000000000, 65.000000000000, 92.458127992),
            doubleArrayOf(-75.0, 40.0, 50.0, -75.000000000000, 40.000000000000, 62.265714645),
            doubleArrayOf(-5.0, 12.0, 0.0, -5.000000000000, 12.000000000000, -1.480087781),
        )

    /** LV95 with the test geoid on its datum (GeoTIFF, then GTX: the same heights), and WGS84 as PROJ gives it. */
    private val ownTif = listOf(
            doubleArrayOf(2600000.0, 1200000.0, 500.0, 7.4386324953, 46.9510828757, 546.859609),
            doubleArrayOf(2683000.0, 1248000.0, 400.0, 8.5376903663, 47.3776073018, 446.499258),
        )
    private val ownGtx = listOf(
            doubleArrayOf(2600000.0, 1200000.0, 500.0, 7.4386324953, 46.9510828757, 546.859609),
            doubleArrayOf(2683000.0, 1248000.0, 400.0, 8.5376903663, 47.3776073018, 446.499258),
        )

    /** LV95 with heights above its ellipsoid: PROJ carries them through the shift of the datum. */
    private val ellipsoidal = listOf(
            doubleArrayOf(2600000.0, 1200000.0, 500.0, 7.4386324953, 46.9510828757, 500.000000),
            doubleArrayOf(2683000.0, 1248000.0, 400.0, 8.5376903663, 47.3776073018, 400.000000),
        )

    @Test
    fun heightsAboveEgm96() {
        val egm = grid(EGM96)
        assertEquals(VerticalGrid.Kind.GEOID, egm.kind)
        assertEquals(4326, egm.geographicCrs)
        assertEquals("5773", egm.metadata["target_crs_epsg_code"])
        val msl = CoordinateSystem.epsg(4326).withGeoid(egm)
        for (r in egm96) {
            val p = msl.fromWgs84(r[0], r[1], r[2])
            assertEquals(r[5], p[2], 1e-6, "height above EGM96 at ${r[0]}, ${r[1]}")
            val back = msl.toWgs84(p[0], p[1], p[2])
            assertEquals(r[2], back[2], 1e-9)
        }
    }

    @Test
    fun swissHeightsOnEtrs89() {
        val chgeo = grid(CHGEO2004)
        assertEquals(4258, chgeo.geographicCrs)
        val system = CoordinateSystem.epsg(2056).withGeoid(chgeo)
        for (r in lhn95) {
            val w = system.toWgs84(r[0], r[1], r[2])
            assertEquals(r[3], w[0], 1e-8, "longitude of ${r[0]}, ${r[1]}, ${r[2]}")
            assertEquals(r[4], w[1], 1e-8, "latitude of ${r[0]}, ${r[1]}, ${r[2]}")
            assertEquals(r[5], w[2], 1e-5, "height of ${r[0]}, ${r[1]}, ${r[2]}")
            // and back, the height exactly, the position within a few millimetres (as PROJ's inverse pipeline)
            val back = system.fromWgs84(w[0], w[1], w[2])
            assertEquals(r[0], back[0], 0.005)
            assertEquals(r[1], back[1], 0.005)
            assertEquals(r[2], back[2], 1e-6)
        }
    }

    @Test
    fun aGlobalGridAcrossTheAntimeridian() {
        val gtx = grid(GLOBAL)
        val system = CoordinateSystem.epsg(4326).withGeoid(gtx)
        for (r in global) assertEquals(r[5], system.fromWgs84(r[0], r[1], r[2])[2], 1e-5, "at ${r[0]}, ${r[1]}")
        // the same height a turn away
        assertEquals(gtx.value(-170.0, 20.0), gtx.value(190.0, 20.0))
    }

    @Test
    fun aGeoidOnTheDatumOfTheSystemAndEllipsoidalHeights() {
        for ((name, references) in listOf(OWN_TIF to ownTif, OWN_GTX to ownGtx)) {
            val system = CoordinateSystem.epsg(2056).withGeoid(grid(name))
            for (r in references) {
                val w = system.toWgs84(r[0], r[1], r[2])
                assertEquals(r[3], w[0], 1e-9)
                assertEquals(r[4], w[1], 1e-9)
                // PROJ reads a +geoidgrids of a proj string at the longitude and latitude of WGS84, MOLAP at those of
                // the datum of the grid (CH1903+, as its GeoTIFF says): about 100 m apart, within a millimetre on the
                // steep geoid of the test (a metre a degree), a hundredth of that on a real one
                assertEquals(r[5], w[2], 1e-3)
            }
        }
        for (r in ellipsoidal) {
            val w = CoordinateSystem.epsg(2056).toWgs84(r[0], r[1], r[2])
            assertEquals(r[3], w[0], 1e-9)
            assertEquals(r[4], w[1], 1e-9)
            assertEquals(r[5], w[2], 1e-9)
        }
    }

    @Test
    fun offsetsBetweenVerticalDatums() {
        val geoid = grid(OWN_TIF)
        val offset = grid(OFFSET)
        assertEquals(VerticalGrid.Kind.OFFSET, offset.kind)
        // heights of the target datum of the offset: those of the geoid's plus the offset
        val both = CoordinateSystem.epsg(2056).withGeoid(geoid, offset)
        val geoidOnly = CoordinateSystem.epsg(2056).withGeoid(geoid)
        val lonLat = CoordinateSystem.epsg(2056).toWgs84(2600000.0, 1200000.0)
        val own = CoordinateSystem.epsg(2056).let { it.toWgs84(2600000.0, 1200000.0) }
        val local = CoordinateSystem.parse(
            """GEOGCS["CH1903+",DATUM["CH1903+",SPHEROID["Bessel 1841",6377397.155,299.1528128],TOWGS84[674.374,15.056,405.346,0,0,0,0]],PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433]]""",
        )!!.fromWgs84(own[0], own[1])
        val o = offset.value(local[0], local[1])
        assertTrue(o > 0.0)
        assertEquals(geoidOnly.toWgs84(2600000.0, 1200000.0, 500.0 - o)[2], both.toWgs84(2600000.0, 1200000.0, 500.0)[2], 1e-9)
        assertEquals(lonLat[0], both.toWgs84(2600000.0, 1200000.0, 500.0)[0], 1e-6)
    }

    @Test
    fun heightsOfGeometriesInDataFrames() {
        val system = CoordinateSystem.epsg(2056).withGeoid(grid(CHGEO2004))
        val wkt = WKTReader()
        val editable = MutableColumnStoreDataFrame(columnStoreOf("geometry" to dataColumnOf(Geometry::class, listOf(wkt.read("POINT Z (2600000 1200000 500)"), wkt.read("POINT (2600000 1200000)")))))
        val wgs84 = editable.toCrs("geometry", CoordinateSystem.WGS84_DEGREES, system)
        val withHeight = (wgs84.getValueAt(0, "geometry") as Geometry).coordinate!!
        assertEquals(lhn95[0][3], withHeight.x, 1e-8)
        assertEquals(lhn95[0][5], withHeight.z, 1e-5)
        // without a height, the position of two dimensions (the height of the shift 0)
        val flat = (wgs84.getValueAt(1, "geometry") as Geometry).coordinate!!
        assertTrue(flat.z.isNaN())
        assertEquals(CoordinateSystem.epsg(2056).toWgs84(2600000.0, 1200000.0)[0], flat.x, 1e-12)
        // a height changed in the source: the view follows
        editable.setValueAt(0, "geometry", wkt.read("POINT Z (${lhn95[1][0]} ${lhn95[1][1]} ${lhn95[1][2]})"))
        assertEquals(lhn95[1][5], (wgs84.getValueAt(0, "geometry") as Geometry).coordinate!!.z, 1e-5)
    }

    @Test
    fun outsideTheGridsAndWhatIsNotOne() {
        val system = CoordinateSystem.epsg(2056).withGeoid(grid(CHGEO2004))
        assertTrue(system.toWgs84(2700000.0, 1100000.0, 500.0)[2].isNaN(), "outside the cut of chgeo2004")
        assertFailsWith<IllegalArgumentException> { VerticalGrid.parse(ByteArray(10)) }
        assertFailsWith<IllegalArgumentException> { VerticalGrid.parse(Base64.decode(GLOBAL).copyOf(200)) }
        // a grid of horizontal shifts is not one of heights
        assertFailsWith<IllegalArgumentException> { VerticalGrid.parse(Base64.decode(GeoTiffGridTestFiles.C)) }
        // and heights are not shifts
        assertFailsWith<IllegalArgumentException> { GeoTiffGrid.parse(Base64.decode(EGM96)) }
    }

    private companion object {
        const val EGM96 = "SUkqAAgAAAAUAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAIAAAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAQAAAB" +
            "oBBQABAAAA/gAAABsBBQABAAAABgEAACgBAwABAAAAAQAAADEBAgAMAAAADgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAAAEMBBAABAAAAEAAA" +
            "AEQBBAABAAAA4AIAAEUBBAABAAAAlAAAAFMBAwABAAAAAwAAAA6DDAADAAAAGgEAAIKEDAAGAAAAMgEAAK+HAwAUAAAAYgEAAICkAgBKAQAAig" +
            "EAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAAAAAAAAA0D8AAAAAAADQPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAIEAAAAAAAABIQAAAAAAAAAAAAQABAAEABAAABAAAAQACAAEEAAABAAIAAAgAAAEA5hAAEAAAAQBzEzxHREFMTWV0YWRhdGE+CiAgPE" +
            "l0ZW0gbmFtZT0iYXJlYV9vZl91c2UiPldvcmxkPC9JdGVtPgogIDxJdGVtIG5hbWU9InRhcmdldF9jcnNfZXBzZ19jb2RlIj41NzczPC9JdGVt" +
            "PgogIDxJdGVtIG5hbWU9IlRZUEUiPlZFUlRJQ0FMX09GRlNFVF9HRU9HUkFQSElDX1RPX1ZFUlRJQ0FMPC9JdGVtPgogIDxJdGVtIG5hbWU9Il" +
            "VOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxl" +
            "PSIwIiByb2xlPSJkZXNjcmlwdGlvbiI+Z2VvaWRfdW5kdWxhdGlvbjwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAAAAAAAAAAAAAAAAHicc2JgYG" +
            "DYxwAHrgz///07gOBbfrcLXDETwTc64rN+TTKC74Sm3/n/v3//jiD45T8bWK+YI/gfRWwClb1x63f4/+//v2MI/o72orCcXgS/sHOCZ/Eu3Prt" +
            "//////8ogj/1w487t88g+J6HfE/FNuLW78jw////Qwh+36kuiauGCD7LnDUa//oYRsEoGBYAAP1NOwE="
        const val CHGEO2004 = "SUkqAAgAAAAUAAABBAABAAAAJQAAAAEBBAABAAAAGQAAAAIBAwABAAAAIAAAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAQAAAB" +
            "oBBQABAAAA/gAAABsBBQABAAAABgEAACgBAwABAAAAAQAAADEBAgAMAAAADgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAAAEMBBAABAAAAEAAA" +
            "AEQBBAAGAAAAGgEAAEUBAwAGAAAAMgEAAFMBAwABAAAAAwAAAA6DDAADAAAAPgEAAIKEDAAGAAAAVgEAAK+HAwAUAAAAhgEAAICkAgBQAQAArg" +
            "EAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAAAMAAPYEAAD6BgAAJwgAAFMJAACpCgAA9gEEAi0BLAFWAbUAERERERERgT8RERER" +
            "ERGBPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAMzMzMzMzHUBmZmZmZoZHQAAAAAAAAAAAAQABAAEABAAABAAAAQACAAEEAAABAA" +
            "IAAAgAAAEAohAAEAAAAQBJEzxHREFMTWV0YWRhdGE+CiAgPEl0ZW0gbmFtZT0iYXJlYV9vZl91c2UiPlN3aXR6ZXJsYW5kPC9JdGVtPgogIDxJ" +
            "dGVtIG5hbWU9InRhcmdldF9jcnNfZXBzZ19jb2RlIj41NzI5PC9JdGVtPgogIDxJdGVtIG5hbWU9IlRZUEUiPlZFUlRJQ0FMX09GRlNFVF9HRU" +
            "9HUkFQSElDX1RPX1ZFUlRJQ0FMPC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5tZXRy" +
            "ZTwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxlPSIwIiByb2xlPSJkZXNjcmlwdGlvbiI+Z2VvaWRfdW5kdWxhdGlvbj" +
            "wvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAAAeJyFkj1o20AUgJ3KEJxFhpKY0uLFdGimukOiyUPw0rSToKBJyZShZHIXayma1EVerHawvbRLNNld" +
            "LCiYQgWFNkNwhx4UVCgKhZJSEjrYuh85ybuz8+PEjt8dDw7u+97dvVtLjMfclfUHHMHgE2MCsWiaXr3R9jzzwOqgkrZ2Zf+tk/H1R0wwzCiKIA" +
            "OP1XeWpCr544ykbr/KoWt8YlzwmRJKON/nB8D4j+2XCkgdvG+ZSlaVrOt8YsywxyijJBrxEb7tlJs95LXefG2sJq3600n8ZcEPxhgBvi9eoI/v" +
            "hPuhnc3vbg66ymp3czJ/SfCbClyU50/5rGr41tZu6/VW1nrUfdKYzF8I/g5PL6rz+NRMo3rmOG8m23D9A2UW/w94qEsi0QZMfjWDlORJSr2j8A" +
            "agKfy54BB4zoFF9G+DFbXOdnehhBT09mghN40/E/xnlKOQCDgo+Rbrfi555LsaKtkvCvZUfiTATHwASDwYPXSKqUrK1VxZ6+vLRX06PzTMc5gO" +
            "J/8Kd9OaXQgqwY5b0Zt62bmJ57Eo6g6rc0Fb/rmT9oOe2ws2Hhh6eRZ/X1RlI5rSJd0Ijaoh9wzZKDu+PItfYTEM4YBMWaa2t157GMLVvyyxZb" +
            "04i38cD2IIwGMuiOeff1+5N7e+X41rL0PHqZ0C8OKAxXicc2JABYxofOufIPDj589fP3/9/vP3r7xdxNX3uxdeVe5dUPk7e/5lJwL6HUHaf/0A" +
            "6wZq/9fCeZUrIqItotdlbd2LsDBNQvo9wPqBAGj5PyCYl/M+gotfgF/rz/Odt5Y63SKkP+g7SPvv37+Bdv//9+//1JNtdrddjoulBHDcEuFbfZ" +
            "+Q/ugfQJ+Dnf7//z+Gfwz+FruLbh+vl7m839lDY/oaPUL6U37+hDj9Pwgw/I/YbSfw+8W8ZTEitcfKapNFCOnPBWv/D2T9Y/gPpA6r8D+SCZu4" +
            "UTrDefovvY3PCOkv/fULpJ2RgREsw6hbpMVks1oq9JnCJf+Nz56xEdJfD/T8P6B+JiZmJqARjNkRx7Nu6T1r/nTvB8+OTIZOQvo7f/0GBR0jEw" +
            "sLyACm6QIpWeH3fymqVUsmOrL5OxDSPw0ScwyMzCzMQANYPk+uM1taKGKaf2+9+738T9WE9C/7BYw7kH6wD5hZy102Z9mE33+mqBCt5rhKaA4h" +
            "/dvB+v+BAoCRkZGZ1X+tQcv8L1+ehUTnh85d8uMVun4mBob/CB4jw6lfYA8A9QMhMBTaXAyOt9poJCt+6swPVeCRxKIfBTwGpj6wASAXAL3wIa" +
            "5ncoqMksaZ7W/yP31Wm0ZIP+OvX8AU/BuUgoDWM7PoVvYs3HVH/93qM1JvOtXvnQIAmRYd1Hicc2IAgn0McOAMIvYi+Ip///379wLBF1aKddJg" +
            "QfCdCOg3+P/v/79rCH7+mvvlsUbE63f6////v8MIvqNe7VFnHuL1h/5n/P9vHYJvlNxc66RJvP4MRsb//2cg+Ad3XNp41J54/bWMTAz/GxF8m/" +
            "zQzFop4vVPZmJiYMhE8Fd+WrKdgYt4/auYGRkZAxD8maU32KR/Eq9/PwvQAZYI/jOdCYubLYjXf5GFmZlJGcF/k1j9Y18T8fofsLKyMPMj+BPk" +
            "56TfK8Crn5FhD4L/jo2dlfkvgl9bovrqlBke/YxAAkn/Hw42NpY3CP7lhMg96YG49bswoOrnZmdnY7mLJD9ZsKMRyT+E9EsB9bOdQfADvwuUXI" +
            "sjXr82Gzs7x04E30z1u+uUqwg+AFE8cAF4nHNiQAVMaPzYf3/+/v0DAn9//wYSHmGXr+xsZaxnbA0wWPvC7K0TAf1F//7++wsC/0BG/PvLdas7" +
            "rJD9yuXCgnMBARxh3YT0t//79/8fEPwFo///kmJjnDVu8sWGaSwNX6qx2pmQ/nn//4MM+M8ApIDEf6mJq4+tjr35a/qD1Q9+zkg6Rkj/bqAuoA" +
            "H/Ibx/DPIiGz3LJ97Ul2J49lT66YNkdP3MaPybDAxAA/79Z2RkBPL+/5c5wzC99iifSOabHc0MUr+OEtL/i4GBEeR2BkYQ+P+/t2be3GerJx7N" +
            "ZHvDzmZy5hch/bJAjUD9DCD9TAyM/89lsLM9m3hULzO02bpzuz9B/Y5AS0EuBzkfZFJg845nUgxSmZfYnjXPfcNQyzAKhjQAADPTnYR4nHNiQA" +
            "VMaHyl37++f//+8/ff//8ZGJmYWe4b3J61Pq3tIceD6SaZn3QlnAjod/7z68e3b9+ABvwFSjKxCr74Kld1KOGqC8f+6f75RwjqT//768f3r1+/" +
            "ff/9599/RiaWbjOtBY/Vgg9veRTw5eil6FOE9Pf8/f3z+5fPX779/AMygHmzzR/lv1aSrIci6s0KPK11COlf//fPz+9fv3z++vPP799//jPtCJ" +
            "exW7fn4im1ZWf/rJ1/fwm6fmYQ8R/BvwzW//nTt99/f/36+ef/So6zdn/3ZCQeFps/iasnQASrfiQTgNYC9X/69O0P0CM/fv7Ne2HQ8zck8adg" +
            "SrjYVeaIyzj0w02RB2r79vXjx6+/Qfp//LrY+vvqydwY9Y+/A7xtWc59w6sfCFyB7v/25eP7Lz9+/wbGxE9jpc0RbqxdOyQD6/8sY3l0lWEUDG" +
            "kAAEhnxmF4nHNiYGBg2McABy4gYg+Cb8fGzsGxFMF3+ij46O9dJD4B/cFs7Jwc/Qi+muo6w7QC4vVnsHNwcpYj+AcPGb3Yuo54/Q0g/fEIfvMd" +
            "8ZcvdxCvfyYbOye7F4I/61q84WNZ4vVvZmFnZzdB8DMaVbWnGBOv/xwzGzuHFIK//8c1wcf1+PUz7kbwXzGxsnP+R/A3q78STDuKW78riEDSz8" +
            "7Iws7xFEn+ku8hw5UMo2CYAAAn1TkB"
        const val GLOBAL = "wFaAAAAAAAAAAAAAAAAAAEAkAAAAAAAAQCQAAAAAAAAAAAATAAAAJKawfX6mgoT3pivkC6WwfX6kSkrKJVJ4byXTG/QmEI8pJihyRCYwfX4mKH" +
            "JEJhCPKSXTG/QlUnhvpEpKyqWwfX6mK+QLpoKE96awfX6m3nYFpwWEe6cabc6nLVRTpz2lBadK4PynVKFIp1qaD6dcnN2nWpoPp1ShSKdK4Pyn" +
            "PaUFpy1UU6cabc6nBYR7pt52BcBa5JXAIP9wv9G5Q79Qwze9krUfPxIKAj+LsBE/vM9KP9rklT/lBfI/2uSVP7zPSj+LsBE/EgoCvZK1H79Qwz" +
            "e/0blDwCD/cMBa5JXAimTcwKZ2RMDAzC7A2JnAwO0l1cD90JnBBQwzwQjO3cEKEwjBCM7dwQUMM8D90JnA7SXVwNiZwMDAzC7ApnZEwIpk3MDN" +
            "sSnAlK0wwDrJaL+mFuc+K4iWP7dSbEAdUPxATbEpQGtRdEB1S2tAa1F0QE2xKUAdUPw/t1JsPiuIlr+mFufAOslowJStMMDNsSnBA1qRwR7+z8" +
            "E47kzBUF9MwWSbd8F1BWjBgI66wYRCw8GFggLBhELDwYCOusF1BWjBZJt3wVBfTME47kzBHv7PwQNakcEKkGfAwcbqwGHqu7+UgzQ/e0eGQDUl" +
            "e0CKkGdAreyhQMOUYEDK3zNAw5RgQK3soUCKkGdANSV7P3tHhr+UgzTAYeq7wMHG6sEKkGfBND1YwVymHsGBSDPBkmqjwaE1FsGtNIDBtguPwb" +
            "t1f8G9SDPBu3V/wbYLj8GtNIDBoTUWwZJqo8GBSDPBXKYewTQ9WMEdkbrAz/v+wFAsC75TNrVAIwVSQJ2RukDbQ95BBFyYQRJIDEEW+ARBEkgM" +
            "QQRcmEDbQ95AnZG6QCMFUr5TNrXAUCwLwM/7/sEdkbrBUyV1wYOMOMGb60zBsfJkwcT2KMHUYrHB38AGwea1wMHpDbzB5rXAwd/ABsHUYrHBxP" +
            "YowbHyZMGb60zBg4w4wVMldcEdkbrAu2/pv/52vT/SQFxAnZG6QPg2cEEg3pVBO/T9QUyLv0FSIdFBTIu/QTv0/UEg3pVA+DZwQJ2Ruj/SQFy/" +
            "/na9wLtv6cEdkbrBXWt/wY2qTsGqtcDBxPYowdufVsHuAQTB+4w4wgHrzcIDUVHCAevNwfuMOMHuAQTB259WwcT2KMGqtcDBjapOwV1rf8EKkG" +
            "fAhMJ/PmcbRECKkGdBAKNCQTPf6EFdb5lBfA8PQYdoC0GKkGdBh2gLQXwPD0Fdb5lBM9/oQQCjQkCKkGc+ZxtEwITCf8EKkGfBUr+OwYxencGt" +
            "NIDByuIIweSAWsH5SDPCBEv3wgj8OcIKkGfCCPw5wgRL98H5SDPB5IBawcriCMGtNIDBjF6dwVK/jsDNsSm/xCwyQE2xKUD1XEVBOxW9QXKuIk" +
            "GP43BBoICYQaqtTkGuGm1Bqq1OQaCAmEGP43BBcq4iQTsVvUD1XEVATbEpv8QsMsDNsSnBNSujwYCOusGkL6bBxGNzweAvpsH2vAXCA6yWwgjC" +
            "8cIKeYHCCMLxwgOslsH2vAXB4C+mwcRjc8GkL6bBgI66wTUro8Ba5JU/2uSVQNXnmUE1oXFBeSCgQZmyKkGxU6xBwr0GQc1myUHQ/gRBzWbJQc" +
            "K9BkGxU6xBmbIqQXkgoEE1oXFA1eeZP9rklcBa5JXBCM7dwVhmF8GRid7Bs0l1wdBrT8HoDNHB+XYrwgIP98ID25XCAg/3wfl2K8HoDNHB0GtP" +
            "wbNJdcGRid7BWGYXwQjO3QAAAABAprPHQSQrb0FwAABBmkTfQbfZxUHP2JpB4Ya3Qexal0HwAABB7FqXQeGGt0HP2JpBt9nFQZpE30FwAABBJC" +
            "tvQKazxyeEXh7AprPHwSQrb8FwAADBmkTfwbfZxcHP2JrB4Ya3wexal8HwAADB7FqXweGGt8HP2JrBt9nFwZpE38FwAADBJCtvwKazx0Ba5JVB" +
            "CM7dQVhmF0GRid5Bs0l1QdBrT0HoDNFB+XYrQgIP90ID25VCAg/3Qfl2K0HoDNFB0GtPQbNJdUGRid5BWGYXQQjO3UBa5JW/2uSVwNXnmcE1oX" +
            "HBeSCgwZmyKsGxU6zBwr0Gwc1mycHQ/gTBzWbJwcK9BsGxU6zBmbIqwXkgoME1oXHA1eeZv9rklUDNsSlBNSujQYCOukGkL6ZBxGNzQeAvpkH2" +
            "vAVCA6yWQgjC8UIKeYFCCMLxQgOslkH2vAVB4C+mQcRjc0GkL6ZBgI66QTUro0DNsSk/xCwywE2xKcD1XEXBOxW9wXKuIsGP43DBoICYwaqtTs" +
            "GuGm3Bqq1OwaCAmMGP43DBcq4iwTsVvcD1XEXATbEpP8QsMkEKkGdBUr+OQYxenUGtNIBByuIIQeSAWkH5SDNCBEv3Qgj8OUIKkGdCCPw5QgRL" +
            "90H5SDNB5IBaQcriCEGtNIBBjF6dQVK/jkEKkGdAhMJ/vmcbRMCKkGfBAKNCwTPf6MFdb5nBfA8PwYdoC8GKkGfBh2gLwXwPD8Fdb5nBM9/owQ" +
            "CjQsCKkGe+ZxtEQITCf0EdkbpBXWt/QY2qTkGqtcBBxPYoQdufVkHuAQRB+4w4QgHrzUIDUVFCAevNQfuMOEHuAQRB259WQcT2KEGqtcBBjapO" +
            "QV1rf0EdkbpAu2/pP/52vb/SQFzAnZG6wPg2cMEg3pXBO/T9wUyLv8FSIdHBTIu/wTv0/cEg3pXA+DZwwJ2Rur/SQFw//na9QLtv6UEdkbpBUy" +
            "V1QYOMOEGb60xBsfJkQcT2KEHUYrFB38AGQea1wEHpDbxB5rXAQd/ABkHUYrFBxPYoQbHyZEGb60xBg4w4QVMldUEdkbpAz/v+QFAsCz5TNrXA" +
            "IwVSwJ2RusDbQ97BBFyYwRJIDMEW+ATBEkgMwQRcmMDbQ97AnZG6wCMFUj5TNrVAUCwLQM/7/kEKkGdBND1YQVymHkGBSDNBkmqjQaE1FkGtNI" +
            "BBtguPQbt1f0G9SDNBu3V/QbYLj0GtNIBBoTUWQZJqo0GBSDNBXKYeQTQ9WEEKkGdAwcbqQGHquz+UgzS/e0eGwDUle8CKkGfAreyhwMOUYMDK" +
            "3zPAw5RgwK3socCKkGfANSV7v3tHhj+UgzRAYeq7QMHG6kDNsSlBA1qRQR7+z0E47kxBUF9MQWSbd0F1BWhBgI66QYRCw0GFggJBhELDQYCOuk" +
            "F1BWhBZJt3QVBfTEE47kxBHv7PQQNakUDNsSlAlK0wQDrJaD+mFue+K4iWv7dSbMAdUPzATbEpwGtRdMB1S2vAa1F0wE2xKcAdUPy/t1JsviuI" +
            "lj+mFudAOsloQJStMEBa5JVAimTcQKZ2REDAzC5A2JnAQO0l1UD90JlBBQwzQQjO3UEKEwhBCM7dQQUMM0D90JlA7SXVQNiZwEDAzC5ApnZEQI" +
            "pk3EBa5JVAIP9wP9G5Qz9Qwzc9krUfvxIKAr+LsBG/vM9Kv9rklb/lBfK/2uSVv7zPSr+LsBG/EgoCPZK1Hz9Qwzc/0blDQCD/cCawfX4m3nYF" +
            "JwWEeycabc4nLVRTJz2lBSdK4PwnVKFIJ1qaDydcnN0nWpoPJ1ShSCdK4PwnPaUFJy1UUycabc4nBYR7Jt52BSawfX4mgoT3JivkCyWwfX4kSk" +
            "rKpVJ4b6XTG/SmEI8ppihyRKYwfX6mKHJEphCPKaXTG/SlUnhvJEpKyiWwfX4mK+QLJoKE9w=="
        const val OFFSET = "SUkqAAgAAAASAAABBAABAAAACQAAAAEBBAABAAAACQAAAAIBAwABAAAAIAAAAAMBAwABAAAAAQAAAAYBAwABAAAAAQAAABEBBAABAAAAYAIAAB" +
            "UBAwABAAAAAQAAABYBBAABAAAACQAAABcBBAABAAAARAEAABoBBQABAAAA5gAAABsBBQABAAAA7gAAACgBAwABAAAAAQAAADEBAgAMAAAA9gAA" +
            "AFMBAwABAAAAAwAAAA6DDAADAAAAAgEAAIKEDAAGAAAAGgEAAK+HAwAQAAAASgEAAICkAgDvAAAAagEAAAAAAAABAAAAAQAAAAEAAAABAAAAdG" +
            "lmZmZpbGUucHkAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFEAAAAAAAIBIQAAAAAAAAAAA" +
            "AQABAAAAAwAABAAAAQACAAEEAAABAAIAAAgAAAEANhA8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbWU9IlRZUEUiPlZFUlRJQ0FMX09GRlNFVF" +
            "9WRVJUSUNBTF9UT19WRVJUSUNBTDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIwIiByb2xlPSJ1bml0dHlwZSI+bWV0" +
            "cmU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMCIgcm9sZT0iZGVzY3JpcHRpb24iPnZlcnRpY2FsX29mZnNldD" +
            "wvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAAAAAAAAADNzMw9j8L1PSlcDz4K1yM+7FE4Ps3MTD6uR2E+j8J1PrgehT4K16M9zczMPY/C9T0pXA8+" +
            "CtcjPuxROD7NzEw+rkdhPo/CdT6PwnU9CtejPc3MzD2PwvU9KVwPPgrXIz7sUTg+zcxMPq5HYT4K1yM9j8J1PQrXoz3NzMw9j8L1PSlcDz4K1y" +
            "M+7FE4Ps3MTD4K16M8CtcjPY/CdT0K16M9zczMPY/C9T0pXA8+CtcjPuxROD4AAAAACtejPArXIz2PwnU9CtejPc3MzD2PwvU9KVwPPgrXIz4K" +
            "16O8AAAAAArXozwK1yM9j8J1PQrXoz3NzMw9j8L1PSlcDz4K1yO9CtejvAAAAAAK16M8CtcjPY/CdT0K16M9zczMPY/C9T2PwnW9CtcjvQrXo7" +
            "wAAAAACtejPArXIz2PwnU9CtejPc3MzD0="
        const val OWN_TIF = "SUkqAAgAAAAUAAABBAABAAAAGQAAAAEBBAABAAAADQAAAAIBAwABAAAAIAAAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAQAAAB" +
            "oBBQABAAAA/gAAABsBBQABAAAABgEAACgBAwABAAAAAQAAADEBAgAMAAAADgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAAAEMBBAABAAAAEAAA" +
            "AEQBBAACAAAAGgEAAEUBAwACAAAAmQCaAFMBAwABAAAAAwAAAA6DDAADAAAAIgEAAIKEDAAGAAAAOgEAAK+HAwAQAAAAagEAAICkAgDyAAAAig" +
            "EAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAgAIAABkDAAAAAAAAAADQPwAAAAAAANA/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAUQAAAAAAAAEhAAAAAAAAAAAABAAEAAAADAAAEAAABAAIAAQQAAAEAAgAACAAAAQA2EDxHREFMTWV0YWRhdGE+CiAgPE" +
            "l0ZW0gbmFtZT0iVFlQRSI+VkVSVElDQUxfT0ZGU0VUX0dFT0dSQVBISUNfVE9fVkVSVElDQUw8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZ" +
            "UEUiIHNhbXBsZT0iMCIgcm9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjAiIH" +
            "JvbGU9ImRlc2NyaXB0aW9uIj5nZW9pZF91bmR1bGF0aW9uPC9JdGVtPgo8L0dEQUxNZXRhZGF0YT4AAAAAAHicc2JABaz//////+//f4b/IMzA" +
            "cJSf+efXLz+ZBRTNArI7V515vyfEcf16x5A9TtPitFue7HFC08/yHw4YQNANTX8+MfqR7D9Gov3MaPa7k2g/M5r9x0m0nwnNfg8S7WdCs/8Eif" +
            "YzotnvSaL9jGj2nyTRfgY0+71ItJ8Bzf5TJNr/H81+bxLt/49m/2kC9jMMcQAAFNRn0Xic1c27DcJAEITh3RLIKQO/ILOogSJogITACSXQABVQ" +
            "ARIvW3Lu2K1Y8s4kTuwJfclpTvfrKw3nFdfBzNzc/Y33ze50uT/bnv9ux+21e5zx3cpJvx9zc//ErthXi/vw0at+Qf8bW/UL+uhVP6f/i636OX" +
            "30qp/R/8dW/Yw+etVP6dexVT+lj171E/pNbNVP6KOf89d+BktBiAE="
        const val OWN_GTX = "QEaAAAAAAABAFAAAAAAAAD/QAAAAAAAAP9AAAAAAAAAAAAANAAAAGUJBAABCQA+8Qj8SEEI+C1FCPQAAQjv0r0I67fBCOfBEQjkAAEI4IUJCN1" +
            "fYQjanNkI2EmFCNZvlQjVFyUI1EYVCNQAAQjURhUI1RclCNZvlQjYSYUI2pzZCN1fYQjghQkI5AABCQYAAQkCPvEI/khBCPotRQj2AAEI8dK9C" +
            "O23wQjpwREI5gABCOKFCQjfX2EI3JzZCNpJhQjYb5UI1xclCNZGFQjWAAEI1kYVCNcXJQjYb5UI2kmFCNyc2QjfX2EI4oUJCOYAAQkIAAEJBD7" +
            "xCQBIQQj8LUUI+AABCPPSvQjvt8EI68ERCOgAAQjkhQkI4V9hCN6c2QjcSYUI2m+VCNkXJQjYRhUI2AABCNhGFQjZFyUI2m+VCNxJhQjenNkI4" +
            "V9hCOSFCQjoAAEJCgABCQY+8QkCSEEI/i1FCPoAAQj10r0I8bfBCO3BEQjqAAEI5oUJCONfYQjgnNkI3kmFCNxvlQjbFyUI2kYVCNoAAQjaRhU" +
            "I2xclCNxvlQjeSYUI4JzZCONfYQjmhQkI6gABCQwAAQkIPvEJBEhBCQAtRQj8AAEI99K9CPO3wQjvwREI7AABCOiFCQjlX2EI4pzZCOBJhQjeb" +
            "5UI3RclCNxGFQjcAAEI3EYVCN0XJQjeb5UI4EmFCOKc2QjlX2EI6IUJCOwAAQkOAAEJCj7xCQZIQQkCLUUI/gABCPnSvQj1t8EI8cERCO4AAQj" +
            "qhQkI519hCOSc2QjiSYUI4G+VCN8XJQjeRhUI3gABCN5GFQjfFyUI4G+VCOJJhQjknNkI519hCOqFCQjuAAEJEAABCQw+8QkISEEJBC1FCQAAA" +
            "Qj70r0I97fBCPPBEQjwAAEI7IUJCOlfYQjmnNkI5EmFCOJvlQjhFyUI4EYVCOAAAQjgRhUI4RclCOJvlQjkSYUI5pzZCOlfYQjshQkI8AABCRI" +
            "AAQkOPvEJCkhBCQYtRQkCAAEI/dK9CPm3wQj1wREI8gABCO6FCQjrX2EI6JzZCOZJhQjkb5UI4xclCOJGFQjiAAEI4kYVCOMXJQjkb5UI5kmFC" +
            "Oic2QjrX2EI7oUJCPIAAQkUAAEJED7xCQxIQQkILUUJBAABCP/SvQj7t8EI98ERCPQAAQjwhQkI7V9hCOqc2QjoSYUI5m+VCOUXJQjkRhUI5AA" +
            "BCORGFQjlFyUI5m+VCOhJhQjqnNkI7V9hCPCFCQj0AAEJFgABCRI+8QkOSEEJCi1FCQYAAQkB0r0I/bfBCPnBEQj2AAEI8oUJCO9fYQjsnNkI6" +
            "kmFCOhvlQjnFyUI5kYVCOYAAQjmRhUI5xclCOhvlQjqSYUI7JzZCO9fYQjyhQkI9gABCRgAAQkUPvEJEEhBCQwtRQkIAAEJA9K9CP+3wQj7wRE" +
            "I+AABCPSFCQjxX2EI7pzZCOxJhQjqb5UI6RclCOhGFQjoAAEI6EYVCOkXJQjqb5UI7EmFCO6c2QjxX2EI9IUJCPgAAQkaAAEJFj7xCRJIQQkOL" +
            "UUJCgABCQXSvQkBt8EI/cERCPoAAQj2hQkI819hCPCc2QjuSYUI7G+VCOsXJQjqRhUI6gABCOpGFQjrFyUI7G+VCO5JhQjwnNkI819hCPaFCQj" +
            "6AAEJHAABCRg+8QkUSEEJEC1FCQwAAQkH0r0JA7fBCP/BEQj8AAEI+IUJCPVfYQjynNkI8EmFCO5vlQjtFyUI7EYVCOwAAQjsRhUI7RclCO5vl" +
            "QjwSYUI8pzZCPVfYQj4hQkI/AAA="
    }
}
