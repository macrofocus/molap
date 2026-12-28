/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import org.molap.dataframe.DataFrame
import org.molap.dataframe.JsonDataFrame
import org.molap.dataframe.readValues
import kotlin.test.Test
import kotlin.test.assertEquals

/** The two layouts of the rows in a JSON file: an array of records threw a ClassCastException when read from a stream. */
class ReadJsonJvmTest {
    @Test
    fun anArrayOrAnObjectWithData() {
        val rows = """[{"name": "Zürich", "n": 1}, {"name": "Bern", "n": 2}]"""
        for (text in listOf(rows, """{"data": $rows}""")) {
            val frames = listOf(DataFrame.readJson(text), DataFrame.readJson(text.byteInputStream()), JsonDataFrame(text), JsonDataFrame.fromInputStream(text.byteInputStream()))
            for (frame in frames) assertEquals(listOf<Any?>("Zürich", "Bern"), frame.readValues("name").toList())
        }
    }
}
