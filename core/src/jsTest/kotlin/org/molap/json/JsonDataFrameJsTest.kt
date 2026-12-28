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

class JsonDataFrameJsTest {
    /** An object in a cell is its JSON, not "[object Object]", as the class of the column, a text, says. */
    @Test
    fun objectsAsJson() {
        val rows = """[{"o": {"a": 1, "b": ["x"]}}, {"o": null}, {"o": [{"c": 2}]}]"""
        for (frame in listOf(DataFrame.readJson(rows), JsonDataFrame(rows), JsonDataFrame("""{"data": $rows}"""))) {
            val values = frame.readValues("o")
            assertEquals("""{"a":1,"b":["x"]}""", values[0])
            assertEquals(null, values[1])
            assertEquals(listOf<Any?>("""{"c":2}"""), (values[2] as Array<*>).toList())
        }
    }
}
