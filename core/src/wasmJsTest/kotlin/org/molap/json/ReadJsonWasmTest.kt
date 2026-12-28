/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import org.molap.dataframe.DataFrame
import kotlin.test.Test
import kotlin.test.assertEquals

class ReadJsonWasmTest {
    @Test
    fun readJson() {
        val dataFrame = DataFrame.readJson("""[{"a": "x", "b": 1}, {"a": "y", "b": 2.5}]""")
        assertEquals(2, dataFrame.rowCount)
        assertEquals(String::class, dataFrame.getColumnClass("a"))
        assertEquals(Double::class, dataFrame.getColumnClass("b"))
        assertEquals(2.5, dataFrame.getValueAt(1, "b"))
    }
}
