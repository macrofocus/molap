/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * The NZGD2000 model is an extract of PROJ-data: Copyright Land Information New Zealand (CC BY 4.0):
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
 * Deformation models: a model cut from PROJ's NZGD2000 deformation model (its secular velocities, the reverse step of
 * the Secretary Island earthquake and the piecewise relaxation of the Dusky Sound one, around Fiordland), and models
 * made for the test of the time functions it does not use (constant, exponential, step, piecewise extrapolated
 * linearly) and of the other ways of applying offsets (geocentric, in degrees); the positions PROJ 9.8's defmodel
 * gives through the same files. PROJ's whole NZGD2000 model (32 components) read the same, within a micrometre, at 70
 * points and epochs.
 */
class DeformationModelTest {
    private fun bytes(name: String): ByteArray = Base64.decode(FILES[name] ?: throw IllegalArgumentException("No file $name"))

    private fun model(name: String) = DeformationModel.parse(bytes(name).decodeToString()) { bytes(it) }

    private val grs80 = CoordinateSystem.parse(
        """GEOGCS["NZGD2000",DATUM["New_Zealand_Geodetic_Datum_2000",SPHEROID["GRS 1980",6378137,298.257222101]],PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433]]""",
    )!!

    /** A displacement by PROJ: forward (source to target) or inverse, of a longitude, latitude and height at an epoch. */
    private class Ref(val forward: Boolean, val longitude: Double, val latitude: Double, val height: Double, val epoch: Double, val x: Double, val y: Double, val z: Double)

    private val references = mapOf(
        "NZ" to listOf(
            Ref(true, 166.9, -45.5, 0.0, 2000.0, 166.900006809360, -45.499997687788, 0.188967994),
            Ref(false, 166.9, -45.5, 0.0, 2000.0, 166.899993190567, -45.500002312248, -0.188970457),
            Ref(true, 166.9, -45.5, 0.0, 2003.0, 166.900006222304, -45.499996652498, 0.188967994),
            Ref(false, 166.9, -45.5, 0.0, 2003.0, 166.899993777605, -45.500003347534, -0.188970699),
            Ref(true, 166.9, -45.5, 0.0, 2004.0, 166.900005868734, -45.499996359947, 0.182507994),
            Ref(false, 166.9, -45.5, 0.0, 2004.0, 166.899994131173, -45.500003640073, -0.182511303),
            Ref(true, 166.9, -45.5, 0.0, 2009.6, 166.899999516515, -45.499996213124, 0.038279552),
            Ref(false, 166.9, -45.5, 0.0, 2009.6, 166.900000483480, -45.500003786872, -0.038279790),
            Ref(true, 166.9, -45.5, 0.0, 2010.5, 166.899998732589, -45.499996109024, 0.021602055),
            Ref(false, 166.9, -45.5, 0.0, 2010.5, 166.900001267414, -45.500003890971, -0.021602159),
            Ref(true, 166.9, -45.5, 0.0, 2018.0, 166.899996477667, -45.499993788257, 0.000000000),
            Ref(false, 166.9, -45.5, 0.0, 2018.0, 166.900003522369, -45.500006211731, 0.000000000),
            Ref(true, 166.5, -45.2, 100.0, 2000.0, 166.500002310043, -45.199998978950, 99.991134801),
            Ref(false, 166.5, -45.2, 100.0, 2000.0, 166.499997689970, -45.200001021052, 100.008863626),
            Ref(true, 166.5, -45.2, 100.0, 2003.0, 166.500002169564, -45.199997793627, 99.991134801),
            Ref(false, 166.5, -45.2, 100.0, 2003.0, 166.499997830447, -45.200002206380, 100.008862989),
            Ref(true, 166.5, -45.2, 100.0, 2004.0, 166.500000881278, -45.199997576296, 100.098114802),
            Ref(false, 166.5, -45.2, 100.0, 2004.0, 166.499999118719, -45.200002423708, 99.901884656),
            Ref(true, 166.5, -45.2, 100.0, 2009.6, 166.499999774592, -45.199996030099, 100.020578773),
            Ref(false, 166.5, -45.2, 100.0, 2009.6, 166.500000225414, -45.200003969901, 99.979421070),
            Ref(true, 166.5, -45.2, 100.0, 2010.5, 166.499999634802, -45.199995751560, 100.011613087),
            Ref(false, 166.5, -45.2, 100.0, 2010.5, 166.500000365207, -45.200004248438, 99.988386819),
            Ref(true, 166.5, -45.2, 100.0, 2018.0, 166.499999157123, -45.199992888066, 100.000000000),
            Ref(false, 166.5, -45.2, 100.0, 2018.0, 166.500000842906, -45.200007111925, 100.000000000),
        ),
        "ADDITION" to listOf(
            Ref(true, 10.7, 45.9, 100.0, 1990.0, 10.699999181443, 45.899999399338, 99.439995850),
            Ref(false, 10.7, 45.9, 100.0, 1990.0, 10.700000818558, 45.900000600663, 100.560004563),
            Ref(true, 10.7, 45.9, 100.0, 2004.0, 10.700000299025, 45.900000219427, 100.221573059),
            Ref(false, 10.7, 45.9, 100.0, 2004.0, 10.699999700975, 45.899999780574, 99.778427001),
            Ref(true, 10.7, 45.9, 100.0, 2008.17, 10.700001136911, 45.900000834272, 100.497560239),
            Ref(false, 10.7, 45.9, 100.0, 2008.17, 10.699998863090, 45.899999165729, 99.502440268),
            Ref(true, 10.7, 45.9, 100.0, 2008.2, 10.700001138660, 45.900000835555, 100.499179777),
            Ref(false, 10.7, 45.9, 100.0, 2008.2, 10.699998861341, 45.899999164445, 99.500820732),
            Ref(true, 10.7, 45.9, 100.0, 2010.0, 10.700001243573, 45.900000912541, 100.596352086),
            Ref(false, 10.7, 45.9, 100.0, 2010.0, 10.699998756428, 45.899999087460, 99.403648579),
            Ref(true, 10.7, 45.9, 100.0, 2012.0, 10.700001589336, 45.900001166264, 100.723922237),
            Ref(false, 10.7, 45.9, 100.0, 2012.0, 10.699998410666, 45.899998833737, 99.276078794),
            Ref(true, 10.7, 45.9, 100.0, 2016.87, 10.700002380361, 45.900001746723, 100.997801774),
            Ref(false, 10.7, 45.9, 100.0, 2016.87, 10.699997619644, 45.899998253281, 99.002200357),
            Ref(true, 10.7, 45.9, 100.0, 2016.9, 10.700002382364, 45.900001748193, 100.999443077),
            Ref(false, 10.7, 45.9, 100.0, 2016.9, 10.699997617641, 45.899998251811, 99.000559059),
            Ref(true, 10.7, 45.9, 100.0, 2040.0, 10.700003749717, 45.900002751564, 102.248281007),
            Ref(false, 10.7, 45.9, 100.0, 2040.0, 10.699996250296, 45.899997248444, 97.751726588),
            Ref(true, 11.3, 46.6, 0.0, 1990.0, 11.299998629551, 46.599999026231, -0.921488082),
            Ref(false, 11.3, 46.6, 0.0, 1990.0, 11.300001370450, 46.600000973770, 0.921488767),
            Ref(true, 11.3, 46.6, 0.0, 2004.0, 11.300000500636, 46.600000355725, 0.364727461),
            Ref(false, 11.3, 46.6, 0.0, 2004.0, 11.299999499364, 46.599999644275, -0.364727362),
            Ref(true, 11.3, 46.6, 0.0, 2008.17, 11.300001903446, 46.600001352489, 0.816618149),
            Ref(false, 11.3, 46.6, 0.0, 2008.17, 11.299998096556, 46.599998647513, -0.816617310),
            Ref(true, 11.3, 46.6, 0.0, 2008.2, 11.300001906374, 46.600001354569, 0.819286303),
            Ref(false, 11.3, 46.6, 0.0, 2008.2, 11.299998093628, 46.599998645433, -0.819285460),
            Ref(true, 11.3, 46.6, 0.0, 2010.0, 11.300002082022, 46.600001479375, 0.979375534),
            Ref(false, 11.3, 46.6, 0.0, 2010.0, 11.299997917981, 46.599998520627, -0.979374432),
            Ref(true, 11.3, 46.6, 0.0, 2012.0, 11.300002660907, 46.600001890701, 1.188468735),
            Ref(false, 11.3, 46.6, 0.0, 2012.0, 11.299997339097, 46.599998109302, -1.188467027),
            Ref(true, 11.3, 46.6, 0.0, 2016.87, 11.300003985261, 46.600002831717, 1.639076882),
            Ref(false, 11.3, 46.6, 0.0, 2016.87, 11.299996014748, 46.599997168289, -1.639073352),
            Ref(true, 11.3, 46.6, 0.0, 2016.9, 11.300003988615, 46.600002834100, 1.641779699),
            Ref(false, 11.3, 46.6, 0.0, 2016.9, 11.299996011394, 46.599997165906, -1.641776159),
            Ref(true, 11.3, 46.6, 0.0, 2040.0, 11.300006277872, 46.600004460726, 3.699114161),
            Ref(false, 11.3, 46.6, 0.0, 2040.0, 11.299993722150, 46.599995539289, -3.699101577),
        ),
        "GEOCENTRIC" to listOf(
            Ref(true, 10.7, 45.9, 100.0, 1990.0, 10.699999181443, 45.899999399338, 99.439995850),
            Ref(false, 10.7, 45.9, 100.0, 1990.0, 10.700000818558, 45.900000600663, 100.560004563),
            Ref(true, 10.7, 45.9, 100.0, 2004.0, 10.700000299025, 45.900000219427, 100.221573059),
            Ref(false, 10.7, 45.9, 100.0, 2004.0, 10.699999700975, 45.899999780574, 99.778427001),
            Ref(true, 10.7, 45.9, 100.0, 2008.17, 10.700001136912, 45.900000834272, 100.497560239),
            Ref(false, 10.7, 45.9, 100.0, 2008.17, 10.699998863090, 45.899999165729, 99.502440268),
            Ref(true, 10.7, 45.9, 100.0, 2008.2, 10.700001138660, 45.900000835555, 100.499179777),
            Ref(false, 10.7, 45.9, 100.0, 2008.2, 10.699998861341, 45.899999164445, 99.500820732),
            Ref(true, 10.7, 45.9, 100.0, 2010.0, 10.700001243573, 45.900000912541, 100.596352086),
            Ref(false, 10.7, 45.9, 100.0, 2010.0, 10.699998756428, 45.899999087460, 99.403648579),
            Ref(true, 10.7, 45.9, 100.0, 2012.0, 10.700001589336, 45.900001166264, 100.723922237),
            Ref(false, 10.7, 45.9, 100.0, 2012.0, 10.699998410666, 45.899998833737, 99.276078794),
            Ref(true, 10.7, 45.9, 100.0, 2016.87, 10.700002380361, 45.900001746723, 100.997801774),
            Ref(false, 10.7, 45.9, 100.0, 2016.87, 10.699997619644, 45.899998253281, 99.002200357),
            Ref(true, 10.7, 45.9, 100.0, 2016.9, 10.700002382364, 45.900001748193, 100.999443077),
            Ref(false, 10.7, 45.9, 100.0, 2016.9, 10.699997617641, 45.899998251811, 99.000559059),
            Ref(true, 10.7, 45.9, 100.0, 2040.0, 10.700003749718, 45.900002751564, 102.248281007),
            Ref(false, 10.7, 45.9, 100.0, 2040.0, 10.699996250295, 45.899997248445, 97.751726588),
            Ref(true, 11.3, 46.6, 0.0, 1990.0, 11.299998629551, 46.599999026231, -0.921488082),
            Ref(false, 11.3, 46.6, 0.0, 1990.0, 11.300001370450, 46.600000973770, 0.921488767),
            Ref(true, 11.3, 46.6, 0.0, 2004.0, 11.300000500636, 46.600000355725, 0.364727461),
            Ref(false, 11.3, 46.6, 0.0, 2004.0, 11.299999499364, 46.599999644275, -0.364727362),
            Ref(true, 11.3, 46.6, 0.0, 2008.17, 11.300001903446, 46.600001352489, 0.816618149),
            Ref(false, 11.3, 46.6, 0.0, 2008.17, 11.299998096556, 46.599998647513, -0.816617310),
            Ref(true, 11.3, 46.6, 0.0, 2008.2, 11.300001906374, 46.600001354569, 0.819286303),
            Ref(false, 11.3, 46.6, 0.0, 2008.2, 11.299998093628, 46.599998645433, -0.819285460),
            Ref(true, 11.3, 46.6, 0.0, 2010.0, 11.300002082022, 46.600001479375, 0.979375534),
            Ref(false, 11.3, 46.6, 0.0, 2010.0, 11.299997917981, 46.599998520627, -0.979374432),
            Ref(true, 11.3, 46.6, 0.0, 2012.0, 11.300002660907, 46.600001890701, 1.188468735),
            Ref(false, 11.3, 46.6, 0.0, 2012.0, 11.299997339097, 46.599998109302, -1.188467027),
            Ref(true, 11.3, 46.6, 0.0, 2016.87, 11.300003985261, 46.600002831717, 1.639076882),
            Ref(false, 11.3, 46.6, 0.0, 2016.87, 11.299996014748, 46.599997168289, -1.639073352),
            Ref(true, 11.3, 46.6, 0.0, 2016.9, 11.300003988615, 46.600002834100, 1.641779699),
            Ref(false, 11.3, 46.6, 0.0, 2016.9, 11.299996011394, 46.599997165906, -1.641776159),
            Ref(true, 11.3, 46.6, 0.0, 2040.0, 11.300006277872, 46.600004460726, 3.699114161),
            Ref(false, 11.3, 46.6, 0.0, 2040.0, 11.299993722150, 46.599995539289, -3.699101577),
        ),
        "DEGREE" to listOf(
            Ref(true, 10.7, 45.9, 100.0, 1990.0, 10.699999364777, 45.899999332368, 99.439995850),
            Ref(false, 10.7, 45.9, 100.0, 1990.0, 10.700000635223, 45.900000667633, 100.560004516),
            Ref(true, 10.7, 45.9, 100.0, 2004.0, 10.700000232052, 45.900000243891, 100.221573059),
            Ref(false, 10.7, 45.9, 100.0, 2004.0, 10.699999767948, 45.899999756109, 99.778426994),
            Ref(true, 10.7, 45.9, 100.0, 2008.17, 10.700000882274, 45.900000927288, 100.497560239),
            Ref(false, 10.7, 45.9, 100.0, 2008.17, 10.699999117726, 45.899999072712, 99.502440210),
            Ref(true, 10.7, 45.9, 100.0, 2008.2, 10.700000883631, 45.900000928714, 100.499179777),
            Ref(false, 10.7, 45.9, 100.0, 2008.2, 10.699999116370, 45.899999071286, 99.500820674),
            Ref(true, 10.7, 45.9, 100.0, 2010.0, 10.700000965047, 45.900001014284, 100.596352086),
            Ref(false, 10.7, 45.9, 100.0, 2010.0, 10.699999034954, 45.899998985717, 99.403648503),
            Ref(true, 10.7, 45.9, 100.0, 2012.0, 10.700001233368, 45.900001296295, 100.723922237),
            Ref(false, 10.7, 45.9, 100.0, 2012.0, 10.699998766633, 45.899998703706, 99.276078677),
            Ref(true, 10.7, 45.9, 100.0, 2016.87, 10.700001847225, 45.900001941471, 100.997801774),
            Ref(false, 10.7, 45.9, 100.0, 2016.87, 10.699998152778, 45.899998058532, 99.002200114),
            Ref(true, 10.7, 45.9, 100.0, 2016.9, 10.700001848780, 45.900001943105, 100.999443077),
            Ref(false, 10.7, 45.9, 100.0, 2016.9, 10.699998151224, 45.899998056898, 99.000558816),
            Ref(true, 10.7, 45.9, 100.0, 2040.0, 10.700002909883, 45.900003058346, 102.248281007),
            Ref(false, 10.7, 45.9, 100.0, 2040.0, 10.699997090126, 45.899996941662, 97.751725724),
            Ref(true, 11.3, 46.6, 0.0, 1990.0, 11.299998949938, 46.599998917529, -0.921488082),
            Ref(false, 11.3, 46.6, 0.0, 1990.0, 11.300001050063, 46.600001082472, 0.921488683),
            Ref(true, 11.3, 46.6, 0.0, 2004.0, 11.300000383596, 46.600000395435, 0.364727461),
            Ref(false, 11.3, 46.6, 0.0, 2004.0, 11.299999616404, 46.599999604565, -0.364727374),
            Ref(true, 11.3, 46.6, 0.0, 2008.17, 11.300001458454, 46.600001503468, 0.816618149),
            Ref(false, 11.3, 46.6, 0.0, 2008.17, 11.299998541548, 46.599998496534, -0.816617413),
            Ref(true, 11.3, 46.6, 0.0, 2008.2, 11.300001460697, 46.600001505780, 0.819286303),
            Ref(false, 11.3, 46.6, 0.0, 2008.2, 11.299998539305, 46.599998494222, -0.819285563),
            Ref(true, 11.3, 46.6, 0.0, 2010.0, 11.300001595281, 46.600001644518, 0.979375534),
            Ref(false, 11.3, 46.6, 0.0, 2010.0, 11.299998404720, 46.599998355483, -0.979374567),
            Ref(true, 11.3, 46.6, 0.0, 2012.0, 11.300002038833, 46.600002101760, 1.188468735),
            Ref(false, 11.3, 46.6, 0.0, 2012.0, 11.299997961169, 46.599997898242, -1.188467237),
            Ref(true, 11.3, 46.6, 0.0, 2016.87, 11.300003053577, 46.600003147823, 1.639076882),
            Ref(false, 11.3, 46.6, 0.0, 2016.87, 11.299996946429, 46.599996852183, -1.639073785),
            Ref(true, 11.3, 46.6, 0.0, 2016.9, 11.300003056146, 46.600003150472, 1.641779699),
            Ref(false, 11.3, 46.6, 0.0, 2016.9, 11.299996943860, 46.599996849534, -1.641776593),
            Ref(true, 11.3, 46.6, 0.0, 2040.0, 11.300004810215, 46.600004958678, 3.699114161),
            Ref(false, 11.3, 46.6, 0.0, 2040.0, 11.299995189800, 46.599995041336, -3.699103122),
        ),
    )

    @Test
    fun displacesAsProj() {
        for ((name, file) in listOf("NZ" to "mini_nz.json", "ADDITION" to "addition.json", "GEOCENTRIC" to "geocentric.json", "DEGREE" to "degree.json")) {
            val system = grs80.withDeformationModel(model(file))
            for (r in references.getValue(name)) {
                val at = system.atEpoch(r.epoch)
                val p = if (r.forward) at.toWgs84(r.longitude, r.latitude, r.height) else at.fromWgs84(r.longitude, r.latitude, r.height)
                val what = "$name ${if (r.forward) "forward" else "inverse"} ${r.longitude}, ${r.latitude} at ${r.epoch}"
                assertEquals(r.x, p[0], 1e-10, "longitude, $what")
                assertEquals(r.y, p[1], 1e-10, "latitude, $what")
                assertEquals(r.z, p[2], 1e-6, "height, $what")
            }
        }
    }

    /** Through models of components interpolated geocentrically (geocentric_bilinear), near the South Pole and not. */
    private val geocentricReferences = mapOf(
        "polar_addition" to listOf(
            Ref(true, 7.0, -88.3, 0.0, 2005.0, 7.000027752853, -88.299997865526, 0.021516292),
            Ref(false, 7.0, -88.3, 0.0, 2005.0, 6.999972247322, -88.300002134471, -0.021516289),
            Ref(true, 7.0, -88.3, 0.0, 2015.0, 7.000083254776, -88.299993573493, 0.021516292),
            Ref(false, 7.0, -88.3, 0.0, 2015.0, 6.999916746801, -88.300006426477, -0.021516281),
            Ref(true, 37.5, -86.6, 500.0, 2005.0, 37.500058157686, -86.599997475652, 500.018842732),
            Ref(false, 37.5, -86.6, 500.0, 2005.0, 37.499941842233, -86.600002524352, 499.981157290),
            Ref(true, 37.5, -86.6, 500.0, 2015.0, 37.500174920583, -86.599992441068, 500.018842732),
            Ref(false, 37.5, -86.6, 500.0, 2015.0, 37.499825078692, -86.600007558961, 499.981157334),
            Ref(true, 52.0, -85.2, 100.0, 2005.0, 52.000048061948, -85.199996469311, 100.044163597),
            Ref(false, 52.0, -85.2, 100.0, 2005.0, 51.999951938010, -85.200003530685, 99.955836500),
            Ref(true, 52.0, -85.2, 100.0, 2015.0, 52.000144315570, -85.199989423524, 100.044163597),
            Ref(false, 52.0, -85.2, 100.0, 2015.0, 51.999855684050, -85.200010576441, 99.955836693),
            Ref(true, 0.5, -88.95, 0.0, 2005.0, 0.499953316052, -88.949998772112, 0.018423831),
            Ref(false, 0.5, -88.95, 0.0, 2005.0, 0.500046683819, -88.950001227885, -0.018423764),
            Ref(true, 0.5, -88.95, 0.0, 2015.0, 0.499859945727, -88.949996313530, 0.018423831),
            Ref(false, 0.5, -88.95, 0.0, 2015.0, 0.500140053109, -88.950003686446, -0.018423632),
        ),
        "polar_geocentric" to listOf(
            Ref(true, 7.0, -88.3, 0.0, 2005.0, 7.000027752818, -88.299997865526, 0.021516292),
            Ref(false, 7.0, -88.3, 0.0, 2005.0, 6.999972247357, -88.300002134471, -0.021516289),
            Ref(true, 7.0, -88.3, 0.0, 2015.0, 7.000083254462, -88.299993573491, 0.021516292),
            Ref(false, 7.0, -88.3, 0.0, 2015.0, 6.999916747115, -88.300006426479, -0.021516281),
            Ref(true, 37.5, -86.6, 500.0, 2005.0, 37.500058157643, -86.599997475650, 500.018842732),
            Ref(false, 37.5, -86.6, 500.0, 2005.0, 37.499941842276, -86.600002524353, 499.981157290),
            Ref(true, 37.5, -86.6, 500.0, 2015.0, 37.500174920194, -86.599992441052, 500.018842732),
            Ref(false, 37.5, -86.6, 500.0, 2015.0, 37.499825079080, -86.600007558977, 499.981157334),
            Ref(true, 52.0, -85.2, 100.0, 2005.0, 52.000048061913, -85.199996469310, 100.044163597),
            Ref(false, 52.0, -85.2, 100.0, 2005.0, 51.999951938045, -85.200003530686, 99.955836500),
            Ref(true, 52.0, -85.2, 100.0, 2015.0, 52.000144315253, -85.199989423509, 100.044163597),
            Ref(false, 52.0, -85.2, 100.0, 2015.0, 51.999855684367, -85.200010576456, 99.955836693),
            Ref(true, 0.5, -88.95, 0.0, 2005.0, 0.499953316106, -88.949998772112, 0.018423831),
            Ref(false, 0.5, -88.95, 0.0, 2005.0, 0.500046683764, -88.950001227886, -0.018423764),
            Ref(true, 0.5, -88.95, 0.0, 2015.0, 0.499859946219, -88.949996313527, 0.018423831),
            Ref(false, 0.5, -88.95, 0.0, 2015.0, 0.500140052617, -88.950003686449, -0.018423632),
        ),
        "mid_addition" to listOf(
            Ref(true, 10.7, 45.9, 100.0, 2005.0, 10.700004875383, 45.900003369025, 100.022639020),
            Ref(false, 10.7, 45.9, 100.0, 2005.0, 10.699995124633, 45.899996630970, 99.977360906),
            Ref(true, 10.7, 45.9, 100.0, 2015.0, 10.700014625562, 45.900010107043, 100.022639020),
            Ref(false, 10.7, 45.9, 100.0, 2015.0, 10.699985374586, 45.899989892913, 99.977360758),
            Ref(true, 11.3, 46.6, 0.0, 2005.0, 11.300006746669, 46.600003465707, 0.030438489),
            Ref(false, 11.3, 46.6, 0.0, 2005.0, 11.299993253316, 46.599996534280, -0.030438439),
            Ref(true, 11.3, 46.6, 0.0, 2015.0, 11.300020239307, 46.600010397549, 0.030438489),
            Ref(false, 11.3, 46.6, 0.0, 2015.0, 11.299979760563, 46.599989602328, -0.030438340),
        ),
        "mid_geocentric" to listOf(
            Ref(true, 10.7, 45.9, 100.0, 2005.0, 10.700004875384, 45.900003369025, 100.022639020),
            Ref(false, 10.7, 45.9, 100.0, 2005.0, 10.699995124633, 45.899996630970, 99.977360906),
            Ref(true, 10.7, 45.9, 100.0, 2015.0, 10.700014625565, 45.900010107042, 100.022639020),
            Ref(false, 10.7, 45.9, 100.0, 2015.0, 10.699985374584, 45.899989892914, 99.977360758),
            Ref(true, 11.3, 46.6, 0.0, 2005.0, 11.300006746670, 46.600003465706, 0.030438489),
            Ref(false, 11.3, 46.6, 0.0, 2005.0, 11.299993253316, 46.599996534280, -0.030438439),
            Ref(true, 11.3, 46.6, 0.0, 2015.0, 11.300020239311, 46.600010397547, 0.030438489),
            Ref(false, 11.3, 46.6, 0.0, 2015.0, 11.299979760559, 46.599989602330, -0.030438340),
        ),
    )

    private fun geocentricModel(name: String, interpolation: String? = null): DeformationModel {
        var text = Base64.decode(GEOCENTRIC_FILES.getValue("$name.json")).decodeToString()
        if (interpolation != null) text = text.replace("\"geocentric_bilinear\"", "\"$interpolation\"")
        return DeformationModel.parse(text) { Base64.decode(GEOCENTRIC_FILES.getValue(it)) }
    }

    @Test
    fun geocentricBilinearAsProj() {
        val wgs84 = CoordinateSystem.WGS84_DEGREES
        for ((name, references) in geocentricReferences) {
            val system = wgs84.withDeformationModel(geocentricModel(name))
            for (r in references) {
                val at = system.atEpoch(r.epoch)
                val p = if (r.forward) at.toWgs84(r.longitude, r.latitude, r.height) else at.fromWgs84(r.longitude, r.latitude, r.height)
                val what = "$name ${if (r.forward) "forward" else "inverse"} ${r.longitude}, ${r.latitude} at ${r.epoch}"
                assertEquals(r.x, p[0], 1e-10, "longitude, $what")
                assertEquals(r.y, p[1], 1e-10, "latitude, $what")
                assertEquals(r.z, p[2], 1e-6, "height, $what")
            }
        }
        // near the pole, the offsets interpolated as vectors differ from those interpolated east and north: by
        // metres here, between nodes 15° of longitude apart
        val geocentric = wgs84.withDeformationModel(geocentricModel("polar_addition")).atEpoch(2015.0).toWgs84(37.5, -86.6, 500.0)
        val bilinear = wgs84.withDeformationModel(geocentricModel("polar_addition", "bilinear")).atEpoch(2015.0).toWgs84(37.5, -86.6, 500.0)
        assertTrue(kotlin.math.abs(geocentric[0] - bilinear[0]) * 111320 * kotlin.math.cos(-86.6 * kotlin.math.PI / 180) > 0.01, "${geocentric.toList()} ${bilinear.toList()}")
    }

    @Test
    fun theModelItself() {
        val nz = model("mini_nz.json")
        assertEquals(3, nz.componentCount)
        assertEquals("EPSG:4959", nz.sourceCrs)
        assertEquals("EPSG:7907", nz.targetCrs)
        assertEquals("20180701", nz.version)
        // in two dimensions, the horizontal displacement of three
        val r = references.getValue("NZ").first { it.forward && it.height == 0.0 }
        val flat = grs80.withDeformationModel(nz).atEpoch(r.epoch).toWgs84(r.longitude, r.latitude)
        assertEquals(r.x, flat[0], 1e-10)
        assertEquals(r.y, flat[1], 1e-10)
        // the system the target of the model: its directions swapped
        val reverse = grs80.withDeformationModel(nz, reverse = true).atEpoch(r.epoch).fromWgs84(r.longitude, r.latitude, r.height)
        assertEquals(r.x, reverse[0], 1e-10)
        assertEquals(r.z, reverse[2], 1e-6)
    }

    @Test
    fun epochs() {
        assertEquals(2000.0, DeformationModel.decimalYear("2000-01-01T00:00:00Z"))
        assertEquals(2016.0 + (317 + (11 + (2 + 56.0 / 60) / 60) / 24) / 366, DeformationModel.decimalYear("2016-11-13T11:02:56Z"), 1e-12)
        assertEquals(2001.5 - 0.5 / 365 + 0.5 / 365, DeformationModel.decimalYear("2001-07-02T12:00:00Z"), 1e-3)
        val system = grs80.withDeformationModel(model("addition.json"))
        // without an epoch, no displacement; outside the model, its time extent or a component, no position
        system.toWgs84(10.7, 45.9, 100.0).zip(doubleArrayOf(10.7, 45.9, 100.0)).forEach { (a, e) -> assertEquals(e, a, 1e-12) }
        assertTrue(system.atEpoch(2000.0).toWgs84(20.0, 45.9, 100.0)[0].isNaN())
        assertTrue(system.atEpoch(1850.0).toWgs84(10.7, 45.9, 100.0)[0].isNaN())
    }

    @Test
    fun dataFramesAtAnEpoch() {
        val wkt = WKTReader()
        val r = references.getValue("NZ").first { it.forward && it.epoch == 2010.5 }
        val editable = MutableColumnStoreDataFrame(columnStoreOf("geometry" to dataColumnOf(Geometry::class, listOf(wkt.read("POINT Z (${r.longitude} ${r.latitude} ${r.height})")))))
        val system = grs80.withDeformationModel(model("mini_nz.json")).atEpoch(2010.5)
        val itrf = editable.toCrs("geometry", CoordinateSystem.WGS84_DEGREES, system)
        assertEquals(r.y, (itrf.getValueAt(0, "geometry") as Geometry).coordinate!!.y, 1e-10)
        val s = references.getValue("NZ").last { it.forward && it.epoch == 2010.5 }
        editable.setValueAt(0, "geometry", wkt.read("POINT Z (${s.longitude} ${s.latitude} ${s.height})"))
        assertEquals(s.z, (itrf.getValueAt(0, "geometry") as Geometry).coordinate!!.z, 1e-6)
    }

    @Test
    fun checksumsOfTheGrids() {
        // the master file of the cut NZGD2000 model with the MD5 checksums of its grids (those of PROJ's whole grids
        // left out with the cuts)
        val names = listOf("mini_nz_linz_nzgd2000-ndm-grid02.tif", "mini_nz_linz_nzgd2000-si20030821-grid01.tif", "mini_nz_linz_nzgd2000-ds20090715-grid013.tif")
        var text = bytes("mini_nz.json").decodeToString()
        for (name in names) text = text.replace("\"filename\": \"$name\"", "\"filename\": \"$name\", \"md5_checksum\": \"${org.molap.compression.Md5.hex(bytes(name)).uppercase()}\"")
        assertEquals(3, DeformationModel.parse(text) { bytes(it) }.componentCount)
        // a grid that is not the one of the model: refused, unless the checksums are not checked
        val other = { name: String -> if (name == names[1]) bytes(names[1]).copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() } else bytes(name) }
        val refusal = assertFailsWith<IllegalArgumentException> { DeformationModel.parse(text, file = other) }
        assertTrue(names[1] in refusal.message!!, refusal.message)
        assertEquals(3, DeformationModel.parse(text, verifyChecksums = false, file = other).componentCount)
    }

    private fun uncertaintyModel(edit: (String) -> String = { it }) =
        DeformationModel.parse(edit(Base64.decode(UNCERTAINTY_FILES.getValue("uncertainty.json")).decodeToString())) { Base64.decode(UNCERTAINTY_FILES.getValue(it)) }

    /**
     * The uncertainties of a model made for the test, computed by hand from the formulas of the format: grid a (3d,
     * horizontal uncertainties of 1, 2 and 3 cm by column, vertical of 4 cm) of a velocity from 2000 and of a reverse
     * step at 2015, grid b (horizontal uncertainties of 3 cm, a vertical of 2 cm in the component) of a step at 2010,
     * the uncertainty reference epoch 2012.
     */
    @Test
    fun uncertaintyAsTheFormatDefines() {
        val model = uncertaintyModel()
        assertEquals(2012.0, model.uncertaintyEpoch)
        val u = DoubleArray(2)
        // 2020: grid a √|(20 − 12) + (0 − (−1))| = 3 its scale factor (its two components added), grid b |1 − 1| = 0;
        // halfway between 1 and 2 cm, the variance (1² + 2²) / 2 (within the rounding of the Float32 of the grids)
        assertTrue(model.uncertainty(10.25, 46.5, 2020.0, u))
        assertEquals(kotlin.math.sqrt(9 * 0.00025), u[0], 1e-7)
        assertEquals(kotlin.math.sqrt(9 * 0.0016), u[1], 1e-7)
        // 2005: grid a |(5 − 12) + (−1 − (−1))| = 7, grid b |0 − 1| = 1
        model.uncertainty(10.25, 46.5, 2005.0, u)
        assertEquals(kotlin.math.sqrt(7 * 0.00025 + 1 * 0.03 * 0.03), u[0], 1e-7)
        assertEquals(kotlin.math.sqrt(7 * 0.0016 + 1 * 0.02 * 0.02), u[1], 1e-7)
        // at the reference epoch of the uncertainties, none; at a node, its value
        model.uncertainty(10.25, 46.5, 2012.0, u)
        assertEquals(listOf(0.0, 0.0), u.toList())
        model.uncertainty(10.0, 47.0, 2020.0, u)
        assertEquals(0.03, u[0], 1e-7)
        // outside the grids of the components but in the model: none; outside the model: NaN
        assertTrue(model.uncertainty(9.5, 46.5, 2020.0, u))
        assertEquals(listOf(0.0, 0.0), u.toList())
        assertFalse(model.uncertainty(13.0, 46.5, 2020.0, u))
        assertTrue(u[0].isNaN())
    }

    @Test
    fun displacementsBesideUncertainties() {
        // the bands of the uncertainties take nothing from the displacements: as PROJ gives them through the same files
        val system = grs80.withDeformationModel(uncertaintyModel())
        for (r in listOf(
            doubleArrayOf(10.25, 46.5, 100.0, 2005.0, 10.250005210871, 46.500007196763, 100.200000003),
            doubleArrayOf(10.25, 46.5, 100.0, 2020.0, 10.250026054357, 46.500035983817, 101.000000015),
        )) {
            val p = system.atEpoch(r[3]).toWgs84(r[0], r[1], r[2])
            assertEquals(r[4], p[0], 1e-10)
            assertEquals(r[5], p[1], 1e-10)
            assertEquals(r[6], p[2], 1e-6)
        }
        // and the uncertainty at the coordinates of the system
        val u = system.atEpoch(2020.0).deformationUncertainty(10.25, 46.5)
        assertEquals(kotlin.math.sqrt(9 * 0.00025), u[0], 1e-7)
        assertTrue(system.deformationUncertainty(10.25, 46.5)[0].isNaN(), "without an epoch")
        assertTrue(grs80.atEpoch(2020.0).deformationUncertainty(10.25, 46.5)[0].isNaN(), "without a model")
    }

    @Test
    fun uncertaintiesOfTheNzgd2000Model() {
        // its components without grids of uncertainties: their constants (1 cm), none at its uncertainty reference
        // epoch (2018-12-01), more the farther from it
        val nz = model("mini_nz.json")
        val u = DoubleArray(2)
        nz.uncertainty(166.9, -45.5, nz.uncertaintyEpoch, u)
        assertEquals(listOf(0.0, 0.0), u.toList())
        nz.uncertainty(166.9, -45.5, 2025.0, u)
        val later = u[0]
        nz.uncertainty(166.9, -45.5, 2030.0, u)
        assertTrue(later > 0.0 && u[0] > later, "$later then ${u[0]}")
        // the velocity alone after the earthquakes: 1 cm × √(years since the reference)
        assertEquals(0.01 * kotlin.math.sqrt(2030.0 - nz.uncertaintyEpoch), u[0], 1e-9)
    }

    @Test
    fun rejectsWhatIsNotAModel() {
        assertFailsWith<IllegalArgumentException> { DeformationModel.parse("""{"file_type": "something else"}""") { ByteArray(0) } }
        val text = bytes("addition.json").decodeToString()
        assertFailsWith<IllegalArgumentException> { DeformationModel.parse(text.replace("\"exponential\"", "\"logarithmic\"")) { bytes(it) } }
        assertFailsWith<IllegalArgumentException> { DeformationModel.parse(text.replace("\"bilinear\"", "\"bicubic\"")) { bytes(it) } }
        // offsets in degrees are not vectors
        val degrees = bytes("degree.json").decodeToString()
        assertFailsWith<IllegalArgumentException> { DeformationModel.parse(degrees.replace("\"bilinear\"", "\"geocentric_bilinear\"")) { bytes(it) } }
        assertFailsWith<IllegalArgumentException> { DeformationModel.parse(text) { name -> FILES[name.replace("const", "missing")]?.let { Base64.decode(it) } ?: throw IllegalArgumentException("No file $name") } }
        // uncertainties the format does not define
        assertFailsWith<IllegalArgumentException> { uncertaintyModel { it.replace("circular 95% confidence limit", "1 sigma") } }
        assertFailsWith<IllegalArgumentException> { uncertaintyModel { it.replace("\"uncertainty_type\": \"horizontal\"", "\"uncertainty_type\": \"4d\"") } }
        // a grid of another TYPE
        assertFailsWith<IllegalArgumentException> { DeformationModel.parse(text) { Base64.decode(GeoTiffGridTestFiles.C) } }
    }

    private companion object {
        val UNCERTAINTY_FILES = mapOf(
        "a.tif" to "SUkqAAgAAAAWAAABBAABAAAAAwAAAAEBBAABAAAAAwAAAAIBAwAFAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAABQAAAB" +
            "oBBQABAAAAIAEAABsBBQABAAAAKAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAAMAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAAFAAAAPAEAAEUBAwAFAAAAUAEAAFIBAwAEAAAAWgEAAFMBAwAFAAAAYgEAAA6DDAADAAAAbAEAAIKEDAAGAAAAhA" +
            "EAAK+HAwAQAAAAtAEAAICkAgB2AwAA1AEAAAAAAAAgACAAIAAgACAAAQAAAAEAAAABAAAAAQAAAHRpZmZmaWxlLnB5AFAFAAB1BQAAoAUAAMsF" +
            "AAD2BQAAJQArACsAKwArAAAAAAAAAAAAAwADAAMAAwADAAAAAAAAAOA/AAAAAAAA4D8AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAACRAAAAAAACAR0AAAAAAAAAAAAEAAQAAAAMAAAQAAAEAAgABBAAAAQACAAAIAAABAF8TPEdEQUxNZXRhZGF0YT4KICA8SXRlbSBuYW1l" +
            "PSJUWVBFIj5ERUZPUk1BVElPTl9NT0RFTDwvSXRlbT4KICA8SXRlbSBuYW1lPSJESVNQTEFDRU1FTlRfVFlQRSI+M0Q8L0l0ZW0+CiAgPEl0ZW" +
            "0gbmFtZT0iVU5DRVJUQUlOVFlfVFlQRSI+M0Q8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iMCIgcm9sZT0idW5pdHR5" +
            "cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjAiIHJvbGU9ImRlc2NyaXB0aW9uIj5lYXN0X29mZn" +
            "NldDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIxIiByb2xlPSJ1bml0dHlwZSI+bWV0cmU8L0l0ZW0+CiAgPEl0ZW0g" +
            "bmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMSIgcm9sZT0iZGVzY3JpcHRpb24iPm5vcnRoX29mZnNldDwvSXRlbT4KICA8SXRlbSBuYW1lPS" +
            "JVTklUVFlQRSIgc2FtcGxlPSIyIiByb2xlPSJ1bml0dHlwZSI+bWV0cmU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBs" +
            "ZT0iMiIgcm9sZT0iZGVzY3JpcHRpb24iPnZlcnRpY2FsX29mZnNldDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIzIi" +
            "Byb2xlPSJ1bml0dHlwZSI+bWV0cmU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMyIgcm9sZT0iZGVzY3JpcHRp" +
            "b24iPmhvcml6b250YWxfdW5jZXJ0YWludHk8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iNCIgcm9sZT0idW5pdHR5cG" +
            "UiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjQiIHJvbGU9ImRlc2NyaXB0aW9uIj52ZXJ0aWNhbF91" +
            "bmNlcnRhaW50eTwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAAAAAAAAHics2VgOMyABM4wMJjg459lYDBG5tsOsP5RMApGAfkAANo3DAF4nLNjYD" +
            "jEgAR8GBi2IPPPMDCYIPPPMjAYI/PtBlj/KBgFo4B8AADVwAwBeJyzZWA4zIAEfBgYtiDzzzAwmCDzzzIwGCPzbQdY/ygYBaOAfAAA1bcMAXic" +
            "s2FgOMKABJQbgriR+dcZXtsh87kYWguR+TYDrH8UjIJRQD4AAK2wDwF4nLNlYDjMgASUGRjuIvOvMzBoIvO5GBi+IfNtB1j/KBgFo4B8AADNzg" +
            "wB",
        "b.tif" to "SUkqAAgAAAAUAAABBAABAAAAAwAAAAEBBAABAAAAAwAAAAIBAwABAAAAIAAAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAQAAAB" +
            "oBBQABAAAA/gAAABsBBQABAAAABgEAACgBAwABAAAAAQAAADEBAgAMAAAADgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAAAEMBBAABAAAAEAAA" +
            "AEQBBAABAAAA0AIAAEUBBAABAAAAKwAAAFMBAwABAAAAAwAAAA6DDAADAAAAGgEAAIKEDAAGAAAAMgEAAK+HAwAQAAAAYgEAAICkAgBCAQAAgg" +
            "EAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAJEAAAAAAAIBHQAAAAAAAAAAAAQABAAAAAwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxM8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbW" +
            "U9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRJU1BMQUNFTUVOVF9UWVBFIj5OT05FPC9JdGVtPgogIDxJ" +
            "dGVtIG5hbWU9IlVOQ0VSVEFJTlRZX1RZUEUiPkhPUklaT05UQUw8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iMCIgcm" +
            "9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjAiIHJvbGU9ImRlc2NyaXB0aW9u" +
            "Ij5ob3Jpem9udGFsX3VuY2VydGFpbnR5PC9JdGVtPgo8L0dEQUxNZXRhZGF0YT4AAAAAAAAAAAAAAAAAeJyzYWA4woAEvjIwcCPzDzEw2CHz+x" +
            "kYCpH5NgOsfxSMglFAPgAA2RcMAQ==",
        "uncertainty.json" to "ewogImZpbGVfdHlwZSI6ICJkZWZvcm1hdGlvbl9tb2RlbF9tYXN0ZXJfZmlsZSIsCiAiZm9ybWF0X3ZlcnNpb24iOiAiMS4wIiwKICJuYW1lIj" +
            "ogIlRFU1QgdW5jZXJ0YWludHkiLAogInZlcnNpb24iOiAiMSIsCiAic291cmNlX2NycyI6ICJFUFNHOjQ5NTkiLAogInRhcmdldF9jcnMiOiAi" +
            "RVBTRzo3OTA3IiwKICJkZWZpbml0aW9uX2NycyI6ICJFUFNHOjQ5NTkiLAogInJlZmVyZW5jZV9lcG9jaCI6ICIyMDAwLTAxLTAxVDAwOjAwOj" +
            "AwWiIsCiAidW5jZXJ0YWludHlfcmVmZXJlbmNlX2Vwb2NoIjogIjIwMTItMDEtMDFUMDA6MDA6MDBaIiwKICJob3Jpem9udGFsX29mZnNldF91" +
            "bml0IjogIm1ldHJlIiwKICJ2ZXJ0aWNhbF9vZmZzZXRfdW5pdCI6ICJtZXRyZSIsCiAiaG9yaXpvbnRhbF91bmNlcnRhaW50eV90eXBlIjogIm" +
            "NpcmN1bGFyIDk1JSBjb25maWRlbmNlIGxpbWl0IiwKICJob3Jpem9udGFsX3VuY2VydGFpbnR5X3VuaXQiOiAibWV0cmUiLAogInZlcnRpY2Fs" +
            "X3VuY2VydGFpbnR5X3R5cGUiOiAiOTUlIGNvbmZpZGVuY2UgbGltaXQiLAogInZlcnRpY2FsX3VuY2VydGFpbnR5X3VuaXQiOiAibWV0cmUiLA" +
            "ogImhvcml6b250YWxfb2Zmc2V0X21ldGhvZCI6ICJhZGRpdGlvbiIsCiAiZXh0ZW50IjogewogICJ0eXBlIjogImJib3giLAogICJwYXJhbWV0" +
            "ZXJzIjogewogICAiYmJveCI6IFsKICAgIDkuMCwKICAgIDQ1LjAsCiAgICAxMi4wLAogICAgNDguMAogICBdCiAgfQogfSwKICJ0aW1lX2V4dG" +
            "VudCI6IHsKICAiZmlyc3QiOiAiMTkwMC0wMS0wMVQwMDowMDowMFoiLAogICJsYXN0IjogIjIwNTAtMDEtMDFUMDA6MDA6MDBaIgogfSwKICJj" +
            "b21wb25lbnRzIjogWwogIHsKICAgImRlc2NyaXB0aW9uIjogImEudGlmIiwKICAgImRpc3BsYWNlbWVudF90eXBlIjogIjNkIiwKICAgInVuY2" +
            "VydGFpbnR5X3R5cGUiOiAiM2QiLAogICAiZXh0ZW50IjogewogICAgInR5cGUiOiAiYmJveCIsCiAgICAicGFyYW1ldGVycyI6IHsKICAgICAi" +
            "YmJveCI6IFsKICAgICAgMTAuMCwKICAgICAgNDYuMCwKICAgICAgMTEuMCwKICAgICAgNDcuMAogICAgIF0KICAgIH0KICAgfSwKICAgInNwYX" +
            "RpYWxfbW9kZWwiOiB7CiAgICAidHlwZSI6ICJHZW9USUZGIiwKICAgICJpbnRlcnBvbGF0aW9uX21ldGhvZCI6ICJiaWxpbmVhciIsCiAgICAi" +
            "ZmlsZW5hbWUiOiAiYS50aWYiCiAgIH0sCiAgICJ0aW1lX2Z1bmN0aW9uIjogewogICAgInR5cGUiOiAidmVsb2NpdHkiLAogICAgInBhcmFtZX" +
            "RlcnMiOiB7CiAgICAgInJlZmVyZW5jZV9lcG9jaCI6ICIyMDAwLTAxLTAxVDAwOjAwOjAwWiIKICAgIH0KICAgfQogIH0sCiAgewogICAiZGVz" +
            "Y3JpcHRpb24iOiAiYi50aWYiLAogICAiZGlzcGxhY2VtZW50X3R5cGUiOiAibm9uZSIsCiAgICJ1bmNlcnRhaW50eV90eXBlIjogImhvcml6b2" +
            "50YWwiLAogICAiZXh0ZW50IjogewogICAgInR5cGUiOiAiYmJveCIsCiAgICAicGFyYW1ldGVycyI6IHsKICAgICAiYmJveCI6IFsKICAgICAg" +
            "MTAuMCwKICAgICAgNDYuMCwKICAgICAgMTEuMCwKICAgICAgNDcuMAogICAgIF0KICAgIH0KICAgfSwKICAgInNwYXRpYWxfbW9kZWwiOiB7Ci" +
            "AgICAidHlwZSI6ICJHZW9USUZGIiwKICAgICJpbnRlcnBvbGF0aW9uX21ldGhvZCI6ICJiaWxpbmVhciIsCiAgICAiZmlsZW5hbWUiOiAiYi50" +
            "aWYiCiAgIH0sCiAgICJ0aW1lX2Z1bmN0aW9uIjogewogICAgInR5cGUiOiAic3RlcCIsCiAgICAicGFyYW1ldGVycyI6IHsKICAgICAic3RlcF" +
            "9lcG9jaCI6ICIyMDEwLTAxLTAxVDAwOjAwOjAwWiIKICAgIH0KICAgfSwKICAgInZlcnRpY2FsX3VuY2VydGFpbnR5IjogMC4wMgogIH0sCiAg" +
            "ewogICAiZGVzY3JpcHRpb24iOiAiYS50aWYiLAogICAiZGlzcGxhY2VtZW50X3R5cGUiOiAiM2QiLAogICAidW5jZXJ0YWludHlfdHlwZSI6IC" +
            "IzZCIsCiAgICJleHRlbnQiOiB7CiAgICAidHlwZSI6ICJiYm94IiwKICAgICJwYXJhbWV0ZXJzIjogewogICAgICJiYm94IjogWwogICAgICAx" +
            "MC4wLAogICAgICA0Ni4wLAogICAgICAxMS4wLAogICAgICA0Ny4wCiAgICAgXQogICAgfQogICB9LAogICAic3BhdGlhbF9tb2RlbCI6IHsKIC" +
            "AgICJ0eXBlIjogIkdlb1RJRkYiLAogICAgImludGVycG9sYXRpb25fbWV0aG9kIjogImJpbGluZWFyIiwKICAgICJmaWxlbmFtZSI6ICJhLnRp" +
            "ZiIKICAgfSwKICAgInRpbWVfZnVuY3Rpb24iOiB7CiAgICAidHlwZSI6ICJyZXZlcnNlX3N0ZXAiLAogICAgInBhcmFtZXRlcnMiOiB7CiAgIC" +
            "AgInN0ZXBfZXBvY2giOiAiMjAxNS0wMS0wMVQwMDowMDowMFoiCiAgICB9CiAgIH0KICB9CiBdCn0=",
        )

        val GEOCENTRIC_FILES = mapOf(
        "mid_3d.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwADAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAwAAAB" +
            "oBBQABAAAAHAEAABsBBQABAAAAJAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAALAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAADAAAAOAEAAEUBAwADAAAARAEAAFIBAwACAAAAAAAAAFMBAwADAAAASgEAAA6DDAADAAAAUAEAAIKEDAAGAAAAaA" +
            "EAAK+HAwAQAAAAmAEAAICkAgD1AQAAuAEAAAAAAAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAsAMAAFkEAAABBQAAqQCoAKcA" +
            "AwADAAMAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJEAAAAAAAIBHQAAAAAAAAAAAAQABAA" +
            "AAAwAABAAAAQACAAEEAAABAAIAAAgAAAEA5hA8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbWU9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9J" +
            "dGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPS" +
            "JERVNDUklQVElPTiIgc2FtcGxlPSIwIiByb2xlPSJkZXNjcmlwdGlvbiI+ZWFzdF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZ" +
            "UEUiIHNhbXBsZT0iMSIgcm9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjEiIH" +
            "JvbGU9ImRlc2NyaXB0aW9uIj5ub3J0aF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iMiIgcm9sZT0idW5p" +
            "dHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjIiIHJvbGU9ImRlc2NyaXB0aW9uIj52ZXJ0aW" +
            "NhbF9vZmZzZXQ8L0l0ZW0+CjwvR0RBTE1ldGFkYXRhPgAAAAB4nLNlYGBgOMwABz42zGe3fULwzwie2F5ojOCfFTCzMm5A8G0ZGBj+H0Hw+V1Z" +
            "D3bEIfgx7/uEzrkj+Jpvc9QFkPg2jAz//x9F8BcXs817mojgX2fu68uej+BzZeTq7LJG8K0ZGRgaXJD083M7q91C0v9H1vLFeyT9k24Kqgcj+H" +
            "vqGesZkfQr71F/+gjJv9c/hYrsEEPS78mxnecRwygYBcMCAABbizABeJyzZQCCwwxwMJnp+vb37xB86eNfCwvdEXw/s1UmxtkIvi0Dw3+GIwh+" +
            "BtvBOffDEPyj/UKej/IR/O+56h9T5ZH1/2f4fxTB12bdbDfXCcEP7ePYqGaH4Afn8s7+PxPBt2FgqGd0QfBvc+eE5b1C8E/K6puLzkfw429edu" +
            "Fdgqy/npEBSb+j+LZpSlYI/gXLtXay7xF8/Y0G3rO5GEbBKBgWAAAeATABeJyzZQCCwwxwsODB9g/mixB8+S6pwlVKCP4XEWvjUFME35bhPwMj" +
            "kv7GQxvv+91H8NOrjjx6PgnBX3TqUlrzTVT9DEcQfNeDufumWSL4cULiR9ezIvgL1VXP+P5C0v+/lqkRST97d03VpGcI/lvhFc4eZxH8v95h/B" +
            "eaEXyb/40M/10R/ClL7NWkPBH8X/9Y5ZkeIfibA/UYP95hGAWjYFgAAG+COAE=",
        "mid_addition.json" to "eyJmaWxlX3R5cGUiOiAiZGVmb3JtYXRpb25fbW9kZWxfbWFzdGVyX2ZpbGUiLCAiZm9ybWF0X3ZlcnNpb24iOiAiMS4wIiwgIm5hbWUiOiAiVE" +
            "VTVCBtaWQgYWRkaXRpb24iLCAic291cmNlX2NycyI6ICJFUFNHOjQzMjYiLCAidGFyZ2V0X2NycyI6ICJFUFNHOjQzMjYiLCAiZGVmaW5pdGlv" +
            "bl9jcnMiOiAiRVBTRzo0MzI2IiwgImhvcml6b250YWxfb2Zmc2V0X3VuaXQiOiAibWV0cmUiLCAidmVydGljYWxfb2Zmc2V0X3VuaXQiOiAibW" +
            "V0cmUiLCAiaG9yaXpvbnRhbF9vZmZzZXRfbWV0aG9kIjogImFkZGl0aW9uIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBhcmFtZXRl" +
            "cnMiOiB7ImJib3giOiBbMTAuMCwgNDUuMCwgMTIuMCwgNDcuMF19fSwgInRpbWVfZXh0ZW50IjogeyJmaXJzdCI6ICIxOTAwLTAxLTAxVDAwOj" +
            "AwOjAwWiIsICJsYXN0IjogIjIwNTAtMDEtMDFUMDA6MDA6MDBaIn0sICJjb21wb25lbnRzIjogW3siZGlzcGxhY2VtZW50X3R5cGUiOiAiM2Qi" +
            "LCAidW5jZXJ0YWludHlfdHlwZSI6ICJub25lIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBhcmFtZXRlcnMiOiB7ImJib3giOiBbMT" +
            "AuMCwgNDUuMCwgMTIuMCwgNDcuMF19fSwgInNwYXRpYWxfbW9kZWwiOiB7InR5cGUiOiAiR2VvVElGRiIsICJpbnRlcnBvbGF0aW9uX21ldGhv" +
            "ZCI6ICJnZW9jZW50cmljX2JpbGluZWFyIiwgImZpbGVuYW1lIjogIm1pZF8zZC50aWYifSwgInRpbWVfZnVuY3Rpb24iOiB7InR5cGUiOiAiY2" +
            "9uc3RhbnQiLCAicGFyYW1ldGVycyI6IHt9fX0sIHsiZGlzcGxhY2VtZW50X3R5cGUiOiAiaG9yaXpvbnRhbCIsICJ1bmNlcnRhaW50eV90eXBl" +
            "IjogIm5vbmUiLCAiZXh0ZW50IjogeyJ0eXBlIjogImJib3giLCAicGFyYW1ldGVycyI6IHsiYmJveCI6IFsxMC4wLCA0NS4wLCAxMi4wLCA0Ny" +
            "4wXX19LCAic3BhdGlhbF9tb2RlbCI6IHsidHlwZSI6ICJHZW9USUZGIiwgImludGVycG9sYXRpb25fbWV0aG9kIjogImdlb2NlbnRyaWNfYmls" +
            "aW5lYXIiLCAiZmlsZW5hbWUiOiAibWlkX2h6LnRpZiJ9LCAidGltZV9mdW5jdGlvbiI6IHsidHlwZSI6ICJ2ZWxvY2l0eSIsICJwYXJhbWV0ZX" +
            "JzIjogeyJyZWZlcmVuY2VfZXBvY2giOiAiMjAwMC0wMS0wMVQwMDowMDowMFoifX19LCB7ImRpc3BsYWNlbWVudF90eXBlIjogImhvcml6b250" +
            "YWwiLCAidW5jZXJ0YWludHlfdHlwZSI6ICJub25lIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBhcmFtZXRlcnMiOiB7ImJib3giOi" +
            "BbMTAuMCwgNDUuMCwgMTIuMCwgNDcuMF19fSwgInNwYXRpYWxfbW9kZWwiOiB7InR5cGUiOiAiR2VvVElGRiIsICJpbnRlcnBvbGF0aW9uX21l" +
            "dGhvZCI6ICJiaWxpbmVhciIsICJmaWxlbmFtZSI6ICJtaWRfaHoudGlmIn0sICJ0aW1lX2Z1bmN0aW9uIjogeyJ0eXBlIjogInN0ZXAiLCAicG" +
            "FyYW1ldGVycyI6IHsic3RlcF9lcG9jaCI6ICIyMDEwLTAxLTAxVDAwOjAwOjAwWiJ9fX1dfQ==",
        "mid_geocentric.json" to "eyJmaWxlX3R5cGUiOiAiZGVmb3JtYXRpb25fbW9kZWxfbWFzdGVyX2ZpbGUiLCAiZm9ybWF0X3ZlcnNpb24iOiAiMS4wIiwgIm5hbWUiOiAiVE" +
            "VTVCBtaWQgZ2VvY2VudHJpYyIsICJzb3VyY2VfY3JzIjogIkVQU0c6NDMyNiIsICJ0YXJnZXRfY3JzIjogIkVQU0c6NDMyNiIsICJkZWZpbml0" +
            "aW9uX2NycyI6ICJFUFNHOjQzMjYiLCAiaG9yaXpvbnRhbF9vZmZzZXRfdW5pdCI6ICJtZXRyZSIsICJ2ZXJ0aWNhbF9vZmZzZXRfdW5pdCI6IC" +
            "JtZXRyZSIsICJob3Jpem9udGFsX29mZnNldF9tZXRob2QiOiAiZ2VvY2VudHJpYyIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJh" +
            "bWV0ZXJzIjogeyJiYm94IjogWzEwLjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJ0aW1lX2V4dGVudCI6IHsiZmlyc3QiOiAiMTkwMC0wMS0wMV" +
            "QwMDowMDowMFoiLCAibGFzdCI6ICIyMDUwLTAxLTAxVDAwOjAwOjAwWiJ9LCAiY29tcG9uZW50cyI6IFt7ImRpc3BsYWNlbWVudF90eXBlIjog" +
            "IjNkIiwgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0ZXJzIjogeyJiYm94Ij" +
            "ogWzEwLjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW50ZXJwb2xhdGlvbl9t" +
            "ZXRob2QiOiAiZ2VvY2VudHJpY19iaWxpbmVhciIsICJmaWxlbmFtZSI6ICJtaWRfM2QudGlmIn0sICJ0aW1lX2Z1bmN0aW9uIjogeyJ0eXBlIj" +
            "ogImNvbnN0YW50IiwgInBhcmFtZXRlcnMiOiB7fX19LCB7ImRpc3BsYWNlbWVudF90eXBlIjogImhvcml6b250YWwiLCAidW5jZXJ0YWludHlf" +
            "dHlwZSI6ICJub25lIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBhcmFtZXRlcnMiOiB7ImJib3giOiBbMTAuMCwgNDUuMCwgMTIuMC" +
            "wgNDcuMF19fSwgInNwYXRpYWxfbW9kZWwiOiB7InR5cGUiOiAiR2VvVElGRiIsICJpbnRlcnBvbGF0aW9uX21ldGhvZCI6ICJnZW9jZW50cmlj" +
            "X2JpbGluZWFyIiwgImZpbGVuYW1lIjogIm1pZF9oei50aWYifSwgInRpbWVfZnVuY3Rpb24iOiB7InR5cGUiOiAidmVsb2NpdHkiLCAicGFyYW" +
            "1ldGVycyI6IHsicmVmZXJlbmNlX2Vwb2NoIjogIjIwMDAtMDEtMDFUMDA6MDA6MDBaIn19fSwgeyJkaXNwbGFjZW1lbnRfdHlwZSI6ICJob3Jp" +
            "em9udGFsIiwgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0ZXJzIjogeyJiYm" +
            "94IjogWzEwLjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW50ZXJwb2xhdGlv" +
            "bl9tZXRob2QiOiAiYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAibWlkX2h6LnRpZiJ9LCAidGltZV9mdW5jdGlvbiI6IHsidHlwZSI6ICJzdGVwIi" +
            "wgInBhcmFtZXRlcnMiOiB7InN0ZXBfZXBvY2giOiAiMjAxMC0wMS0wMVQwMDowMDowMFoifX19XX0=",
        "mid_hz.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwACAAAAIAAgAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAgAAAB" +
            "oBBQABAAAAFgEAABsBBQABAAAAHgEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAAJgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAACAAAAMgEAAEUBAwACAAAAowCmAFIBAwABAAAAAAAAAFMBAwACAAAAAwADAA6DDAADAAAAOgEAAIKEDAAGAAAAUg" +
            "EAAK+HAwAQAAAAggEAAICkAgBlAQAAogEAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAEAMAALMDAAAAAAAAAADgPwAAAAAAAOA/" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAkQAAAAAAAgEdAAAAAAAAAAAABAAEAAAADAAAEAAABAAIAAQQAAAEAAgAACA" +
            "AAAQDmEDxHREFMTWV0YWRhdGE+CiAgPEl0ZW0gbmFtZT0iVFlQRSI+REVGT1JNQVRJT05fTU9ERUw8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5J" +
            "VFRZUEUiIHNhbXBsZT0iMCIgcm9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9Ij" +
            "AiIHJvbGU9ImRlc2NyaXB0aW9uIj5lYXN0X29mZnNldDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIxIiByb2xlPSJ1" +
            "bml0dHlwZSI+bWV0cmU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMSIgcm9sZT0iZGVzY3JpcHRpb24iPm5vcn" +
            "RoX29mZnNldDwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAAAAAAAAAAAAHics2Vk+M9wmAEOztgwn91WhMQXPLG90BjBPytgZmXcgODbgggk/f2u" +
            "rAc77iH4Me/7hM65I/iab3PUBZD4IP3/jyD4ysVs854+RPCvM/f1Zc9H8LkycnV2WSP4NowM/xtckPTzczurRSHp/yNr+eI9kv5JNwXVgxH8PQ" +
            "0MDYzOCP7iPepPH21G0v8pVGSHGJJ+T47tPI8YRsEoGBYAAMpEMQF4nLNj+M/AcJgBDoSZrm9/n4fgSx//WljojuD7ma0yMc5G8G1BBJL+F2wH" +
            "59y/huAf7RfyfJSP4H/PVf+YKo+i/z/DEQR/Netmu7mHEPzQPo6NanYIfnAu7+z/M5H1/29gcEHwo7lzwvKyEPyTsvrmovMR/Pibl114lyD4Ng" +
            "z1TAzOCP5B8W3TlHYh+Bcs19rJvkfw9TcaeM/mYhgFo2BYAAANuTEB",
        "polar_3d.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwADAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAwAAAB" +
            "oBBQABAAAAHAEAABsBBQABAAAAJAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAALAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAADAAAAOAEAAEUBAwADAAAARAEAAFIBAwACAAAAAAAAAFMBAwADAAAASgEAAA6DDAADAAAAUAEAAIKEDAAGAAAAaA" +
            "EAAK+HAwAQAAAAmAEAAICkAgD1AQAAuAEAAAAAAAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAsAMAAFkEAAABBQAAqQCoAKcA" +
            "AwADAAMAAAAAAAAALkAAAAAAAADwPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAEBVwAAAAAAAAAAAAQABAA" +
            "AAAwAABAAAAQACAAEEAAABAAIAAAgAAAEA5hA8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbWU9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9J" +
            "dGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPS" +
            "JERVNDUklQVElPTiIgc2FtcGxlPSIwIiByb2xlPSJkZXNjcmlwdGlvbiI+ZWFzdF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZ" +
            "UEUiIHNhbXBsZT0iMSIgcm9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjEiIH" +
            "JvbGU9ImRlc2NyaXB0aW9uIj5ub3J0aF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iMiIgcm9sZT0idW5p" +
            "dHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjIiIHJvbGU9ImRlc2NyaXB0aW9uIj52ZXJ0aW" +
            "NhbF9vZmZzZXQ8L0l0ZW0+CjwvR0RBTE1ldGFkYXRhPgAAAAB4nLNlYGBgOMwABz42zGe3fULwzwie2F5ojOCfFTCzMm5A8G0ZGBj+H0Hw+V1Z" +
            "D3bEIfgx7/uEzrkj+Jpvc9QFkPg2jAz//x9F8BcXs817mojgX2fu68uej+BzZeTq7LJG8K0ZGRgaXJD083M7q91C0v9H1vLFeyT9k24Kqgcj+H" +
            "vqGesZkfQr71F/+gjJv9c/hYrsEEPS78mxnecRwygYBcMCAABbizABeJyzZQCCwwxwMJnp+vb37xB86eNfCwvdEXw/s1UmxtkIvi0Dw3+GIwh+" +
            "BtvBOffDEPyj/UKej/IR/O+56h9T5ZH1/2f4fxTB12bdbDfXCcEP7ePYqGaH4Afn8s7+PxPBt2FgqGd0QfBvc+eE5b1C8E/K6puLzkfw429edu" +
            "Fdgqy/npEBSb+j+LZpSlYI/gXLtXay7xF8/Y0G3rO5GEbBKBgWAAAeATABeJyzZQCCwwxwsODB9g/mixB8+S6pwlVKCP4XEWvjUFME35bhPwMj" +
            "kv7GQxvv+91H8NOrjjx6PgnBX3TqUlrzTVT9DEcQfNeDufumWSL4cULiR9ezIvgL1VXP+P5C0v+/lqkRST97d03VpGcI/lvhFc4eZxH8v95h/B" +
            "eaEXyb/40M/10R/ClL7NWkPBH8X/9Y5ZkeIfibA/UYP95hGAWjYFgAAG+COAE=",
        "polar_addition.json" to "eyJmaWxlX3R5cGUiOiAiZGVmb3JtYXRpb25fbW9kZWxfbWFzdGVyX2ZpbGUiLCAiZm9ybWF0X3ZlcnNpb24iOiAiMS4wIiwgIm5hbWUiOiAiVE" +
            "VTVCBwb2xhciBhZGRpdGlvbiIsICJzb3VyY2VfY3JzIjogIkVQU0c6NDMyNiIsICJ0YXJnZXRfY3JzIjogIkVQU0c6NDMyNiIsICJkZWZpbml0" +
            "aW9uX2NycyI6ICJFUFNHOjQzMjYiLCAiaG9yaXpvbnRhbF9vZmZzZXRfdW5pdCI6ICJtZXRyZSIsICJ2ZXJ0aWNhbF9vZmZzZXRfdW5pdCI6IC" +
            "JtZXRyZSIsICJob3Jpem9udGFsX29mZnNldF9tZXRob2QiOiAiYWRkaXRpb24iLCAiZXh0ZW50IjogeyJ0eXBlIjogImJib3giLCAicGFyYW1l" +
            "dGVycyI6IHsiYmJveCI6IFswLjAsIC04OS4wLCA2MC4wLCAtODUuMF19fSwgInRpbWVfZXh0ZW50IjogeyJmaXJzdCI6ICIxOTAwLTAxLTAxVD" +
            "AwOjAwOjAwWiIsICJsYXN0IjogIjIwNTAtMDEtMDFUMDA6MDA6MDBaIn0sICJjb21wb25lbnRzIjogW3siZGlzcGxhY2VtZW50X3R5cGUiOiAi" +
            "M2QiLCAidW5jZXJ0YWludHlfdHlwZSI6ICJub25lIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBhcmFtZXRlcnMiOiB7ImJib3giOi" +
            "BbMC4wLCAtODkuMCwgNjAuMCwgLTg1LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW50ZXJwb2xhdGlvbl9t" +
            "ZXRob2QiOiAiZ2VvY2VudHJpY19iaWxpbmVhciIsICJmaWxlbmFtZSI6ICJwb2xhcl8zZC50aWYifSwgInRpbWVfZnVuY3Rpb24iOiB7InR5cG" +
            "UiOiAiY29uc3RhbnQiLCAicGFyYW1ldGVycyI6IHt9fX0sIHsiZGlzcGxhY2VtZW50X3R5cGUiOiAiaG9yaXpvbnRhbCIsICJ1bmNlcnRhaW50" +
            "eV90eXBlIjogIm5vbmUiLCAiZXh0ZW50IjogeyJ0eXBlIjogImJib3giLCAicGFyYW1ldGVycyI6IHsiYmJveCI6IFswLjAsIC04OS4wLCA2MC" +
            "4wLCAtODUuMF19fSwgInNwYXRpYWxfbW9kZWwiOiB7InR5cGUiOiAiR2VvVElGRiIsICJpbnRlcnBvbGF0aW9uX21ldGhvZCI6ICJnZW9jZW50" +
            "cmljX2JpbGluZWFyIiwgImZpbGVuYW1lIjogInBvbGFyX2h6LnRpZiJ9LCAidGltZV9mdW5jdGlvbiI6IHsidHlwZSI6ICJ2ZWxvY2l0eSIsIC" +
            "JwYXJhbWV0ZXJzIjogeyJyZWZlcmVuY2VfZXBvY2giOiAiMjAwMC0wMS0wMVQwMDowMDowMFoifX19LCB7ImRpc3BsYWNlbWVudF90eXBlIjog" +
            "Imhvcml6b250YWwiLCAidW5jZXJ0YWludHlfdHlwZSI6ICJub25lIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBhcmFtZXRlcnMiOi" +
            "B7ImJib3giOiBbMC4wLCAtODkuMCwgNjAuMCwgLTg1LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW50ZXJw" +
            "b2xhdGlvbl9tZXRob2QiOiAiYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAicG9sYXJfaHoudGlmIn0sICJ0aW1lX2Z1bmN0aW9uIjogeyJ0eXBlIj" +
            "ogInN0ZXAiLCAicGFyYW1ldGVycyI6IHsic3RlcF9lcG9jaCI6ICIyMDEwLTAxLTAxVDAwOjAwOjAwWiJ9fX1dfQ==",
        "polar_geocentric.json" to "eyJmaWxlX3R5cGUiOiAiZGVmb3JtYXRpb25fbW9kZWxfbWFzdGVyX2ZpbGUiLCAiZm9ybWF0X3ZlcnNpb24iOiAiMS4wIiwgIm5hbWUiOiAiVE" +
            "VTVCBwb2xhciBnZW9jZW50cmljIiwgInNvdXJjZV9jcnMiOiAiRVBTRzo0MzI2IiwgInRhcmdldF9jcnMiOiAiRVBTRzo0MzI2IiwgImRlZmlu" +
            "aXRpb25fY3JzIjogIkVQU0c6NDMyNiIsICJob3Jpem9udGFsX29mZnNldF91bml0IjogIm1ldHJlIiwgInZlcnRpY2FsX29mZnNldF91bml0Ij" +
            "ogIm1ldHJlIiwgImhvcml6b250YWxfb2Zmc2V0X21ldGhvZCI6ICJnZW9jZW50cmljIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBh" +
            "cmFtZXRlcnMiOiB7ImJib3giOiBbMC4wLCAtODkuMCwgNjAuMCwgLTg1LjBdfX0sICJ0aW1lX2V4dGVudCI6IHsiZmlyc3QiOiAiMTkwMC0wMS" +
            "0wMVQwMDowMDowMFoiLCAibGFzdCI6ICIyMDUwLTAxLTAxVDAwOjAwOjAwWiJ9LCAiY29tcG9uZW50cyI6IFt7ImRpc3BsYWNlbWVudF90eXBl" +
            "IjogIjNkIiwgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0ZXJzIjogeyJiYm" +
            "94IjogWzAuMCwgLTg5LjAsIDYwLjAsIC04NS4wXX19LCAic3BhdGlhbF9tb2RlbCI6IHsidHlwZSI6ICJHZW9USUZGIiwgImludGVycG9sYXRp" +
            "b25fbWV0aG9kIjogImdlb2NlbnRyaWNfYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAicG9sYXJfM2QudGlmIn0sICJ0aW1lX2Z1bmN0aW9uIjogey" +
            "J0eXBlIjogImNvbnN0YW50IiwgInBhcmFtZXRlcnMiOiB7fX19LCB7ImRpc3BsYWNlbWVudF90eXBlIjogImhvcml6b250YWwiLCAidW5jZXJ0" +
            "YWludHlfdHlwZSI6ICJub25lIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBhcmFtZXRlcnMiOiB7ImJib3giOiBbMC4wLCAtODkuMC" +
            "wgNjAuMCwgLTg1LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW50ZXJwb2xhdGlvbl9tZXRob2QiOiAiZ2Vv" +
            "Y2VudHJpY19iaWxpbmVhciIsICJmaWxlbmFtZSI6ICJwb2xhcl9oei50aWYifSwgInRpbWVfZnVuY3Rpb24iOiB7InR5cGUiOiAidmVsb2NpdH" +
            "kiLCAicGFyYW1ldGVycyI6IHsicmVmZXJlbmNlX2Vwb2NoIjogIjIwMDAtMDEtMDFUMDA6MDA6MDBaIn19fSwgeyJkaXNwbGFjZW1lbnRfdHlw" +
            "ZSI6ICJob3Jpem9udGFsIiwgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0ZX" +
            "JzIjogeyJiYm94IjogWzAuMCwgLTg5LjAsIDYwLjAsIC04NS4wXX19LCAic3BhdGlhbF9tb2RlbCI6IHsidHlwZSI6ICJHZW9USUZGIiwgImlu" +
            "dGVycG9sYXRpb25fbWV0aG9kIjogImJpbGluZWFyIiwgImZpbGVuYW1lIjogInBvbGFyX2h6LnRpZiJ9LCAidGltZV9mdW5jdGlvbiI6IHsidH" +
            "lwZSI6ICJzdGVwIiwgInBhcmFtZXRlcnMiOiB7InN0ZXBfZXBvY2giOiAiMjAxMC0wMS0wMVQwMDowMDowMFoifX19XX0=",
        "polar_hz.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwACAAAAIAAgAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAgAAAB" +
            "oBBQABAAAAFgEAABsBBQABAAAAHgEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAAJgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAACAAAAMgEAAEUBAwACAAAAowCmAFIBAwABAAAAAAAAAFMBAwACAAAAAwADAA6DDAADAAAAOgEAAIKEDAAGAAAAUg" +
            "EAAK+HAwAQAAAAggEAAICkAgBlAQAAogEAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAEAMAALMDAAAAAAAAAAAuQAAAAAAAAPA/" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAQFXAAAAAAAAAAAABAAEAAAADAAAEAAABAAIAAQQAAAEAAgAACA" +
            "AAAQDmEDxHREFMTWV0YWRhdGE+CiAgPEl0ZW0gbmFtZT0iVFlQRSI+REVGT1JNQVRJT05fTU9ERUw8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5J" +
            "VFRZUEUiIHNhbXBsZT0iMCIgcm9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9Ij" +
            "AiIHJvbGU9ImRlc2NyaXB0aW9uIj5lYXN0X29mZnNldDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIxIiByb2xlPSJ1" +
            "bml0dHlwZSI+bWV0cmU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMSIgcm9sZT0iZGVzY3JpcHRpb24iPm5vcn" +
            "RoX29mZnNldDwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAAAAAAAAAAAAHics2Vk+M9wmAEOztgwn91WhMQXPLG90BjBPytgZmXcgODbgggk/f2u" +
            "rAc77iH4Me/7hM65I/iab3PUBZD4IP3/jyD4ysVs854+RPCvM/f1Zc9H8LkycnV2WSP4NowM/xtckPTzczurRSHp/yNr+eI9kv5JNwXVgxH8PQ" +
            "0MDYzOCP7iPepPH21G0v8pVGSHGJJ+T47tPI8YRsEoGBYAAMpEMQF4nLNj+M/AcJgBDoSZrm9/n4fgSx//WljojuD7ma0yMc5G8G1BBJL+F2wH" +
            "59y/huAf7RfyfJSP4H/PVf+YKo+i/z/DEQR/Netmu7mHEPzQPo6NanYIfnAu7+z/M5H1/29gcEHwo7lzwvKyEPyTsvrmovMR/Pibl114lyD4Ng" +
            "z1TAzOCP5B8W3TlHYh+Bcs19rJvkfw9TcaeM/mYhgFo2BYAAANuTEB",
        )

        val FILES = mapOf(
        "addition.json" to "eyJmaWxlX3R5cGUiOiAiZGVmb3JtYXRpb25fbW9kZWxfbWFzdGVyX2ZpbGUiLCAiZm9ybWF0X3ZlcnNpb24iOiAiMS4wIiwgIm5hbWUiOiAiVE" +
            "VTVCBhZGRpdGlvbiBtZXRyZSIsICJ2ZXJzaW9uIjogIjEiLCAic291cmNlX2NycyI6ICJFUFNHOjQ5NTkiLCAidGFyZ2V0X2NycyI6ICJFUFNH" +
            "Ojc5MDciLCAiZGVmaW5pdGlvbl9jcnMiOiAiRVBTRzo0OTU5IiwgInJlZmVyZW5jZV9lcG9jaCI6ICIyMDAwLTAxLTAxVDAwOjAwOjAwWiIsIC" +
            "Job3Jpem9udGFsX29mZnNldF91bml0IjogIm1ldHJlIiwgInZlcnRpY2FsX29mZnNldF91bml0IjogIm1ldHJlIiwgImhvcml6b250YWxfb2Zm" +
            "c2V0X21ldGhvZCI6ICJhZGRpdGlvbiIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0ZXJzIjogeyJiYm94IjogWzEwLjAsID" +
            "Q1LjAsIDEyLjAsIDQ3LjBdfX0sICJ0aW1lX2V4dGVudCI6IHsiZmlyc3QiOiAiMTkwMC0wMS0wMVQwMDowMDowMFoiLCAibGFzdCI6ICIyMDUw" +
            "LTAxLTAxVDAwOjAwOjAwWiJ9LCAiY29tcG9uZW50cyI6IFt7ImRlc2NyaXB0aW9uIjogImNvbnN0M2QudGlmIiwgImRpc3BsYWNlbWVudF90eX" +
            "BlIjogIjNkIiwgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0ZXJzIjogeyJi" +
            "Ym94IjogWzEwLjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW50ZXJwb2xhdG" +
            "lvbl9tZXRob2QiOiAiYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAiY29uc3QzZC50aWYifSwgInRpbWVfZnVuY3Rpb24iOiB7InR5cGUiOiAiY29u" +
            "c3RhbnQiLCAicGFyYW1ldGVycyI6IHt9fX0sIHsiZGVzY3JpcHRpb24iOiAiZXhwM2QudGlmIiwgImRpc3BsYWNlbWVudF90eXBlIjogIjNkIi" +
            "wgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0ZXJzIjogeyJiYm94IjogWzEw" +
            "LjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW50ZXJwb2xhdGlvbl9tZXRob2" +
            "QiOiAiYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAiZXhwM2QudGlmIn0sICJ0aW1lX2Z1bmN0aW9uIjogeyJ0eXBlIjogImV4cG9uZW50aWFsIiwg" +
            "InBhcmFtZXRlcnMiOiB7InJlZmVyZW5jZV9lcG9jaCI6ICIyMDEwLTA2LTE1VDEyOjAwOjAwWiIsICJlbmRfZXBvY2giOiAiMjAzMC0wMS0wMV" +
            "QwMDowMDowMFoiLCAicmVsYXhhdGlvbl9jb25zdGFudCI6IDIuNSwgImJlZm9yZV9zY2FsZV9mYWN0b3IiOiAwLjAsICJpbml0aWFsX3NjYWxl" +
            "X2ZhY3RvciI6IDAuNCwgImZpbmFsX3NjYWxlX2ZhY3RvciI6IDEuNX19fSwgeyJkZXNjcmlwdGlvbiI6ICJzdGVwaHoudGlmIiwgImRpc3BsYW" +
            "NlbWVudF90eXBlIjogImhvcml6b250YWwiLCAidW5jZXJ0YWludHlfdHlwZSI6ICJub25lIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94Iiwg" +
            "InBhcmFtZXRlcnMiOiB7ImJib3giOiBbMTAuMCwgNDUuMCwgMTIuMCwgNDcuMF19fSwgInNwYXRpYWxfbW9kZWwiOiB7InR5cGUiOiAiR2VvVE" +
            "lGRiIsICJpbnRlcnBvbGF0aW9uX21ldGhvZCI6ICJiaWxpbmVhciIsICJmaWxlbmFtZSI6ICJzdGVwaHoudGlmIn0sICJ0aW1lX2Z1bmN0aW9u" +
            "IjogeyJ0eXBlIjogInN0ZXAiLCAicGFyYW1ldGVycyI6IHsic3RlcF9lcG9jaCI6ICIyMDE2LTExLTEzVDExOjAyOjU2WiJ9fX0sIHsiZGVzY3" +
            "JpcHRpb24iOiAicGllY2UzZC50aWYiLCAiZGlzcGxhY2VtZW50X3R5cGUiOiAiM2QiLCAidW5jZXJ0YWludHlfdHlwZSI6ICJub25lIiwgImV4" +
            "dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBhcmFtZXRlcnMiOiB7ImJib3giOiBbMTAuMCwgNDUuMCwgMTIuMCwgNDcuMF19fSwgInNwYXRpYW" +
            "xfbW9kZWwiOiB7InR5cGUiOiAiR2VvVElGRiIsICJpbnRlcnBvbGF0aW9uX21ldGhvZCI6ICJiaWxpbmVhciIsICJmaWxlbmFtZSI6ICJwaWVj" +
            "ZTNkLnRpZiJ9LCAidGltZV9mdW5jdGlvbiI6IHsidHlwZSI6ICJwaWVjZXdpc2UiLCAicGFyYW1ldGVycyI6IHsiYmVmb3JlX2ZpcnN0IjogIm" +
            "xpbmVhciIsICJhZnRlcl9sYXN0IjogImxpbmVhciIsICJtb2RlbCI6IFt7ImVwb2NoIjogIjIwMDUtMDEtMDFUMDA6MDA6MDBaIiwgInNjYWxl" +
            "X2ZhY3RvciI6IDAuNX0sIHsiZXBvY2giOiAiMjAwOC0wMy0wMVQwMDowMDowMFoiLCAic2NhbGVfZmFjdG9yIjogMS4wfSwgeyJlcG9jaCI6IC" +
            "IyMDA4LTAzLTAxVDAwOjAwOjAwWiIsICJzY2FsZV9mYWN0b3IiOiAyLjB9LCB7ImVwb2NoIjogIjIwMTItMDctMDFUMDA6MDA6MDBaIiwgInNj" +
            "YWxlX2ZhY3RvciI6IDIuNX1dfX19LCB7ImRlc2NyaXB0aW9uIjogInZlbHYudGlmIiwgImRpc3BsYWNlbWVudF90eXBlIjogInZlcnRpY2FsIi" +
            "wgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0ZXJzIjogeyJiYm94IjogWzEw" +
            "LjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW50ZXJwb2xhdGlvbl9tZXRob2" +
            "QiOiAiYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAidmVsdi50aWYifSwgInRpbWVfZnVuY3Rpb24iOiB7InR5cGUiOiAidmVsb2NpdHkiLCAicGFy" +
            "YW1ldGVycyI6IHsicmVmZXJlbmNlX2Vwb2NoIjogIjIwMDAtMDEtMDFUMDA6MDA6MDBaIn19fV19",
        "const3d.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwADAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAwAAAB" +
            "oBBQABAAAAHAEAABsBBQABAAAAJAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAALAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAADAAAAOAEAAEUBAwADAAAARAEAAFIBAwACAAAAAAAAAFMBAwADAAAASgEAAA6DDAADAAAAUAEAAIKEDAAGAAAAaA" +
            "EAAK+HAwAQAAAAmAEAAICkAgD1AQAAuAEAAAAAAAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAsAMAAEgEAADiBAAAmACaAJkA" +
            "AwADAAMAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJEAAAAAAAIBHQAAAAAAAAAAAAQABAA" +
            "AAAwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxM8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbWU9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9J" +
            "dGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPS" +
            "JERVNDUklQVElPTiIgc2FtcGxlPSIwIiByb2xlPSJkZXNjcmlwdGlvbiI+ZWFzdF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZ" +
            "UEUiIHNhbXBsZT0iMSIgcm9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjEiIH" +
            "JvbGU9ImRlc2NyaXB0aW9uIj5ub3J0aF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iMiIgcm9sZT0idW5p" +
            "dHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjIiIHJvbGU9ImRlc2NyaXB0aW9uIj52ZXJ0aW" +
            "NhbF9vZmZzZXQ8L0l0ZW0+CjwvR0RBTE1ldGFkYXRhPgAAAAB4nLNhYGBgOMIAB8qG+hKSPgj+dTXRyVOOI/hcr6pLSlcg+DZo+pkNDdUkYhF8" +
            "IXX1x1M0Efz8l69CSr4h+NaMqPqP+BsayuUi+LNvqqtv6kHwl4m9eqnrgqSfgRFFf3OSnaF+LYIv5FeuJvoOwc+/fOJV9UTc+pkXJBgazkbSf9" +
            "RaXX0Bkv7ZqS9f7WMYBaNgWAAA9KsrAXics2FgYGA4wgAHOoZaEpIeCD6H+p/Jk9cj+IavnpeWiiD4Nmj6uQ0NlSQiEXxndfXTkwUR/GkvXx4s" +
            "TULwrRlR9V9xNzSUykTw/65QV59VjOB/ef/q5awNSPoZGFH0T04yN9SqRPBL/NzU/1xF8PdcXvTq+T/c+pUnhhsaTkbwrydxqavnI/hcfnYvX8" +
            "5gGAWjYFgAAPJ2LgF4nLNhYGBgOMIAByaGahKSLgi+pfrjKZOnIfgRr0JKShsRfBs0/cKGhnKSIQh+ibr6pik/EPw9r17qlp5H8K0ZUfU/tTPU" +
            "l0hF8BPK1UQnRyP4TideVZfI4ta/OMHQUK0Uwb9ura7+eC+Cz5X68lVIFpJ+BkYU/S4N/oaG3Qj+bIab6up2CP4yBrFXLwsZRsEoGBYAAHrxKg" +
            "E=",
        "deg_const3d.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwADAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAwAAAB" +
            "oBBQABAAAAHAEAABsBBQABAAAAJAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAALAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAADAAAAOAEAAEUBAwADAAAARAEAAFIBAwACAAAAAAAAAFMBAwADAAAASgEAAA6DDAADAAAAUAEAAIKEDAAGAAAAaA" +
            "EAAK+HAwAQAAAAmAEAAICkAgD3AQAAuAEAAAAAAAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAsAMAAEwEAADqBAAAnACeAJkA" +
            "AwADAAMAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJEAAAAAAAIBHQAAAAAAAAAAAAQABAA" +
            "AAAwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxM8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbWU9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9J" +
            "dGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5kZWdyZWU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT" +
            "0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMCIgcm9sZT0iZGVzY3JpcHRpb24iPmVhc3Rfb2Zmc2V0PC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRU" +
            "WVBFIiBzYW1wbGU9IjEiIHJvbGU9InVuaXR0eXBlIj5kZWdyZWU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMS" +
            "Igcm9sZT0iZGVzY3JpcHRpb24iPm5vcnRoX29mZnNldDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIyIiByb2xlPSJ1" +
            "bml0dHlwZSI+bWV0cmU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMiIgcm9sZT0iZGVzY3JpcHRpb24iPnZlcn" +
            "RpY2FsX29mZnNldDwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAB4nDNmZGBgOMMAB9dMFRQVpiD4+6+bmZkfR/Cn9oSFhd9B8I0ZGFH0r3bUUlBY" +
            "heCfyZU0N3NE8MvXHgkPy8atv8HRXlFhP4J/M3eymfkuBD9ybXB42C9k/QyMyPq1sx1MFa4i+Gfacq+bmSD45YVre8I6EXwjRgYGRmT3rw511H" +
            "qFpP8zb67kOiT9co/WHpFgGAWjYFgAABpiLQF4nDNmZGBgOMMABw/1FRUU+hH8mgozc7NMBD9GIzwsrBLBN2ZgRNG/zUFVQXEJgt+Zs8fM7DGC" +
            "b78mMSycHbf+bkcrBYVdCP60HFNzsxgEX3HNh7Dwacj6GRiR9TsmOOgrnkfw3U7mVphdQ/DZVq3RCFdF8I0YGRgYkfRfm+bloPoUwd9fFZCzxx" +
            "/Bn9ovvSZxC8MoGAXDAgAAEC4pAXics2FgYGA4wgAHJoZqEpIuCL6l+uMpk6ch+BGvQkpKGxF8GzT9woaGcpIhCH6JuvqmKT8Q/D2vXuqWnkfw" +
            "rRlR9T+1M9SXSEXwE8rVRCdHI/hOJ15Vl8ji1r84wdBQrRTBv26trv54L4LPlfryVUgWkn4GRhT9Lg3+hobdCP5shpvq6nYI/jIGsVcvCxlGwS" +
            "gYFgAAevEqAQ==",
        "deg_exp3d.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwADAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAwAAAB" +
            "oBBQABAAAAHAEAABsBBQABAAAAJAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAALAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAADAAAAOAEAAEUBAwADAAAARAEAAFIBAwACAAAAAAAAAFMBAwADAAAASgEAAA6DDAADAAAAUAEAAIKEDAAGAAAAaA" +
            "EAAK+HAwAQAAAAmAEAAICkAgD3AQAAuAEAAAAAAAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAsAMAAEYEAADdBAAAlgCXAKAA" +
            "AwADAAMAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJEAAAAAAAIBHQAAAAAAAAAAAAQABAA" +
            "AAAwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxM8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbWU9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9J" +
            "dGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5kZWdyZWU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT" +
            "0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMCIgcm9sZT0iZGVzY3JpcHRpb24iPmVhc3Rfb2Zmc2V0PC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRU" +
            "WVBFIiBzYW1wbGU9IjEiIHJvbGU9InVuaXR0eXBlIj5kZWdyZWU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMS" +
            "Igcm9sZT0iZGVzY3JpcHRpb24iPm5vcnRoX29mZnNldDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIyIiByb2xlPSJ1" +
            "bml0dHlwZSI+bWV0cmU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMiIgcm9sZT0iZGVzY3JpcHRpb24iPnZlcn" +
            "RpY2FsX29mZnNldDwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAB4nDNhYGBgOMMAB2GmCooKIgj+/utmZubHEfypPWFh4XcQfBM0/dqOWgoKWgj+" +
            "mVxJczNHBL987ZHwsGzc+hkc7RUV7BHcm7mTzcx3IfiRa4PDw34h+MaMqPpXZzuYKoQi+Gfacq+bmSD45YVre8I6kfQzMKK6f3Woo1YWkv7PvL" +
            "mS65D0yz1ae0SCYRSMgmEBACYaKQF4nDNhYGBgOMMAB4n6igoK/Ah+TYWZuVkmgh+jER4WVongm6DpN3NQVVBUQfA7c/aYmT1G8O3XJIaFs+PW" +
            "z+1opaBgheBPyzE1N4tB8BXXfAgLn4bgGzOi6j+Y4KCv6I/gu53MrTC7huCzrVqjEa6KpJ+BEUV/2DQvB9VUBH9/VUDOHiTzpvZLr0ncwjAKRs" +
            "GwAAAb5iUBeJyzYWBkYDjMAAdbDNUkJI8g+Jbqj6dMnobgR7wKKSltRPBtGBgYkfVPNjSUk7yC4Jeoq2+a8gPB3/PqpW7pedz6U+0M9SWeIvgJ" +
            "5Wqik6MRfKcTr6pLZFH0MzAi6VdOMDRU+4rgX7dWV3+8F8HnSn35KiQLwbdmZGBgQPLvkQZ/Q0NuBH82w011dTsEfxmD2KuXhQyjYBQMCwAAE/" +
            "QsAQ==",
        "deg_piece3d.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwADAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAwAAAB" +
            "oBBQABAAAAHAEAABsBBQABAAAAJAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAALAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAADAAAAOAEAAEUBAwADAAAARAEAAFIBAwACAAAAAAAAAFMBAwADAAAASgEAAA6DDAADAAAAUAEAAIKEDAAGAAAAaA" +
            "EAAK+HAwAQAAAAmAEAAICkAgD3AQAAuAEAAAAAAAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAsAMAAEwEAADqBAAAnACeAJkA" +
            "AwADAAMAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJEAAAAAAAIBHQAAAAAAAAAAAAQABAA" +
            "AAAwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxM8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbWU9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9J" +
            "dGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5kZWdyZWU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT" +
            "0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMCIgcm9sZT0iZGVzY3JpcHRpb24iPmVhc3Rfb2Zmc2V0PC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRU" +
            "WVBFIiBzYW1wbGU9IjEiIHJvbGU9InVuaXR0eXBlIj5kZWdyZWU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMS" +
            "Igcm9sZT0iZGVzY3JpcHRpb24iPm5vcnRoX29mZnNldDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIyIiByb2xlPSJ1" +
            "bml0dHlwZSI+bWV0cmU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMiIgcm9sZT0iZGVzY3JpcHRpb24iPnZlcn" +
            "RpY2FsX29mZnNldDwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAB4nDNhZGBgOM0AB9dMFRQVpiD4+6+bmZkfR/Cn9oSFhd9B8E0YGFH0r3bUUlBY" +
            "heCfyZU0N3NE8MvXHgkPy8atv8HRXlFhP4J/M3eymfkuBD9ybXB42C9k/QyMyPq1sx1MFa4i+Gfacq+bmSD45YVre8I6EXxjRgYGRmT3rw511H" +
            "qFpP8zb67kOiT9co/WHpFgGAWjYFgAABp7LQF4nDNhZGBgOM0ABw/1FRUU+hH8mgozc7NMBD9GIzwsrBLBN2FgRNG/zUFVQXEJgt+Zs8fM7DGC" +
            "b78mMSycHbf+bkcrBYVdCP60HFNzsxgEX3HNh7Dwacj6GRiR9TsmOOgrnkfw3U7mVphdQ/DZVq3RCFdF8I0ZGRgYkfRfm+bloPoUwd9fFZCzxx" +
            "/Bn9ovvSZxC8MoGAXDAgAAEEcpAXics2VgYGA4zAAHJoZqEpIuCL6l+uMpk6ch+BGvQkpKGxF8WzT9woaGcpIhCH6JuvqmKT8Q/D2vXuqWnkfw" +
            "bRhR9T+1M9SXSEXwE8rVRCdHI/hOJ15Vl8ji1r84wdBQrRTBv26trv54L4LPlfryVUgWkn4GRhT9Lg3+hobdCP5shpvq6nYI/jIGsVcvCxlGwS" +
            "gYFgAAewoqAQ==",
        "deg_stephz.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwACAAAAIAAgAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAgAAAB" +
            "oBBQABAAAAFgEAABsBBQABAAAAHgEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAAJgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAACAAAAMgEAAEUBAwACAAAAnQCeAFIBAwABAAAAAAAAAFMBAwACAAAAAwADAA6DDAADAAAAOgEAAIKEDAAGAAAAUg" +
            "EAAK+HAwAQAAAAggEAAICkAgBnAQAAogEAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAEAMAAK0DAAAAAAAAAADgPwAAAAAAAOA/" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAkQAAAAAAAgEdAAAAAAAAAAAABAAEAAAADAAAEAAABAAIAAQQAAAEAAgAACA" +
            "AAAQBfEzxHREFMTWV0YWRhdGE+CiAgPEl0ZW0gbmFtZT0iVFlQRSI+REVGT1JNQVRJT05fTU9ERUw8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5J" +
            "VFRZUEUiIHNhbXBsZT0iMCIgcm9sZT0idW5pdHR5cGUiPmRlZ3JlZTwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxlPS" +
            "IwIiByb2xlPSJkZXNjcmlwdGlvbiI+ZWFzdF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iMSIgcm9sZT0i" +
            "dW5pdHR5cGUiPmRlZ3JlZTwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxlPSIxIiByb2xlPSJkZXNjcmlwdGlvbiI+bm" +
            "9ydGhfb2Zmc2V0PC9JdGVtPgo8L0dEQUxNZXRhZGF0YT4AAAAAAAAAAHicM2FgZGA4zQAHCw30JSXOI/j8QRWaGtcQ/A2NGgcPqiL4JgwMjMj6" +
            "GwwN1CXvI/g3A4OyND8i+JFNjZMPBqDoZ2BE0u/ob2gg/wHBd1sXFBjLg+Cz1TU1/q3BrZ8h0cFAH4l7c/HkoAp1BD+SOaRRYzmCb8zIwMBwBs" +
            "FvWBhvaCCPpN/sVGBQC5L+8JVNjUsYRsEoGBYAAEy6KQF4nDNhYGRgOM0ABysNtCUlkPiygUUamucRfNem2IMHoxB8EwYGRmT9HYYGypK3Efxn" +
            "QYEpmq8Q/PeNTScOtKHoZ2BE0h/oYWAg/QbBT1wYGBTGiuAbvmxqNNqIW79AooWB9h8E/8vitsAiBQS/hXlfU+wdBN+YkYGB4QyCv3BCuKGBOI" +
            "LPL70nKLAcwd+gLdLYxMcwCkbBsAAAaoYqAQ==",
        "deg_velv.tif" to "SUkqAAgAAAAUAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAIAAAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAQAAAB" +
            "oBBQABAAAA/gAAABsBBQABAAAABgEAACgBAwABAAAAAQAAADEBAgAMAAAADgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAAAEMBBAABAAAAEAAA" +
            "AEQBBAABAAAAYAIAAEUBBAABAAAAlgAAAFMBAwABAAAAAwAAAA6DDAADAAAAGgEAAIKEDAAGAAAAMgEAAK+HAwAQAAAAYgEAAICkAgDcAAAAgg" +
            "EAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAJEAAAAAAAIBHQAAAAAAAAAAAAQABAAAAAwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxM8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbW" +
            "U9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBl" +
            "Ij5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxlPSIwIiByb2xlPSJkZXNjcmlwdGlvbiI+dmVydGljYWxfb2" +
            "Zmc2V0PC9JdGVtPgo8L0dEQUxNZXRhZGF0YT4AAAB4nLNlYGBgOMwABz6WcvLy8gj+maCdO3bsRPDPvg4KCgpC8G3R9Cvb6cnLmSD41wtEd+xA" +
            "4nMtqQ4KMkbwbRhR9X91tlWR90DwD/UXXt+xHsHvj13MHSSCW//iHFtLuVgE/3prQdBOTQSfS37J66BvSPoZGFHdvzLcTq8QSf9X7gLRJUj6D9" +
            "suqb7OMApGwbAAAJCtKwE=",
        "degree.json" to "eyJmaWxlX3R5cGUiOiAiZGVmb3JtYXRpb25fbW9kZWxfbWFzdGVyX2ZpbGUiLCAiZm9ybWF0X3ZlcnNpb24iOiAiMS4wIiwgIm5hbWUiOiAiVE" +
            "VTVCBhZGRpdGlvbiBkZWdyZWUiLCAidmVyc2lvbiI6ICIxIiwgInNvdXJjZV9jcnMiOiAiRVBTRzo0OTU5IiwgInRhcmdldF9jcnMiOiAiRVBT" +
            "Rzo3OTA3IiwgImRlZmluaXRpb25fY3JzIjogIkVQU0c6NDk1OSIsICJyZWZlcmVuY2VfZXBvY2giOiAiMjAwMC0wMS0wMVQwMDowMDowMFoiLC" +
            "AiaG9yaXpvbnRhbF9vZmZzZXRfdW5pdCI6ICJkZWdyZWUiLCAidmVydGljYWxfb2Zmc2V0X3VuaXQiOiAibWV0cmUiLCAiaG9yaXpvbnRhbF9v" +
            "ZmZzZXRfbWV0aG9kIjogImFkZGl0aW9uIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBhcmFtZXRlcnMiOiB7ImJib3giOiBbMTAuMC" +
            "wgNDUuMCwgMTIuMCwgNDcuMF19fSwgInRpbWVfZXh0ZW50IjogeyJmaXJzdCI6ICIxOTAwLTAxLTAxVDAwOjAwOjAwWiIsICJsYXN0IjogIjIw" +
            "NTAtMDEtMDFUMDA6MDA6MDBaIn0sICJjb21wb25lbnRzIjogW3siZGVzY3JpcHRpb24iOiAiY29uc3QzZC50aWYiLCAiZGlzcGxhY2VtZW50X3" +
            "R5cGUiOiAiM2QiLCAidW5jZXJ0YWludHlfdHlwZSI6ICJub25lIiwgImV4dGVudCI6IHsidHlwZSI6ICJiYm94IiwgInBhcmFtZXRlcnMiOiB7" +
            "ImJib3giOiBbMTAuMCwgNDUuMCwgMTIuMCwgNDcuMF19fSwgInNwYXRpYWxfbW9kZWwiOiB7InR5cGUiOiAiR2VvVElGRiIsICJpbnRlcnBvbG" +
            "F0aW9uX21ldGhvZCI6ICJiaWxpbmVhciIsICJmaWxlbmFtZSI6ICJkZWdfY29uc3QzZC50aWYifSwgInRpbWVfZnVuY3Rpb24iOiB7InR5cGUi" +
            "OiAiY29uc3RhbnQiLCAicGFyYW1ldGVycyI6IHt9fX0sIHsiZGVzY3JpcHRpb24iOiAiZXhwM2QudGlmIiwgImRpc3BsYWNlbWVudF90eXBlIj" +
            "ogIjNkIiwgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0ZXJzIjogeyJiYm94" +
            "IjogWzEwLjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW50ZXJwb2xhdGlvbl" +
            "9tZXRob2QiOiAiYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAiZGVnX2V4cDNkLnRpZiJ9LCAidGltZV9mdW5jdGlvbiI6IHsidHlwZSI6ICJleHBv" +
            "bmVudGlhbCIsICJwYXJhbWV0ZXJzIjogeyJyZWZlcmVuY2VfZXBvY2giOiAiMjAxMC0wNi0xNVQxMjowMDowMFoiLCAiZW5kX2Vwb2NoIjogIj" +
            "IwMzAtMDEtMDFUMDA6MDA6MDBaIiwgInJlbGF4YXRpb25fY29uc3RhbnQiOiAyLjUsICJiZWZvcmVfc2NhbGVfZmFjdG9yIjogMC4wLCAiaW5p" +
            "dGlhbF9zY2FsZV9mYWN0b3IiOiAwLjQsICJmaW5hbF9zY2FsZV9mYWN0b3IiOiAxLjV9fX0sIHsiZGVzY3JpcHRpb24iOiAic3RlcGh6LnRpZi" +
            "IsICJkaXNwbGFjZW1lbnRfdHlwZSI6ICJob3Jpem9udGFsIiwgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUi" +
            "OiAiYmJveCIsICJwYXJhbWV0ZXJzIjogeyJiYm94IjogWzEwLjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eX" +
            "BlIjogIkdlb1RJRkYiLCAiaW50ZXJwb2xhdGlvbl9tZXRob2QiOiAiYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAiZGVnX3N0ZXBoei50aWYifSwg" +
            "InRpbWVfZnVuY3Rpb24iOiB7InR5cGUiOiAic3RlcCIsICJwYXJhbWV0ZXJzIjogeyJzdGVwX2Vwb2NoIjogIjIwMTYtMTEtMTNUMTE6MDI6NT" +
            "ZaIn19fSwgeyJkZXNjcmlwdGlvbiI6ICJwaWVjZTNkLnRpZiIsICJkaXNwbGFjZW1lbnRfdHlwZSI6ICIzZCIsICJ1bmNlcnRhaW50eV90eXBl" +
            "IjogIm5vbmUiLCAiZXh0ZW50IjogeyJ0eXBlIjogImJib3giLCAicGFyYW1ldGVycyI6IHsiYmJveCI6IFsxMC4wLCA0NS4wLCAxMi4wLCA0Ny" +
            "4wXX19LCAic3BhdGlhbF9tb2RlbCI6IHsidHlwZSI6ICJHZW9USUZGIiwgImludGVycG9sYXRpb25fbWV0aG9kIjogImJpbGluZWFyIiwgImZp" +
            "bGVuYW1lIjogImRlZ19waWVjZTNkLnRpZiJ9LCAidGltZV9mdW5jdGlvbiI6IHsidHlwZSI6ICJwaWVjZXdpc2UiLCAicGFyYW1ldGVycyI6IH" +
            "siYmVmb3JlX2ZpcnN0IjogImxpbmVhciIsICJhZnRlcl9sYXN0IjogImxpbmVhciIsICJtb2RlbCI6IFt7ImVwb2NoIjogIjIwMDUtMDEtMDFU" +
            "MDA6MDA6MDBaIiwgInNjYWxlX2ZhY3RvciI6IDAuNX0sIHsiZXBvY2giOiAiMjAwOC0wMy0wMVQwMDowMDowMFoiLCAic2NhbGVfZmFjdG9yIj" +
            "ogMS4wfSwgeyJlcG9jaCI6ICIyMDA4LTAzLTAxVDAwOjAwOjAwWiIsICJzY2FsZV9mYWN0b3IiOiAyLjB9LCB7ImVwb2NoIjogIjIwMTItMDct" +
            "MDFUMDA6MDA6MDBaIiwgInNjYWxlX2ZhY3RvciI6IDIuNX1dfX19LCB7ImRlc2NyaXB0aW9uIjogInZlbHYudGlmIiwgImRpc3BsYWNlbWVudF" +
            "90eXBlIjogInZlcnRpY2FsIiwgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0" +
            "ZXJzIjogeyJiYm94IjogWzEwLjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW" +
            "50ZXJwb2xhdGlvbl9tZXRob2QiOiAiYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAiZGVnX3ZlbHYudGlmIn0sICJ0aW1lX2Z1bmN0aW9uIjogeyJ0" +
            "eXBlIjogInZlbG9jaXR5IiwgInBhcmFtZXRlcnMiOiB7InJlZmVyZW5jZV9lcG9jaCI6ICIyMDAwLTAxLTAxVDAwOjAwOjAwWiJ9fX1dfQ==",
        "exp3d.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwADAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAwAAAB" +
            "oBBQABAAAAHAEAABsBBQABAAAAJAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAALAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAADAAAAOAEAAEUBAwADAAAARAEAAFIBAwACAAAAAAAAAFMBAwADAAAASgEAAA6DDAADAAAAUAEAAIKEDAAGAAAAaA" +
            "EAAK+HAwAQAAAAmAEAAICkAgD1AQAAuAEAAAAAAAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAsAMAAE8EAADwBAAAnwChAKAA" +
            "AwADAAMAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJEAAAAAAAIBHQAAAAAAAAAAAAQABAA" +
            "AAAwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxM8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbWU9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9J" +
            "dGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPS" +
            "JERVNDUklQVElPTiIgc2FtcGxlPSIwIiByb2xlPSJkZXNjcmlwdGlvbiI+ZWFzdF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZ" +
            "UEUiIHNhbXBsZT0iMSIgcm9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjEiIH" +
            "JvbGU9ImRlc2NyaXB0aW9uIj5ub3J0aF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iMiIgcm9sZT0idW5p" +
            "dHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjIiIHJvbGU9ImRlc2NyaXB0aW9uIj52ZXJ0aW" +
            "NhbF9vZmZzZXQ8L0l0ZW0+CjwvR0RBTE1ldGFkYXRhPgAAAAB4nLNhYGRgOMwAB4sN9SUkzyD419VEJ085juBzvaouKV2B4NswMDAi6282NFST" +
            "uIvgC6mrP56iieDnv3wVUvINRT8DI5J+F39DQ7m3CP7sm+rqm3oQ/GVir17quuDWz5xkZ6j/F8EX8itXE32H4OdfPvGqeiKCb83IwMBwBMFvXp" +
            "BgaCiNpP+otbr6AiT9s1NfvtrHMApGwbAAAI2uLQF4nLNhYGRgOMwAB2sMtSQkTyD4HOp/Jk9ej+AbvnpeWiqC4NswMDAi6+82NFSSuIngO6ur" +
            "n54siOBPe/nyYGkSin4GRiT9Ie6GhlIvEfy/K9TVZxUj+F/ev3o5awNu/cJJ5oZaPxH8Ej839T9XEfw9lxe9ev4PwbdmZGBgOILgL54YbmgojO" +
            "BfT+JSV89H8Ln87F6+nMEwCkbBsAAAi3kwAXics2FgZGA4zAAHWwzVJCSPIPiW6o+nTJ6G4Ee8CikpbUTwbRgYGJH1TzY0lJO8guCXqKtvmvID" +
            "wd/z6qVu6Xnc+lPtDPUlniL4CeVqopOjEXynE6+qS2RR9DMwIulXTjA0VPuK4F+3Vld/vBfB50p9+SokC8G3ZmRgYEDy75EGf0NDbgR/NsNNdX" +
            "U7BH8Zg9irl4UMo2AUDAsAABP0LAE=",
        "geocentric.json" to "eyJmaWxlX3R5cGUiOiAiZGVmb3JtYXRpb25fbW9kZWxfbWFzdGVyX2ZpbGUiLCAiZm9ybWF0X3ZlcnNpb24iOiAiMS4wIiwgIm5hbWUiOiAiVE" +
            "VTVCBnZW9jZW50cmljIG1ldHJlIiwgInZlcnNpb24iOiAiMSIsICJzb3VyY2VfY3JzIjogIkVQU0c6NDk1OSIsICJ0YXJnZXRfY3JzIjogIkVQ" +
            "U0c6NzkwNyIsICJkZWZpbml0aW9uX2NycyI6ICJFUFNHOjQ5NTkiLCAicmVmZXJlbmNlX2Vwb2NoIjogIjIwMDAtMDEtMDFUMDA6MDA6MDBaIi" +
            "wgImhvcml6b250YWxfb2Zmc2V0X3VuaXQiOiAibWV0cmUiLCAidmVydGljYWxfb2Zmc2V0X3VuaXQiOiAibWV0cmUiLCAiaG9yaXpvbnRhbF9v" +
            "ZmZzZXRfbWV0aG9kIjogImdlb2NlbnRyaWMiLCAiZXh0ZW50IjogeyJ0eXBlIjogImJib3giLCAicGFyYW1ldGVycyI6IHsiYmJveCI6IFsxMC" +
            "4wLCA0NS4wLCAxMi4wLCA0Ny4wXX19LCAidGltZV9leHRlbnQiOiB7ImZpcnN0IjogIjE5MDAtMDEtMDFUMDA6MDA6MDBaIiwgImxhc3QiOiAi" +
            "MjA1MC0wMS0wMVQwMDowMDowMFoifSwgImNvbXBvbmVudHMiOiBbeyJkZXNjcmlwdGlvbiI6ICJjb25zdDNkLnRpZiIsICJkaXNwbGFjZW1lbn" +
            "RfdHlwZSI6ICIzZCIsICJ1bmNlcnRhaW50eV90eXBlIjogIm5vbmUiLCAiZXh0ZW50IjogeyJ0eXBlIjogImJib3giLCAicGFyYW1ldGVycyI6" +
            "IHsiYmJveCI6IFsxMC4wLCA0NS4wLCAxMi4wLCA0Ny4wXX19LCAic3BhdGlhbF9tb2RlbCI6IHsidHlwZSI6ICJHZW9USUZGIiwgImludGVycG" +
            "9sYXRpb25fbWV0aG9kIjogImJpbGluZWFyIiwgImZpbGVuYW1lIjogImNvbnN0M2QudGlmIn0sICJ0aW1lX2Z1bmN0aW9uIjogeyJ0eXBlIjog" +
            "ImNvbnN0YW50IiwgInBhcmFtZXRlcnMiOiB7fX19LCB7ImRlc2NyaXB0aW9uIjogImV4cDNkLnRpZiIsICJkaXNwbGFjZW1lbnRfdHlwZSI6IC" +
            "IzZCIsICJ1bmNlcnRhaW50eV90eXBlIjogIm5vbmUiLCAiZXh0ZW50IjogeyJ0eXBlIjogImJib3giLCAicGFyYW1ldGVycyI6IHsiYmJveCI6" +
            "IFsxMC4wLCA0NS4wLCAxMi4wLCA0Ny4wXX19LCAic3BhdGlhbF9tb2RlbCI6IHsidHlwZSI6ICJHZW9USUZGIiwgImludGVycG9sYXRpb25fbW" +
            "V0aG9kIjogImJpbGluZWFyIiwgImZpbGVuYW1lIjogImV4cDNkLnRpZiJ9LCAidGltZV9mdW5jdGlvbiI6IHsidHlwZSI6ICJleHBvbmVudGlh" +
            "bCIsICJwYXJhbWV0ZXJzIjogeyJyZWZlcmVuY2VfZXBvY2giOiAiMjAxMC0wNi0xNVQxMjowMDowMFoiLCAiZW5kX2Vwb2NoIjogIjIwMzAtMD" +
            "EtMDFUMDA6MDA6MDBaIiwgInJlbGF4YXRpb25fY29uc3RhbnQiOiAyLjUsICJiZWZvcmVfc2NhbGVfZmFjdG9yIjogMC4wLCAiaW5pdGlhbF9z" +
            "Y2FsZV9mYWN0b3IiOiAwLjQsICJmaW5hbF9zY2FsZV9mYWN0b3IiOiAxLjV9fX0sIHsiZGVzY3JpcHRpb24iOiAic3RlcGh6LnRpZiIsICJkaX" +
            "NwbGFjZW1lbnRfdHlwZSI6ICJob3Jpem9udGFsIiwgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIsICJleHRlbnQiOiB7InR5cGUiOiAiYmJv" +
            "eCIsICJwYXJhbWV0ZXJzIjogeyJiYm94IjogWzEwLjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJzcGF0aWFsX21vZGVsIjogeyJ0eXBlIjogIk" +
            "dlb1RJRkYiLCAiaW50ZXJwb2xhdGlvbl9tZXRob2QiOiAiYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAic3RlcGh6LnRpZiJ9LCAidGltZV9mdW5j" +
            "dGlvbiI6IHsidHlwZSI6ICJzdGVwIiwgInBhcmFtZXRlcnMiOiB7InN0ZXBfZXBvY2giOiAiMjAxNi0xMS0xM1QxMTowMjo1NloifX19LCB7Im" +
            "Rlc2NyaXB0aW9uIjogInBpZWNlM2QudGlmIiwgImRpc3BsYWNlbWVudF90eXBlIjogIjNkIiwgInVuY2VydGFpbnR5X3R5cGUiOiAibm9uZSIs" +
            "ICJleHRlbnQiOiB7InR5cGUiOiAiYmJveCIsICJwYXJhbWV0ZXJzIjogeyJiYm94IjogWzEwLjAsIDQ1LjAsIDEyLjAsIDQ3LjBdfX0sICJzcG" +
            "F0aWFsX21vZGVsIjogeyJ0eXBlIjogIkdlb1RJRkYiLCAiaW50ZXJwb2xhdGlvbl9tZXRob2QiOiAiYmlsaW5lYXIiLCAiZmlsZW5hbWUiOiAi" +
            "cGllY2UzZC50aWYifSwgInRpbWVfZnVuY3Rpb24iOiB7InR5cGUiOiAicGllY2V3aXNlIiwgInBhcmFtZXRlcnMiOiB7ImJlZm9yZV9maXJzdC" +
            "I6ICJsaW5lYXIiLCAiYWZ0ZXJfbGFzdCI6ICJsaW5lYXIiLCAibW9kZWwiOiBbeyJlcG9jaCI6ICIyMDA1LTAxLTAxVDAwOjAwOjAwWiIsICJz" +
            "Y2FsZV9mYWN0b3IiOiAwLjV9LCB7ImVwb2NoIjogIjIwMDgtMDMtMDFUMDA6MDA6MDBaIiwgInNjYWxlX2ZhY3RvciI6IDEuMH0sIHsiZXBvY2" +
            "giOiAiMjAwOC0wMy0wMVQwMDowMDowMFoiLCAic2NhbGVfZmFjdG9yIjogMi4wfSwgeyJlcG9jaCI6ICIyMDEyLTA3LTAxVDAwOjAwOjAwWiIs" +
            "ICJzY2FsZV9mYWN0b3IiOiAyLjV9XX19fSwgeyJkZXNjcmlwdGlvbiI6ICJ2ZWx2LnRpZiIsICJkaXNwbGFjZW1lbnRfdHlwZSI6ICJ2ZXJ0aW" +
            "NhbCIsICJ1bmNlcnRhaW50eV90eXBlIjogIm5vbmUiLCAiZXh0ZW50IjogeyJ0eXBlIjogImJib3giLCAicGFyYW1ldGVycyI6IHsiYmJveCI6" +
            "IFsxMC4wLCA0NS4wLCAxMi4wLCA0Ny4wXX19LCAic3BhdGlhbF9tb2RlbCI6IHsidHlwZSI6ICJHZW9USUZGIiwgImludGVycG9sYXRpb25fbW" +
            "V0aG9kIjogImJpbGluZWFyIiwgImZpbGVuYW1lIjogInZlbHYudGlmIn0sICJ0aW1lX2Z1bmN0aW9uIjogeyJ0eXBlIjogInZlbG9jaXR5Iiwg" +
            "InBhcmFtZXRlcnMiOiB7InJlZmVyZW5jZV9lcG9jaCI6ICIyMDAwLTAxLTAxVDAwOjAwOjAwWiJ9fX1dfQ==",
        "mini_nz.json" to "ewogImZpbGVfdHlwZSI6ICJkZWZvcm1hdGlvbl9tb2RlbF9tYXN0ZXJfZmlsZSIsCiAiZm9ybWF0X3ZlcnNpb24iOiAiMS4wIiwKICJuYW1lIj" +
            "ogIk5aR0QyMDAwIGRlZm9ybWF0aW9uIG1vZGVsIiwKICJ2ZXJzaW9uIjogIjIwMTgwNzAxIiwKICJwdWJsaWNhdGlvbl9kYXRlIjogIjIwMTgt" +
            "MDctMDFUMDA6MDA6MDBaIiwKICJsaWNlbnNlIjogIkNyZWF0aXZlIENvbW1vbnMgQXR0cmlidXRpb24gNC4wIEludGVybmF0aW9uYWwiLAogIm" +
            "Rlc2NyaXB0aW9uIjogIk5ldyBaZWFsYW5kIERlZm9ybWF0aW9uIE1vZGVsLlxuRGVmaW5lcyB0aGUgc2VjdWxhciBtb2RlbCAoTmF0aW9uYWwg" +
            "RGVmb3JtYXRpb24gTW9kZWwpXG5hbmQgcGF0Y2hlcyBmb3Igc2lnbmlmaWNhbnQgZGVmb3JtYXRpb24gZXZlbnRzIHNpbmNlIDIwMDAuXG4iLA" +
            "ogImF1dGhvcml0eSI6IHsKICAibmFtZSI6ICJMYW5kIEluZm9ybWF0aW9uIE5ldyBaZWFsYW5kIiwKICAidXJsIjogImh0dHA6Ly93d3cubGlu" +
            "ei5nb3Z0Lm56IiwKICAiYWRkcmVzcyI6ICJMZXZlbCA3LCBSYWRpbyBOZXcgWmVhbGFuZCBIb3VzZVxyXG4xNTUgVGhlIFRlcnJhY2VcclxuUE" +
            "8gQm94IDU1MDFcclxuV2VsbGluZ3RvbiA2MTQ1IiwKICAiZW1haWwiOiAiY3VzdG9tZXJzdXBwb3J0QGxpbnouZ292dC5ueiIKIH0sCiAibGlu" +
            "a3MiOiBbCiAgewogICAiaHJlZiI6ICJodHRwczovL3d3dy5saW56LmdvdnQubnovbnpnZDIwMDAiLAogICAicmVsIjogImFib3V0IiwKICAgIn" +
            "R5cGUiOiAidGV4dC9odG1sIiwKICAgInRpdGxlIjogIkFib3V0IHRoZSBOWkdEMjAwMCBkZWZvcm1hdGlvbiBtb2RlbCIKICB9LAogIHsKICAg" +
            "ImhyZWYiOiAiaHR0cHM6Ly93d3cuZ2VvZGVzeS5saW56LmdvdnQubnovZG93bmxvYWQvbnpnZDIwMDBfZGVmb3JtYXRpb25fbW9kZWwiLAogIC" +
            "AicmVsIjogInNvdXJjZSIsCiAgICJ0eXBlIjogImFwcGxpY2F0aW9uL3ppcCIsCiAgICJ0aXRsZSI6ICJBdXRob3JpdGF0aXZlIHNvdXJjZSBv" +
            "ZiB0aGUgTlpHRDIwMDAgZGVmb3JtYXRpb24gbW9kZWwiCiAgfSwKICB7CiAgICJocmVmIjogImh0dHBzOi8vY3JlYXRpdmVjb21tb25zLm9yZy" +
            "9saWNlbnNlcy9ieS80LjAvIiwKICAgInJlbCI6ICJsaWNlbnNlIiwKICAgInR5cGUiOiAidGV4dC9odG1sIiwKICAgInRpdGxlIjogIkNyZWF0" +
            "aXZlIENvbW1vbnMgQXR0cmlidXRpb24gNC4wIEludGVybmF0aW9uYWwgbGljZW5zZSIKICB9LAogIHsKICAgImhyZWYiOiAiaHR0cHM6Ly93d3" +
            "cuZ2VvZGVzeS5saW56LmdvdnQubnovZG93bmxvYWQvbnpnZDIwMDAvbWV0YWRhdGEvbnpnZDIwMDBfZGVmb3JtYXRpb25fMjAxODA3MDFfbWV0" +
            "YWRhdGEueG1sIiwKICAgInJlbCI6ICJtZXRhZGF0YSIsCiAgICJ0eXBlIjogImFwcGxpY2F0aW9uL3htbCIsCiAgICJ0aXRsZSI6ICIgSVNPID" +
            "E5MTE1IFhNTCBlbmNvZGVkIG1ldGFkYXRhIHJlZ2FyZGluZyB0aGUgZGVmb3JtYXRpb24gbW9kZWwiCiAgfQogXSwKICJzb3VyY2VfY3JzIjog" +
            "IkVQU0c6NDk1OSIsCiAidGFyZ2V0X2NycyI6ICJFUFNHOjc5MDciLAogImRlZmluaXRpb25fY3JzIjogIkVQU0c6NDk1OSIsCiAicmVmZXJlbm" +
            "NlX2Vwb2NoIjogIjIwMDEtMDEtMDFUMDA6MDA6MDBaIiwKICJ1bmNlcnRhaW50eV9yZWZlcmVuY2VfZXBvY2giOiAiMjAxOC0xMi0wMVQwMDow" +
            "MDowMFoiLAogImhvcml6b250YWxfb2Zmc2V0X3VuaXQiOiAibWV0cmUiLAogInZlcnRpY2FsX29mZnNldF91bml0IjogIm1ldHJlIiwKICJob3" +
            "Jpem9udGFsX3VuY2VydGFpbnR5X3R5cGUiOiAiY2lyY3VsYXIgOTUlIGNvbmZpZGVuY2UgbGltaXQiLAogImhvcml6b250YWxfdW5jZXJ0YWlu" +
            "dHlfdW5pdCI6ICJtZXRyZSIsCiAidmVydGljYWxfdW5jZXJ0YWludHlfdHlwZSI6ICI5NSUgY29uZmlkZW5jZSBsaW1pdCIsCiAidmVydGljYW" +
            "xfdW5jZXJ0YWludHlfdW5pdCI6ICJtZXRyZSIsCiAiaG9yaXpvbnRhbF9vZmZzZXRfbWV0aG9kIjogImFkZGl0aW9uIiwKICJleHRlbnQiOiB7" +
            "CiAgInR5cGUiOiAiYmJveCIsCiAgInBhcmFtZXRlcnMiOiB7CiAgICJiYm94IjogWwogICAgMTY2LjIsCiAgICAtNDUuOSwKICAgIDE2Ny40LA" +
            "ogICAgLTQ1LjAKICAgXQogIH0KIH0sCiAidGltZV9leHRlbnQiOiB7CiAgImZpcnN0IjogIjE5MDAtMDEtMDFUMDA6MDA6MDBaIiwKICAibGFz" +
            "dCI6ICIyMDUwLTAxLTAxVDAwOjAwOjAwWiIKIH0sCiAiY29tcG9uZW50cyI6IFsKICB7CiAgICJkZXNjcmlwdGlvbiI6ICJTZWN1bGFyIGRlZm" +
            "9ybWF0aW9uIG1vZGVsIGRlcml2ZWQgZnJvbSBOVVZFTC0xQSByb3RhdGlvbiByYXRlc1xuU2VjdWxhciBkZWZvcm1hdGlvbiBtb2RlbCBkZXJp" +
            "dmVkIGZyb20gR05TIG1vZGVsIDIwMTEgVjQiLAogICAiZGlzcGxhY2VtZW50X3R5cGUiOiAiaG9yaXpvbnRhbCIsCiAgICJ1bmNlcnRhaW50eV" +
            "90eXBlIjogIm5vbmUiLAogICAiaG9yaXpvbnRhbF91bmNlcnRhaW50eSI6IDAuMDEsCiAgICJ2ZXJ0aWNhbF91bmNlcnRhaW50eSI6IDAuMDEs" +
            "CiAgICJleHRlbnQiOiB7CiAgICAidHlwZSI6ICJiYm94IiwKICAgICJwYXJhbWV0ZXJzIjogewogICAgICJiYm94IjogWwogICAgICAxNjYuMi" +
            "wKICAgICAgLTQ1LjksCiAgICAgIDE2Ny40LAogICAgICAtNDUuMAogICAgIF0KICAgIH0KICAgfSwKICAgInNwYXRpYWxfbW9kZWwiOiB7CiAg" +
            "ICAidHlwZSI6ICJHZW9USUZGIiwKICAgICJpbnRlcnBvbGF0aW9uX21ldGhvZCI6ICJiaWxpbmVhciIsCiAgICAiZmlsZW5hbWUiOiAibWluaV" +
            "9uel9saW56X256Z2QyMDAwLW5kbS1ncmlkMDIudGlmIgogICB9LAogICAidGltZV9mdW5jdGlvbiI6IHsKICAgICJ0eXBlIjogInZlbG9jaXR5" +
            "IiwKICAgICJwYXJhbWV0ZXJzIjogewogICAgICJyZWZlcmVuY2VfZXBvY2giOiAiMjAwMC0wMS0wMVQwMDowMDowMFoiCiAgICB9CiAgIH0KIC" +
            "B9LAogIHsKICAgImRlc2NyaXB0aW9uIjogIlNlY3JldGFyeSBJc2xhbmQgKEZpb3JkbGFuZCkgZWFydGhxdWFrZSIsCiAgICJkaXNwbGFjZW1l" +
            "bnRfdHlwZSI6ICIzZCIsCiAgICJ1bmNlcnRhaW50eV90eXBlIjogIm5vbmUiLAogICAiaG9yaXpvbnRhbF91bmNlcnRhaW50eSI6IDAuMDEsCi" +
            "AgICJ2ZXJ0aWNhbF91bmNlcnRhaW50eSI6IDAuMDEsCiAgICJleHRlbnQiOiB7CiAgICAidHlwZSI6ICJiYm94IiwKICAgICJwYXJhbWV0ZXJz" +
            "IjogewogICAgICJiYm94IjogWwogICAgICAxNjYuMiwKICAgICAgLTQ1LjksCiAgICAgIDE2Ny40LAogICAgICAtNDUuMAogICAgIF0KICAgIH" +
            "0KICAgfSwKICAgInNwYXRpYWxfbW9kZWwiOiB7CiAgICAidHlwZSI6ICJHZW9USUZGIiwKICAgICJpbnRlcnBvbGF0aW9uX21ldGhvZCI6ICJi" +
            "aWxpbmVhciIsCiAgICAiZmlsZW5hbWUiOiAibWluaV9uel9saW56X256Z2QyMDAwLXNpMjAwMzA4MjEtZ3JpZDAxLnRpZiIKICAgfSwKICAgIn" +
            "RpbWVfZnVuY3Rpb24iOiB7CiAgICAidHlwZSI6ICJyZXZlcnNlX3N0ZXAiLAogICAgInBhcmFtZXRlcnMiOiB7CiAgICAgInN0ZXBfZXBvY2gi" +
            "OiAiMjAwMy0wOC0yMVQwMDowMDowMFoiCiAgICB9CiAgIH0KICB9LAogIHsKICAgImRlc2NyaXB0aW9uIjogIkR1c2t5IFNvdW5kIChGaW9yZG" +
            "xhbmQpIGVhcnRocXVha2UiLAogICAiZGlzcGxhY2VtZW50X3R5cGUiOiAiM2QiLAogICAidW5jZXJ0YWludHlfdHlwZSI6ICJub25lIiwKICAg" +
            "Imhvcml6b250YWxfdW5jZXJ0YWludHkiOiAwLjAxLAogICAidmVydGljYWxfdW5jZXJ0YWludHkiOiAwLjAxLAogICAiZXh0ZW50IjogewogIC" +
            "AgInR5cGUiOiAiYmJveCIsCiAgICAicGFyYW1ldGVycyI6IHsKICAgICAiYmJveCI6IFsKICAgICAgMTY2LjIsCiAgICAgIC00NS45LAogICAg" +
            "ICAxNjcuNCwKICAgICAgLTQ1LjAKICAgICBdCiAgICB9CiAgIH0sCiAgICJzcGF0aWFsX21vZGVsIjogewogICAgInR5cGUiOiAiR2VvVElGRi" +
            "IsCiAgICAiaW50ZXJwb2xhdGlvbl9tZXRob2QiOiAiYmlsaW5lYXIiLAogICAgImZpbGVuYW1lIjogIm1pbmlfbnpfbGluel9uemdkMjAwMC1k" +
            "czIwMDkwNzE1LWdyaWQwMTMudGlmIgogICB9LAogICAidGltZV9mdW5jdGlvbiI6IHsKICAgICJ0eXBlIjogInBpZWNld2lzZSIsCiAgICAicG" +
            "FyYW1ldGVycyI6IHsKICAgICAiYmVmb3JlX2ZpcnN0IjogImNvbnN0YW50IiwKICAgICAiYWZ0ZXJfbGFzdCI6ICJ6ZXJvIiwKICAgICAibW9k" +
            "ZWwiOiBbCiAgICAgIHsKICAgICAgICJlcG9jaCI6ICIyMDA5LTA3LTE1VDAwOjAwOjAwWiIsCiAgICAgICAic2NhbGVfZmFjdG9yIjogLTEuMz" +
            "QKICAgICAgfSwKICAgICAgewogICAgICAgImVwb2NoIjogIjIwMDktMDctMTVUMDA6MDA6MDBaIiwKICAgICAgICJzY2FsZV9mYWN0b3IiOiAt" +
            "MC4yOQogICAgICB9LAogICAgICB7CiAgICAgICAiZXBvY2giOiAiMjAxMS0wOS0wMVQwMDowMDowMFoiLAogICAgICAgInNjYWxlX2ZhY3Rvci" +
            "I6IDAuMAogICAgICB9CiAgICAgXQogICAgfQogICB9CiAgfQogXQp9",
        "mini_nz_linz_nzgd2000-ds20090715-grid013.tif" to "SUkqAAgAAAAWAAABBAABAAAACgAAAAEBBAABAAAACgAAAAIBAwADAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAwAAAB" +
            "oBBQABAAAAHAEAABsBBQABAAAAJAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAALAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAADAAAAOAEAAEUBAwADAAAARAEAAFIBAwACAAAAAAAAAFMBAwADAAAASgEAAA6DDAADAAAAUAEAAIKEDAAGAAAAaA" +
            "EAAK+HAwAgAAAAmAEAAICkAgA4AwAA2AEAAAAAAAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAEAUAAN8GAAC5CAAAzwHaAd4B" +
            "AwADAAMAMTMzMzMzwz8AAAAAAADAPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAzczMzMzEZEAAAAAAAGBGwAAAAAAAAAAAAQABAA" +
            "AABwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxMBCLGHCQAAAAYIAAABAI4jCQiwhwEAAQALCLCHAQAAADxHREFMTWV0YWRhdGE+CiAgPEl0ZW0g" +
            "bmFtZT0iYXJlYV9vZl91c2UiPk5aR0QyMDAwIGRlZm9ybWF0aW9uIG1vZGVsPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRJU1BMQUNFTUVOVF9UWV" +
            "BFIj4zRDwvSXRlbT4KICA8SXRlbSBuYW1lPSJncmlkX25hbWUiPnBhdGNoX2RzXzIwMDkwNzE1X2dyaWRfZHNfUDJfTDE8L0l0ZW0+CiAgPEl0" +
            "ZW0gbmFtZT0ibnVtYmVyX29mX25lc3RlZF9ncmlkcyI+MTwvSXRlbT4KICA8SXRlbSBuYW1lPSJyZWNvbW1lbmRlZF9pbnRlcnBvbGF0aW9uX2" +
            "1ldGhvZCI+YmlsaW5lYXI8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVFlQRSI+REVGT1JNQVRJT05fTU9ERUw8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0i" +
            "VU5DRVJUQUlOVFlfVFlQRSI+Tk9ORTwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIwIiByb2xlPSJ1bml0dHlwZSI+bW" +
            "V0cmU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMCIgcm9sZT0iZGVzY3JpcHRpb24iPmVhc3Rfb2Zmc2V0PC9J" +
            "dGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjEiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPS" +
            "JERVNDUklQVElPTiIgc2FtcGxlPSIxIiByb2xlPSJkZXNjcmlwdGlvbiI+bm9ydGhfb2Zmc2V0PC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRU" +
            "WVBFIiBzYW1wbGU9IjIiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxlPSIyIi" +
            "Byb2xlPSJkZXNjcmlwdGlvbiI+dmVydGljYWxfb2Zmc2V0PC9JdGVtPgo8L0dEQUxNZXRhZGF0YT4AeJzbzcjAAERA4Awmr8xyM5BjZ/jFy/kc" +
            "zA/r0g/dlHDNJeqmLZivd6zYSLeA73/021IwfzcjVDtU/76zwYbCbH/EeNk3gfm8W6wV36QIbltXuRTMf1srcDTneFyJ3YF9UP1Q7VD9HYqpWm" +
            "LMagKs/yHm/yhMOC7P8Xb3tvISMD9ph1OV/6eLHXfXs4D521lR9S83TjEXUhVl//vdBcw/Wq5aFvKp24H5shOYv6Z0/Y4qjabfXYbzwHybRgZI" +
            "APyH6Pe7nKQWIs72++sniPkFd3oNHRdve+MaeAvMt964V8jM48iR3bdXgvm2DTD/Q8zPMRWdbMD+8fnTZ3fB/JfcEzrF3hQarUuyA/MX89865y" +
            "nh/+C/5jswfx8DDED0C2XaKv97+/zZw+tbwXz9+ORvsvNiHZc5Xwfz187vmHmw+eJZXuaFYP5+MPkfrl9CWPDX8xc3r9+9NQXMv3JlVaxDXSjH" +
            "8gfrwfx/LanPfk8tnH8qMQOr/uZ/f15cv/Pg/PX7zWD+Xs8p3WtFVZSab5WB+dWrCjYe9T1TeyVNFav+mZ8/37t+7/al2/c6wPzSmTW7VzuzTu" +
            "7IdQDz+zo/RZUeWe2t7vObYRQMPAAA+/m5AXic28MAAy5gskhPWYzt6+snfCzeYH71dKs5GWsTqmbO/grmb15+UFl+eutEt/0fwfw9DAyMDAz/" +
            "4frLHC0lmb7dF2X5wQ/mi2W1GXaJnVCeff4KxPxDUfvkiniWH7h5A6qfkQECnMFkdIWbNMMbIaZvn56A+ffV6xaINuoH7GvoBPP7Rf7t+3l8Xb" +
            "cFVxqYv5sRVf8jwVjN71IMXx8/3AvmH0yKVNhn/tU6wngLmK/tx7PF4lGLvf+2p2C+TSMDiv6kdV1yOv9ePHx0cxaYL/lqjvQXo21bbyVUg/mp" +
            "Xec5LRd8elj9VhXMt20A2/8fpn/pku3WDC8enrl4sw3MP/dQ4vi2Z23Negn2YH50e6TgTMWZ9cff6WLVf05xCufTc5ePn7jQD+YfuRli+PSJf8" +
            "rhWCcwX25KvzrPZOV1vALcYP5emHao/nfrlV9d3XJyx7l9B8D8B3JFyrPjmLdU64qC+V/s26zCuO8t2pEkBObvY/wP0f4fEn/fha/vXbV8yZaT" +
            "J9XBfJ5Gi9t2+xMufP4Hsf9uh6xFYXt0rfKCzWD+fqBmIASa4Armh95dP7E4wNpqPcNyMH/bgS1CRz2sHxgw5ID5hzclf5QUz0ycwbCUYRQMPA" +
            "AAdQ27AXic28vA8J8BBP67gikBpl+fb1+9uv3mWXkwf9oPqdk/bYT7wxj7wfw9gbwa9++94Sy0SgTz9zJADYDqN2D+8fbJ0WOXzp7mB/MVjM4v" +
            "Y49Zkfdooy6Yf/TxzSTLPR82Hl0vDNcPMcAFzI9m+fLs1t5bN/ce+QPmJ76f+1m77TLT/Jj5YP7uRV/5G+a49b3dw4bQDzYAor/v/49HR55fOb" +
            "x/3Sswn8c5wnnre8W0Zzkzwfx5jlrh37YfyD651QtJP8gAiP4TL3+9+XbzyP4188+A+fOtJjJ78yw4MPtcMZjv+Grv5wfcf/X/eR8F8/f9Z2D8" +
            "DzYAol93poTxq8NHly6aNQfMF2aafGvz44iVr7Z6gPlT+kuEG+1TDpptbwHzbeuZINb/h+g3bG2ReHhj67pZ3blg/vr/iflX1ETXTFXhA/OtnE" +
            "UOhkX3zHdSzAfz7f43oug/s/OC/P2bJxdP6YL4j8sk9vnmrpsdQkE1YP6FWIEm4ftv69kyS8B8+/8NKPotJG56PL11bvHMXkswv52h76SM4snj" +
            "nWzHwPyVEeZGkswxmT8rnaH66xmR9fvZvVjF+OrY7jmTIP712aSoWr/Ca0/Tpmgw//qRtpu7WSdMEb9pxDAKBh4AAIm00QE=",
        "mini_nz_linz_nzgd2000-ndm-grid02.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwACAAAAIAAgAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAgAAAB" +
            "oBBQABAAAAFgEAABsBBQABAAAAHgEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAAJgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAACAAAAMgEAAEUBAwACAAAArACOAFIBAwABAAAAAAAAAFMBAwACAAAAAwADAA6DDAADAAAAOgEAAIKEDAAGAAAAUg" +
            "EAAK+HAwAgAAAAggEAAICkAgClAgAAwgEAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAcAQAABwFAAAAAAAAAADgPwAAAAAAAOA/" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAALBkQAAAAAAAAEbAAAAAAAAAAAABAAEAAAAHAAAEAAABAAIAAQQAAAEAAgAACA" +
            "AAAQBfEwEIsYcJAAAABggAAAEAjiMJCLCHAQABAAsIsIcBAAAAPEdEQUxNZXRhZGF0YT4KICA8SXRlbSBuYW1lPSJhcmVhX29mX3VzZSI+TlpH" +
            "RDIwMDAgZGVmb3JtYXRpb24gbW9kZWw8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iRElTUExBQ0VNRU5UX1RZUEUiPkhPUklaT05UQUw8L0l0ZW0+Ci" +
            "AgPEl0ZW0gbmFtZT0iZ3JpZF9uYW1lIj5uZG1fZ3JpZF9udXZlbDFhX2VlejwvSXRlbT4KICA8SXRlbSBuYW1lPSJudW1iZXJfb2ZfbmVzdGVk" +
            "X2dyaWRzIj4xPC9JdGVtPgogIDxJdGVtIG5hbWU9InJlY29tbWVuZGVkX2ludGVycG9sYXRpb25fbWV0aG9kIj5iaWxpbmVhcjwvSXRlbT4KIC" +
            "A8SXRlbSBuYW1lPSJUWVBFIj5ERUZPUk1BVElPTl9NT0RFTDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTkNFUlRBSU5UWV9UWVBFIj5OT05FPC9J" +
            "dGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPS" +
            "JERVNDUklQVElPTiIgc2FtcGxlPSIwIiByb2xlPSJkZXNjcmlwdGlvbiI+ZWFzdF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZ" +
            "UEUiIHNhbXBsZT0iMSIgcm9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjEiIH" +
            "JvbGU9ImRlc2NyaXB0aW9uIj5ub3J0aF9vZmZzZXQ8L0l0ZW0+CjwvR0RBTE1ldGFkYXRhPgAAAAAAAAAAAAB4nLNiYPj/7yQDHEw6taNN3xzB" +
            "P2Pw8ujKtQj+9/MCqYkpCL7V//+NTK4Ivlz3dMMuVgQ/tFPI5t0zBP/gqakc+yURfItGBmYGFwR/2/Q1IjXlCH6xENedVAME/+gUr8yAJQj+Tk" +
            "YmBmT9D6MuNLjrIfiFfyfbrBFH8OebG8mJHkXwdzEyMjA6I/gVVf0+9l8QfIcd3JcSTyH4EouqZTtVGUbBKBgWAABm5DMBeJyzZWBgYDjMAAc2" +
            "///9/3cKwX9eV11ebIbguyv8OrnYGMG3xaL/43UE/1lddflUUQTfSuH3iU2GePV/+PAcwX9aV9UZ6org6ym8+xZVgk//+/cfviP4j+vKL0b+Q/" +
            "BFFU48/6KBqv//EST9n969fS6A4D/K0n+1/AuCz1kl/TIQSf8oGAVDGQAAaiQ9AQ==",
        "mini_nz_linz_nzgd2000-si20030821-grid01.tif" to "SUkqAAgAAAAWAAABBAABAAAACgAAAAEBBAABAAAACgAAAAIBAwADAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAwAAAB" +
            "oBBQABAAAAHAEAABsBBQABAAAAJAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAALAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAADAAAAOAEAAEUBAwADAAAARAEAAFIBAwACAAAAAAAAAFMBAwADAAAASgEAAA6DDAADAAAAUAEAAIKEDAAGAAAAaA" +
            "EAAK+HAwAgAAAAmAEAAICkAgA1AwAA2AEAAAAAAAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAEAUAAPwGAADuCAAA7AHyAeoB" +
            "AwADAAMAQTMzMzMzwz8AAAAAAADAPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAzczMzMzEZEAAAAAAAGBGwAAAAAAAAAAAAQABAA" +
            "AABwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxMBCLGHCQAAAAYIAAABAI4jCQiwhwEAAQALCLCHAQAAADxHREFMTWV0YWRhdGE+CiAgPEl0ZW0g" +
            "bmFtZT0iYXJlYV9vZl91c2UiPk5aR0QyMDAwIGRlZm9ybWF0aW9uIG1vZGVsPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRJU1BMQUNFTUVOVF9UWV" +
            "BFIj4zRDwvSXRlbT4KICA8SXRlbSBuYW1lPSJncmlkX25hbWUiPnBhdGNoX3NpXzIwMDMwODIxX2dyaWRfc2lfTDE8L0l0ZW0+CiAgPEl0ZW0g" +
            "bmFtZT0ibnVtYmVyX29mX25lc3RlZF9ncmlkcyI+MTwvSXRlbT4KICA8SXRlbSBuYW1lPSJyZWNvbW1lbmRlZF9pbnRlcnBvbGF0aW9uX21ldG" +
            "hvZCI+YmlsaW5lYXI8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVFlQRSI+REVGT1JNQVRJT05fTU9ERUw8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5D" +
            "RVJUQUlOVFlfVFlQRSI+Tk9ORTwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIwIiByb2xlPSJ1bml0dHlwZSI+bWV0cm" +
            "U8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMCIgcm9sZT0iZGVzY3JpcHRpb24iPmVhc3Rfb2Zmc2V0PC9JdGVt" +
            "PgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjEiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPSJERV" +
            "NDUklQVElPTiIgc2FtcGxlPSIxIiByb2xlPSJkZXNjcmlwdGlvbiI+bm9ydGhfb2Zmc2V0PC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBF" +
            "IiBzYW1wbGU9IjIiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxlPSIyIiByb2" +
            "xlPSJkZXNjcmlwdGlvbiI+dmVydGljYWxfb2Zmc2V0PC9JdGVtPgo8L0dEQUxNZXRhZGF0YT4AAAAAeJzbw8DIwPC/nrGe0YUBBFYFq4h8WeUs" +
            "ezFwNZj/yP7yi+SZj69d+LAezJ+esVkk2dD+Z8ZdTTB/DyOIrGdoYHQG86/6W2syb948yS7mMZh/nlkteYvwxswDyg/B/NUcBV8F9rEX619cgK" +
            "S/oZ6RAaL/l7+3uSrHFDWmb2FgPuv+JKcT1fHd+S+FwXyR48reZn2HpRi03oD5exmAHvhf38j4H6KfOSo4oShQnUHlFgeYP6HU1ajVv+3Mm5Mr" +
            "wXznZ73nPWwOTWY+eQ1mPyPDP0agGRD9b6LCk0M7mnex3GYH8186Bk9fPWvWpNmyh8H8xRVLrL7L7N+7f5I6wv3/QQRE/4YoKwdGycP5/I/swX" +
            "wvobrbfwSj66b6NYH52wxW+a7wfG/77rIrRD+YBEUCRH+IxR+LK9tWZmj+rQfzmdL7u8Unf7N7GJYB5ns/Md7gknDY6VQuH5i/G+R9RpABEP1n" +
            "byfw3xFsTDLguQvmK/iaC4tMU6tRPCECcd8h3kN/98ySOdL/F6ofaj0DJP6Dma1Yf+pmJurJGIL5bO8t7IsmpHSb6DmC+YsXzdb1aLz7/oOJFZ" +
            "i/ixFmAET/2lhFHhHHYC8r1Qown/nN0TMrxazfB2fdAvNv3Zz9TPu+wJmdN0IZRsHAAwD1Ta4BeJyzYWBgZGBg+P+/wZUBBOySIuxdZN56Pp+7" +
            "HszfulG1/IKtiPr7Ok8wf3Nn9EkRjikTt+9/CebbQPQz1DG6gPkqeenhUb6/ZXOX3QPzL6kIz83aF7lJ3vosRL9pC1fWz++6gn0pYL41IwMI/m" +
            "v4D7H/ZFlF84TuNeGHrgqC+TdvnI8pXCQ+SchIBcy/3HHzmuJX1r6ORIh+SwZGJsZ/jQ0MDEfAfKEFjmbqk0/o/NlSCeafKeucd0X7R5pQzRow" +
            "/7uA+Z3GsKqJcTN5wfzdQNsZga5nYDgM5h9tbZ+xnu3l3GcrIe51tktwjl9et73wWhSYn6Nb8PIEp3DrY99SMH8P2PsNDDD9ktXVzakt9+KfHl" +
            "oI5rPtu17KdJVR+7vMLTD/bPVp1cdBFw+nsU6B6gf5vgmuXyzHO4J9cmHIj3PbwPz09Xfmfr/OlKh81wHM3yawkGtKidmqPXm1MPczMNQzwt3/" +
            "wcVfYk+wqQfnu0dgfsvWcPtzxx36pk1cDuYnfXs9yXRn7fzVmVD/A63/3wAyBBJ+2zylv0SnHHKR/iUB5t/Yn91x5JLNlfYPkWB+/tbAv0VnKr" +
            "PzZB5B9TMAnY/Q3yfLfOFyUp+XBGsEmH9P771PwS3xo28y7MH8UJNFeXXVUrfXy69mGAUDDwB3KL0BeJyzZQCDP80MLmAGn7e1qhz7vFcr5C+D" +
            "+YrHPZfE7/UqaT/JCOZPW2Gb5XU+sO7Q5zow3xaIGRn+/2+A6leKM7NWMyuc4s2UCObPOfMipdW7YN/BUgkwvyLFKerrgwDlZtUZMP0gg2uZGJ" +
            "zBfJ1EVyexvfsUJu34CObfNH8jdvt/TfOmQCEw/wWv4QO+1wpCN99wIfQz/q9ngOpXSQtL7sxSSfo48RCYn/nv/fZLK83v37y6Bcy/3q2w7lvo" +
            "zp2uSzWR3F/HCNPPFORp//zzueh9ky6C+Zf1n0ybl7Bv64RLG8H8luMBdsVHfs6V9P8E5tuAnd/AwPAf4v8VgRoKLeWCtvvXc4D5zlIsn3vmL4" +
            "wpmlsK5jeem/b09WGL1YWnM6H6/zMy1DMy/oeGnzSX5HWhNdzqV/dC5IOuPI/fOFHFnHOpJwMYTAtXuNWoaF4guB/MtWpkgIQgVP9v7Sff6ieH" +
            "Sj05BXH/inOVLSqP7r07Pi0OzG+aP2npmQ/1NQETBcD8XWC9wBhkcAXzJxyTkFExVWH7dMEQzNc9MWMXj+gUu9jGF2D+g9Qzdyp6TujZ3v0P5u" +
            "9mgAGIfkdJaWFBAc4/757Wg/l/npvfS0rSzfKregrm90c8nuHrd2GG+qRHDKNg4AEAKxS2AQ==",
        "piece3d.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwADAAAAFgEAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAwAAAB" +
            "oBBQABAAAAHAEAABsBBQABAAAAJAEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAALAEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAADAAAAOAEAAEUBAwADAAAARAEAAFIBAwACAAAAAAAAAFMBAwADAAAASgEAAA6DDAADAAAAUAEAAIKEDAAGAAAAaA" +
            "EAAK+HAwAQAAAAmAEAAICkAgD1AQAAuAEAAAAAAAAgACAAIAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAsAMAAEgEAADiBAAAmACaAJkA" +
            "AwADAAMAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJEAAAAAAAIBHQAAAAAAAAAAAAQABAA" +
            "AAAwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxM8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbWU9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9J" +
            "dGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBlIj5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPS" +
            "JERVNDUklQVElPTiIgc2FtcGxlPSIwIiByb2xlPSJkZXNjcmlwdGlvbiI+ZWFzdF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZ" +
            "UEUiIHNhbXBsZT0iMSIgcm9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjEiIH" +
            "JvbGU9ImRlc2NyaXB0aW9uIj5ub3J0aF9vZmZzZXQ8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5JVFRZUEUiIHNhbXBsZT0iMiIgcm9sZT0idW5p" +
            "dHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9IjIiIHJvbGU9ImRlc2NyaXB0aW9uIj52ZXJ0aW" +
            "NhbF9vZmZzZXQ8L0l0ZW0+CjwvR0RBTE1ldGFkYXRhPgAAAAB4nLNlYGBgOMwAB8qG+hKSPgj+dTXRyVOOI/hcr6pLSlcg+LZo+pkNDdUkYhF8" +
            "IXX1x1M0Efz8l69CSr4h+DaMqPqP+BsayuUi+LNvqqtv6kHwl4m9eqnrgqSfgRFFf3OSnaF+LYIv5FeuJvoOwc+/fOJV9UTc+pkXJBgazkbSf9" +
            "RaXX0Bkv7ZqS9f7WMYBaNgWAAA9MQrAXics2VgYGA4zAAHOoZaEpIeCD6H+p/Jk9cj+IavnpeWiiD4tmj6uQ0NlSQiEXxndfXTkwUR/GkvXx4s" +
            "TULwbRhR9V9xNzSUykTw/65QV59VjOB/ef/q5awNSPoZGFH0T04yN9SqRPBL/NzU/1xF8PdcXvTq+T/c+pUnhhsaTkbwrydxqavnI/hcfnYvX8" +
            "5gGAWjYFgAAPKPLgF4nLNlYGBgOMwAByaGahKSLgi+pfrjKZOnIfgRr0JKShsRfFs0/cKGhnKSIQh+ibr6pik/EPw9r17qlp5H8G0YUfU/tTPU" +
            "l0hF8BPK1UQnRyP4TideVZfI4ta/OMHQUK0Uwb9ura7+eC+Cz5X68lVIFpJ+BkYU/S4N/oaG3Qj+bIab6up2CP4yBrFXLwsZRsEoGBYAAHsKKg" +
            "E=",
        "stephz.tif" to "SUkqAAgAAAAWAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwACAAAAIAAgAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAgAAAB" +
            "oBBQABAAAAFgEAABsBBQABAAAAHgEAABwBAwABAAAAAgAAACgBAwABAAAAAQAAADEBAgAMAAAAJgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAA" +
            "AEMBBAABAAAAEAAAAEQBBAACAAAAMgEAAEUBAwACAAAAnQCcAFIBAwABAAAAAAAAAFMBAwACAAAAAwADAA6DDAADAAAAOgEAAIKEDAAGAAAAUg" +
            "EAAK+HAwAQAAAAggEAAICkAgBlAQAAogEAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAEAMAAK0DAAAAAAAAAADgPwAAAAAAAOA/" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAkQAAAAAAAgEdAAAAAAAAAAAABAAEAAAADAAAEAAABAAIAAQQAAAEAAgAACA" +
            "AAAQBfEzxHREFMTWV0YWRhdGE+CiAgPEl0ZW0gbmFtZT0iVFlQRSI+REVGT1JNQVRJT05fTU9ERUw8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iVU5J" +
            "VFRZUEUiIHNhbXBsZT0iMCIgcm9sZT0idW5pdHR5cGUiPm1ldHJlPC9JdGVtPgogIDxJdGVtIG5hbWU9IkRFU0NSSVBUSU9OIiBzYW1wbGU9Ij" +
            "AiIHJvbGU9ImRlc2NyaXB0aW9uIj5lYXN0X29mZnNldDwvSXRlbT4KICA8SXRlbSBuYW1lPSJVTklUVFlQRSIgc2FtcGxlPSIxIiByb2xlPSJ1" +
            "bml0dHlwZSI+bWV0cmU8L0l0ZW0+CiAgPEl0ZW0gbmFtZT0iREVTQ1JJUFRJT04iIHNhbXBsZT0iMSIgcm9sZT0iZGVzY3JpcHRpb24iPm5vcn" +
            "RoX29mZnNldDwvSXRlbT4KPC9HREFMTWV0YWRhdGE+AAAAAAAAAAAAAHics2FkYGA4zAAHX7VUVeUqEfxDf+7e3XwVwe9/oa+v+w/Bt0HTf8RZ" +
            "VUW1G8GfPeHu3bt2CP6yGH19/UIk/QyMKPone5mpqi5G8Et2u969dxHB3xO/0ED/KbJ+BkZk/S4ZnlqqexD82bm7/txNRfCXdce90I9C8K0ZUf" +
            "Uf2ejvrHoFSb/6zQl3fyDpfykeo3+eYRSMgmEBANmsMwF4nLNlYGBgOMwAB4wqqqrSZQg+2927dxcgyavq6+vv70fwbRhR9V+wVVVVaUXwn2bd" +
            "u3tXEsFPqNfXN5iMpJ+BEUX/fC8DVdW5CP6+XYp3765F8Mvjjurrc+DWHxvtqaK6DcHXV9p6964Dgi990VJfvxbBt2ZkYETW/3WSp63qOQT/UO" +
            "aurHuXEfz+4rh6/U8Mo2AUDAsAAMLULQE=",
        "velv.tif" to "SUkqAAgAAAAUAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAIAAAAAMBAwABAAAACAAAAAYBAwABAAAAAQAAABUBAwABAAAAAQAAAB" +
            "oBBQABAAAA/gAAABsBBQABAAAABgEAACgBAwABAAAAAQAAADEBAgAMAAAADgEAAD0BAwABAAAAAwAAAEIBBAABAAAAEAAAAEMBBAABAAAAEAAA" +
            "AEQBBAABAAAAYAIAAEUBBAABAAAAlgAAAFMBAwABAAAAAwAAAA6DDAADAAAAGgEAAIKEDAAGAAAAMgEAAK+HAwAQAAAAYgEAAICkAgDcAAAAgg" +
            "EAAAAAAAABAAAAAQAAAAEAAAABAAAAdGlmZmZpbGUucHkAAAAAAAAA4D8AAAAAAADgPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAJEAAAAAAAIBHQAAAAAAAAAAAAQABAAAAAwAABAAAAQACAAEEAAABAAIAAAgAAAEAXxM8R0RBTE1ldGFkYXRhPgogIDxJdGVtIG5hbW" +
            "U9IlRZUEUiPkRFRk9STUFUSU9OX01PREVMPC9JdGVtPgogIDxJdGVtIG5hbWU9IlVOSVRUWVBFIiBzYW1wbGU9IjAiIHJvbGU9InVuaXR0eXBl" +
            "Ij5tZXRyZTwvSXRlbT4KICA8SXRlbSBuYW1lPSJERVNDUklQVElPTiIgc2FtcGxlPSIwIiByb2xlPSJkZXNjcmlwdGlvbiI+dmVydGljYWxfb2" +
            "Zmc2V0PC9JdGVtPgo8L0dEQUxNZXRhZGF0YT4AAAB4nLNlYGBgOMwABz6WcvLy8gj+maCdO3bsRPDPvg4KCgpC8G3R9Cvb6cnLmSD41wtEd+xA" +
            "4nMtqQ4KMkbwbRhR9X91tlWR90DwD/UXXt+xHsHvj13MHSSCW//iHFtLuVgE/3prQdBOTQSfS37J66BvSPoZGFHdvzLcTq8QSf9X7gLRJUj6D9" +
            "suqb7OMApGwbAAAJCtKwE=",
        )
    }
}
