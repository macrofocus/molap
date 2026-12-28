/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.DefaultUniqueIndex
import org.molap.series.DefaultSeries
import kotlin.test.Test

class DataFrameTest {
    @Test
    fun simple() {
        val rows = DefaultUniqueIndex(1, 2, 3, 4, 5)
        val columns = DefaultUniqueIndex("v1", "v2")
        val series = arrayOf(
            DefaultSeries(arrayOf(1, 2, 3, 4, 5)).reindex(rows),
            DefaultSeries(arrayOf(1, 2, 3, 4, 5)).reindex(rows)
        )

        val dataFrame = IndexedDataFrame(rows, columns, series)
    }
}