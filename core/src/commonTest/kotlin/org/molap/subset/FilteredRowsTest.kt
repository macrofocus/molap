/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.filter.SimpleIndexFilter
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import kotlin.test.Test
import kotlin.test.assertEquals

/** The rows a [SubsetDataFrame] leaves out one by one, on behalf of sources that do not undo each other's filtering. */
class FilteredRowsTest {
    private fun subset() = SubsetDataFrame(columnStoreOf("x" to dataColumnOf(Int::class, List(10) { it })), SimpleIndexFilter<Int>(), null)

    @Test
    fun sourcesFilterRowsIndependently() {
        val subset = subset()
        val selection = Any()
        val search = Any()
        subset.filterRows(listOf(1, 2), selection)
        subset.filterRows(listOf(3), selection)
        assertEquals((0 until 10).toList() - setOf(1, 2, 3), subset.rows().toList())

        subset.setFilteredRows(listOf(3, 4, 5), search)
        assertEquals((0 until 10).toList() - setOf(1, 2, 3, 4, 5), subset.rows().toList())
        subset.setFilteredRows(listOf(5, 6), search)
        assertEquals((0 until 10).toList() - setOf(1, 2, 3, 5, 6), subset.rows().toList(), "4 back, 3 still left out by the selection")

        subset.clearFilteredRows(selection)
        assertEquals((0 until 10).toList() - setOf(5, 6), subset.rows().toList())
        subset.clearFilteredRows(search)
        assertEquals((0 until 10).toList(), subset.rows().toList())
    }
}
