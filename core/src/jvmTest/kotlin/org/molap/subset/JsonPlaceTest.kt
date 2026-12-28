/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.DataFrame
import org.molap.json.readJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The values of the JSON tree within an array have the text of their JSON, not their class and address. */
class JsonPlaceTest {
    @Test
    fun objectsInArrays() {
        val long = List(300) { it }.joinToString()
        val frame = DataFrame.readJson("""[{"v":[{"k":1},"t"]},{"v":[{"k":1},"t"]},{"v":[{"k":2}]},{"v":[{"k":[$long]}]}]""")
        val places = frame.rows().map { RangeOrder.placeOf(frame.getValueAt(it, "v")) }.toList()
        assertEquals("{\"k\":1}, t", places[0].toString())
        assertEquals(places[0], places[1])
        assertEquals("{\"k\":2}", places[2].toString())
        assertNull(places[3], "Its elements counted")
    }
}
