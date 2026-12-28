/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * The grids are extracts of PROJ-data: Copyright Nordic Geodetic Commission (CC BY 4.0), and Natural Resources Canada (Open
 * Government Licence - Canada):
 * see THIRD-PARTY-NOTICES.txt.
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
 * Velocity grids: cut from PROJ's NKG_RF17vel (the uplift of Scandinavia, in strips) and NAD83v70VG (Canada, in tiles,
 * with its three bands of accuracy), their tags kept, and the positions PROJ 9.8 gives through the same files with
 * its deformation operation (between geocentric coordinates on GRS80). PROJ gives the same through the cuts as through
 * the whole grids, which MOLAP read the same, within a micrometre, at 22 points.
 */
class VelocityGridTest {
    private val nkg = VelocityGrid.parse(Base64.decode(NKG))
    private val canada = VelocityGrid.parse(Base64.decode(CANADA))

    /** On ETRS89 (or NAD83), the reference epoch 2000, coordinates of 2010. */
    private fun at2010(grid: VelocityGrid) = CoordinateSystem.epsg(4258).withVelocities(grid, 2000.0).atEpoch(2010.0)

    /** For each grid: a longitude, latitude and height, and where PROJ moves it. */
    private val toReference = mapOf(
        "NKG" to listOf(
            doubleArrayOf(18.0, 60.0, 100.0, 18.000000032795, 60.000000075574, 99.933312998),
            doubleArrayOf(18.2, 59.8, 0.0, 18.200000028110, 59.800000077696, -0.063702362),
        ),
        "CAN" to listOf(
            doubleArrayOf(-75.0, 45.0, 100.0, -75.000000264193, 45.000000218343, 99.980646509),
            doubleArrayOf(-74.8, 45.3, 30.0, -74.800000250922, 45.300000204339, 29.978668437),
        ),
    )
    private val fromReference = mapOf(
        "NKG" to listOf(
            doubleArrayOf(18.0, 60.0, 100.0, 17.999999967205, 59.999999924426, 100.066687003),
            doubleArrayOf(18.2, 59.8, 0.0, 18.199999971890, 59.799999922304, 0.063702358),
        ),
        "CAN" to listOf(
            doubleArrayOf(-75.0, 45.0, 100.0, -74.999999735807, 44.999999781657, 100.019353488),
            doubleArrayOf(-74.8, 45.3, 30.0, -74.799999749078, 45.299999795661, 30.021331560),
        ),
    )
    /** From 2010 to 2025. */
    private val betweenEpochs = mapOf(
        "NKG" to listOf(
            doubleArrayOf(18.0, 60.0, 100.0, 17.999999950807, 59.999999886639, 100.100030506),
            doubleArrayOf(18.2, 59.8, 0.0, 18.199999957835, 59.799999883456, 0.095553543),
        ),
        "CAN" to listOf(
            doubleArrayOf(-75.0, 45.0, 100.0, -74.999999603711, 44.999999672485, 100.029030240),
            doubleArrayOf(-74.8, 45.3, 30.0, -74.799999623617, 45.299999693491, 30.031997345),
        ),
    )

    private fun check(expected: DoubleArray, actual: DoubleArray, what: String) {
        assertEquals(expected[3], actual[0], 1e-11, "longitude, $what")
        assertEquals(expected[4], actual[1], 1e-11, "latitude, $what")
        assertEquals(expected[5], actual[2], 1e-6, "height, $what")
    }

    @Test
    fun movesPointsAsProj() {
        for ((name, grid) in listOf("NKG" to nkg, "CAN" to canada)) {
            val system = at2010(grid)
            for (r in toReference.getValue(name)) check(r, system.toWgs84(r[0], r[1], r[2]), "$name to 2000")
            for (r in fromReference.getValue(name)) check(r, system.fromWgs84(r[0], r[1], r[2]), "$name from 2000")
            val to2025 = CoordinateSystem.epsg(4258).withVelocities(grid, 2000.0).atEpoch(2025.0)
            for (r in betweenEpochs.getValue(name)) check(r, system.transform(r[0], r[1], r[2], to2025), "$name from 2010 to 2025")
        }
    }

    @Test
    fun projectedCoordinates() {
        val utm = CoordinateSystem.epsg(25833).withVelocities(nkg, 2000.0).atEpoch(2010.0)
        val r = utm.toWgs84(672607.590705, 6661027.008224, 120.0)
        assertEquals(18.100000032035, r[0], 1e-10)
        assertEquals(60.050000075394, r[1], 1e-10)
        assertEquals(119.932670519, r[2], 1e-6)
    }

    @Test
    fun inTwoDimensionsTheHorizontalMotion() {
        val system = at2010(nkg)
        val r = toReference.getValue("NKG")[1] // at a height of 0
        val flat = system.toWgs84(r[0], r[1])
        assertEquals(r[3], flat[0], 1e-11)
        assertEquals(r[4], flat[1], 1e-11)
        // a grid without its up velocities: the same horizontal motion, the heights kept
        val horizontal = at2010(VelocityGrid.parse(Base64.decode(NKG_HORIZONTAL)))
        val h = horizontal.toWgs84(r[0], r[1], r[2])
        assertEquals(r[3], h[0], 1e-9)
        assertEquals(r[4], h[1], 1e-9)
        assertEquals(r[2], h[2], 1e-6)
    }

    @Test
    fun noMotionWithoutAnEpoch() {
        val reference = CoordinateSystem.epsg(4258).withVelocities(nkg, 2000.0)
        assertEquals(listOf(18.0, 60.0, 100.0), reference.toWgs84(18.0, 60.0, 100.0).toList().map { kotlin.math.round(it * 1e9) / 1e9 })
        assertEquals(listOf(18.0, 60.0, 100.0), reference.atEpoch(2000.0).toWgs84(18.0, 60.0, 100.0).toList().map { kotlin.math.round(it * 1e9) / 1e9 })
        // outside the grid: NaN, as PROJ fails
        assertTrue(at2010(nkg).toWgs84(5.0, 45.0, 0.0)[0].isNaN())
        assertFalse(nkg.velocity(5.0, 45.0, DoubleArray(3)))
    }

    @Test
    fun readsTheVelocities() {
        val v = DoubleArray(3)
        assertTrue(nkg.velocity(18.0, 60.0, v))
        assertEquals(6.6687e-3, v[2], 1e-6) // the uplift, 6.7 mm a year
        assertEquals("NKG_RF17vel model", nkg.metadata["DESCRIPTION"])
        assertEquals(9069, nkg.geographicCrs)
        assertEquals("Canada", canada.metadata["area_of_use"])
        assertFailsWith<IllegalArgumentException> { VelocityGrid.parse(Base64.decode(GeoTiffGridTestFiles.C)) }
        assertFailsWith<IllegalArgumentException> { CoordinateSystem.epsg(4258).withVelocities(nkg, Double.NaN) }
    }

    @Test
    fun dataFramesMovedBetweenEpochs() {
        val wkt = WKTReader()
        val r = betweenEpochs.getValue("NKG")[0]
        val editable = MutableColumnStoreDataFrame(columnStoreOf("geometry" to dataColumnOf(Geometry::class, listOf(wkt.read("POINT Z (${r[0]} ${r[1]} ${r[2]})")))))
        val system = CoordinateSystem.epsg(4258).withVelocities(nkg, 2000.0)
        val moved = editable.toCrs("geometry", system.atEpoch(2025.0), system.atEpoch(2010.0))
        val c = (moved.getValueAt(0, "geometry") as Geometry).coordinate!!
        assertEquals(r[3], c.x, 1e-11)
        assertEquals(r[5], c.z, 1e-6)
        val s = betweenEpochs.getValue("NKG")[1]
        editable.setValueAt(0, "geometry", wkt.read("POINT Z (${s[0]} ${s[1]} ${s[2]})"))
        assertEquals(s[4], (moved.getValueAt(0, "geometry") as Geometry).coordinate!!.y, 1e-11)
    }

    private companion object {
        const val NKG = "SUkqAAgAAAAUAAABBAABAAAABwAAAAEBBAABAAAACgAAAAIBAwADAAAA/gAAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABEBBAAMAAAABAEAAB" +
            "UBAwABAAAAAwAAABYBBAABAAAAAwAAABcBAwAMAAAANAEAABoBBQABAAAATAEAABsBBQABAAAAVAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAA" +
            "ADEBAgAMAAAAXAEAAFIBAwACAAAAAAAAAFMBAwADAAAAaAEAAA6DDAADAAAAbgEAAIKEDAAGAAAAhgEAAK+HAwAUAAAAtgEAAICkAgCLAgAA3g" +
            "EAAAAAAAAgACAAIABwBAAAzwQAACcFAABwBQAAlwUAAPYFAABVBgAAtAYAANsGAAA6BwAAmQcAAPgHAABfAFgASQAnAF8AXwBfACcAXwBfAF8A" +
            "JwABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAAwADAAMAVVVVVVVVxT9VVVVVVVW1PwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAACAMUAAAAAAAEBOQAAAAAAAAAAAAQABAAEABAAABAAAAQACAAEEAAABAAIAAAgAAAEAbSMAEAAAAQDTIDxHREFMTWV0YWRhdGE+CiAg" +
            "PEl0ZW0gbmFtZT0iYXJlYV9vZl91c2UiPk5vcmRpYyBhbmQgQmFsdGljIGNvdW50cmllczwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVE" +
            "lPTiI+TktHX1JGMTd2ZWwgbW9kZWw8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVFlQRSI+VkVMT0NJVFk8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5J" +
            "VFRZUEUiIHNhbXBsZT0iMCIgcm9sZT0idW5pdHR5cGUiPm1pbGxpbWV0cmVzIHBlciB5ZWFyPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSV" +
            "BUSU9OIiBzYW1wbGU9IjAiIHJvbGU9ImRlc2NyaXB0aW9uIj5lYXN0X3ZlbG9jaXR5PC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBz" +
            "YW1wbGU9IjEiIHJvbGU9InVuaXR0eXBlIj5taWxsaW1ldHJlcyBwZXIgeWVhcjwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2" +
            "FtcGxlPSIxIiByb2xlPSJkZXNjcmlwdGlvbiI+bm9ydGhfdmVsb2NpdHk8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0i" +
            "MiIgcm9sZT0idW5pdHR5cGUiPm1pbGxpbWV0cmVzIHBlciB5ZWFyPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9Ij" +
            "IiIHJvbGU9ImRlc2NyaXB0aW9uIj51cF92ZWxvY2l0eTwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAAAAAAAAAB4nGNrnLqv+UDXPqHmhn0u3Tn7" +
            "Pl3y3WcaZ7Wv8qXavvPfJ++bLNGyz21b8b5Ox4R9K45573sTaLHv8VLpfff9e/flCzXv+7OyEKguGKjfYV8Yn+6+WTMl9wEAp4otyHicY9Ju36" +
            "d8u3JfWlravtbXgftOltntM+TQ2acZw7/vw/K2ff+uVOxbIxMFZLvti7A02TfniMI+ljC+fULNDfsyJubuaxeLBMsZGxuD5SZLsOwDAPLAKVR4" +
            "nOs/VLrvsm/SPvGbfvuiUqz3Hf6qsU+7XWzfDjnWfVl7Svatc09EkQvoFd93V4UNRa4+y2bf89+a+1jC+PYp3/65FwAuKitXeJwBHADj//p+ar" +
            "49Cle+pptEvg4tMr6cxCC+KVwPvm3n+73EJA4HeJwBVACr/3e+P79cj0K/uB5Fv/p+Sr/fT02/xSBQv6rxUr9vEkO/VONFv7BySL+WQ0u/exRO" +
            "v2DlUL9GtlO/ZmZGv0w3Sb8xCEy/jZdOv3NoUb9YOVS/PQpXvxwrKNp4nAFUAKv/i2xHv3E9Sr/NzEy/sp1Pv5huUr99P1W/YhBYv4PASr9okU" +
            "2/TmJQv6rxUr+PwlW/dZNYv1pkW7+oxku/jZdOv+kmUb/P91O/tMhWv5qZWb/2KFy/YD0t83icAVQAq/8pXE+/hetRv2q8VL9QjVe/rBxavzVe" +
            "Wr8bL12/xSBQv6rxUr+PwlW/7FFYv9EiW78tsl2/EoNgv0a2U78rh1a/hxZZvxBYWb9t51u/Urhev65HYb/vsCn8eJwBHADj/+F6VL/HS1e/I9" +
            "tZvwisXL9kO1+/7nxfv0oMYr/Vyg44eJwBVACr/6MB7kCSy+1AUI3tQCNK7UBN8+xAtoTsQCnt60DaG+pATtHpQNiB6UCrPulAMuboQD556EAN" +
            "4OdA+zrmQJvm5UBokeVAkzrlQHPX5EAHX+RAM8TjQJRTLWV4nAFUAKv/7lriQIv94UCEnuFAZDvhQCnL4ECMSuBAcazfQGx43kC/Dt5AWKjdQN" +
            "k93UC0yNxAuEDcQCeg20BGlNpAfh3aQNCz2UBSSdlAidLYQBdI2EASpddAhVEr2XicAVQAq/+WstZA4C3WQO/J1UD+ZdVA2PDUQPFj1EDTvNNA" +
            "W9PSQBQ/0kBa9dFAPZvRQHQk0UDRkdBAVOPPQPJBz0C+n85AMlXOQEHxzUBdbc1An83MQNcSzEAUBC7BeJwBHADj/6wczEAZc8tA2PDKQFFryk" +
            "DZzslAKxjJQAFNyEDKzQ1W"
        const val NKG_HORIZONTAL = "SUkqAAgAAAAUAAABBAABAAAABwAAAAEBBAABAAAACgAAAAIBAwACAAAAIAAgAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABEBBAAIAAAA/gAAAB" +
            "UBAwABAAAAAgAAABYBBAABAAAAAwAAABcBAwAIAAAAHgEAABoBBQABAAAALgEAABsBBQABAAAANgEAABwBAwABAAAAAgAAACgBAwABAAAAAQAA" +
            "ADEBAgAMAAAAPgEAAFIBAwABAAAAAAAAAFMBAwACAAAAAwADAA6DDAADAAAASgEAAIKEDAAGAAAAYgEAAK+HAwAUAAAAkgEAAICkAgDwAQAAug" +
            "EAAAAAAACwAwAADwQAAGcEAACwBAAA1wQAADYFAACVBQAA9AUAAF8AWABJACcAXwBfAF8AJwABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkA" +
            "VVVVVVVVxT9VVVVVVVW1PwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACAMUAAAAAAAEBOQAAAAAAAAAAAAQABAAEABAAABA" +
            "AAAQACAAEEAAABAAIAAAgAAAEAbSMAEAAAAQDTIDxHREFMTWV0YWRhdGE+CiAgPEl0ZW0gbmFtZT0iYXJlYV9vZl91c2UiPk5vcmRpYyBhbmQg" +
            "QmFsdGljIGNvdW50cmllczwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiI+TktHX1JGMTd2ZWwgbW9kZWw8L0l0ZW0+CiAgPEl0ZW" +
            "0gbmFtZT0iVFlQRSI+VkVMT0NJVFk8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iMCIgcm9sZT0idW5pdHR5cGUiPm1p" +
            "bGxpbWV0cmVzIHBlciB5ZWFyPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjAiIHJvbGU9ImRlc2NyaXB0aW9uIj" +
            "5lYXN0X3ZlbG9jaXR5PC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjEiIHJvbGU9InVuaXR0eXBlIj5taWxsaW1ldHJl" +
            "cyBwZXIgeWVhcjwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxlPSIxIiByb2xlPSJkZXNjcmlwdGlvbiI+bm9ydGhfdm" +
            "Vsb2NpdHk8L0l0ZW0+CjwvR0RBTE1ldGFkYXRhPgAAAAAAAAB4nGNrnLqv+UDXPqHmhn0u3Tn7Pl3y3WcaZ7Wv8qXavvPfJ++bLNGyz21b8b5O" +
            "x4R9K45573sTaLHv8VLpfff9e/flCzXv+7OyEKguGKjfYV8Yn+6+WTMl9wEAp4otyHicY9Ju36d8u3JfWlravtbXgftOltntM+TQ2acZw7/vw/" +
            "K2ff+uVOxbIxMFZLvti7A02TfniMI+ljC+fULNDfsyJubuaxeLBMsZGxuD5SZLsOwDAPLAKVR4nOs/VLrvsm/SPvGbfvuiUqz3Hf6qsU+7XWzf" +
            "DjnWfVl7Svatc09EkQvoFd93V4UNRa4+y2bf89+a+1jC+PYp3/65FwAuKitXeJwBHADj//p+ar49Cle+pptEvg4tMr6cxCC+KVwPvm3n+73EJA" +
            "4HeJwBVACr/3e+P79cj0K/uB5Fv/p+Sr/fT02/xSBQv6rxUr9vEkO/VONFv7BySL+WQ0u/exROv2DlUL9GtlO/ZmZGv0w3Sb8xCEy/jZdOv3No" +
            "Ub9YOVS/PQpXvxwrKNp4nAFUAKv/i2xHv3E9Sr/NzEy/sp1Pv5huUr99P1W/YhBYv4PASr9okU2/TmJQv6rxUr+PwlW/dZNYv1pkW7+oxku/jZ" +
            "dOv+kmUb/P91O/tMhWv5qZWb/2KFy/YD0t83icAVQAq/8pXE+/hetRv2q8VL9QjVe/rBxavzVeWr8bL12/xSBQv6rxUr+PwlW/7FFYv9EiW78t" +
            "sl2/EoNgv0a2U78rh1a/hxZZvxBYWb9t51u/Urhev65HYb/vsCn8eJwBHADj/+F6VL/HS1e/I9tZvwisXL9kO1+/7nxfv0oMYr/Vyg44"
        const val CANADA = "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwAGAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAABgAAAB" +
            "oBBQABAAAAIgEAABsBBQABAAAAKgEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAAMgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAAGAAAAPgEAAEUBAwAGAAAAVgEAAFIBAwAFAAAAYgEAAFMBAwAGAAAAbAEAAA6DDAADAAAAeAEAAIKEDAAGAAAAkA" +
            "EAAK+HAwAUAAAAwAEAAICkAgAzBAAA6AEAAAAAAAAgACAAIAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAIAYAAL8GAABXBwAA" +
            "8AcAAIEIAAAoCQAAnwCYAJkAkQCnAJMAAAAAAAAAAAAAAAMAAwADAAMAAwADAAAAAAAAANA/AAAAAAAA0D8AAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAA4FLAAAAAAADARkAAAAAAAAAAAAEAAQABAAQAAAQAAAEAAgABBAAAAQACAAAIAAABAD8gABAAAAEAPiA8R0RBTE1l" +
            "dGFkYXRhPgogIDxJdGVtIG5hbWU9ImFyZWFfb2ZfdXNlIj5DYW5hZGE8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVFlQRSI+VkVMT0NJVFk8L0l0ZW" +
            "0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iMCIgcm9sZT0idW5pdHR5cGUiPm1pbGxpbWV0cmVzIHBlciB5ZWFyPC9JdGVtPgog" +
            "IDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjAiIHJvbGU9ImRlc2NyaXB0aW9uIj5lYXN0X3ZlbG9jaXR5PC9JdGVtPgogIDxJdG" +
            "VtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjEiIHJvbGU9InVuaXR0eXBlIj5taWxsaW1ldHJlcyBwZXIgeWVhcjwvSXRlbT4KICA8SXRlbSBu" +
            "YW1lPSJERVNDUklQVElPTiIgc2FtcGxlPSIxIiByb2xlPSJkZXNjcmlwdGlvbiI+bm9ydGhfdmVsb2NpdHk8L0l0ZW0+CiAgPEl0ZW0gbmFtZT" +
            "0iVU5JVFRZUEUiIHNhbXBsZT0iMiIgcm9sZT0idW5pdHR5cGUiPm1pbGxpbWV0cmVzIHBlciB5ZWFyPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRF" +
            "U0NSSVBUSU9OIiBzYW1wbGU9IjIiIHJvbGU9ImRlc2NyaXB0aW9uIj51cF92ZWxvY2l0eTwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRS" +
            "Igc2FtcGxlPSIzIiByb2xlPSJ1bml0dHlwZSI+bWlsbGltZXRyZXMgcGVyIHllYXI8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04i" +
            "IHNhbXBsZT0iMyIgcm9sZT0iZGVzY3JpcHRpb24iPmVhc3RfdmVsb2NpdHlfYWNjdXJhY3k8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUE" +
            "UiIHNhbXBsZT0iNCIgcm9sZT0idW5pdHR5cGUiPm1pbGxpbWV0cmVzIHBlciB5ZWFyPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9O" +
            "IiBzYW1wbGU9IjQiIHJvbGU9ImRlc2NyaXB0aW9uIj5ub3J0aF92ZWxvY2l0eV9hY2N1cmFjeTwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVF" +
            "lQRSIgc2FtcGxlPSI1IiByb2xlPSJ1bml0dHlwZSI+bWlsbGltZXRyZXMgcGVyIHllYXI8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJ" +
            "T04iIHNhbXBsZT0iNSIgcm9sZT0iZGVzY3JpcHRpb24iPnVwX3ZlbG9jaXR5X2FjY3VyYWN5PC9JdGVtPgo8L0dEQUxNZXRhZGF0YT4AAAAAAA" +
            "B4nHP4z8DAeIABDph///on/B3BL5lmwbVEAMH/vFqQ3YMJwbdnQNX/SJCDieM3gv+6ZdHG0pMIPneUp8jZQgTf4T8jAwOSfoZ/7ILvkfRzG4qy" +
            "zBJE8L+xbtoRZ4usn4GB4SCCL/DogwArJ4L/4KN1vKcPgt9++JrE39O49Qs9fsLKJYHgn5jZXjxJGMGPCNqm97ucYRSMgmEBAIinMQF4nDvAwM" +
            "DA4MAAByzs7KzMzxB8Ff+j5+bEIfjbD23luPEJwd/PiKr/Dz/bv79fEHznly9uq79C8E2vtk25woHgH2BA1S//79//V38QfJbA7490liH4KQt0" +
            "UqQDceu3f/f+69dfCH5xsq+K0nQE3zlfuvP3etz69d59+fkbyX4r2eR3F9sRfOujLx9eSWIYBaNgWAAAmMU4AXicc2BgYGA4wAAHMn///Pr1Hc" +
            "G/+mbemrjpCP7LV2LPF/ci+A5o+tlY/v/5+w/Bj5E5smZWHYJ/sz/x3hkk/fYg4iCC/4X138/fogj+kRe8bvaHEPxj34/XhK/Erf8O87+fvwwQ" +
            "fKvl6+0VBBH8k/e3BN8qx61/ByPD79+BCP7MSL+tswsQfMuuD51nfjCMglEwLAAAUZU8AXics2MAgkMMcLDE9ttJQX8Ef0e3gYC3EYI/1yXq+g" +
            "M+BN8OTf91gc83ONwQfLYri+dr7kbwJ4XFPfCciFv/vc//DrOnI/ina+0tIl4i+DvcLvL80cStf+dDVq3fNgi+REJu+4s1CH7d6voyyZO49a/n" +
            "Z5H6YILg2/xLdVX+ieBfTUtatlqIYRSMgmEBAJNWMQF4nLNjZPjPcIgBDp6b/zwpwYHg++5gXmErjODvU1DUiqhH8O0ZGP4zHkTwxXi+PeD6h+" +
            "Bv3Vj5Ivoegq+7/sCBR0j2gfQj2y/97f9WPl0EP8V1/YGcGgQ/O//ghH43JP3/GRgZkOxnuMql+/c7gqt34gffkgQEn2na1NP6NxF8O0YGBmT9" +
            "XwSZhb98RPAFfBzStC8j+DfW3gzjt2UYBaNgWAAA/8I1AXics2NgYGA4xAAH1cYsb9miEfyYA2tm6hUi+AfKvRdd5kTw7dD0L+dn+MgYgeCL3D" +
            "S/c0kPwf/bY9xda4Nb/4Ffv79+SEPwD065ssDrLYJvLDlBvKcRt/5NT1/K/MpC8INt2lLurEbwQz5Hmro8x61/6h8G4e+pCL7OayeXv0jusTig" +
            "etj8JcMoGAXDAgAAaO0zAQ=="
    }
}
