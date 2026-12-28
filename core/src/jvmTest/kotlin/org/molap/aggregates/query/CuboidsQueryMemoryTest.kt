/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.aggregates.cube.InMemoryCube
import org.molap.dataframe.DataFrame
import org.molap.dataframe.IntColumn
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.getSum
import java.lang.ref.WeakReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class CuboidsQueryMemoryTest {
    /** The query on cuboids that follows the data is not kept by them, nor is its data frame, or a query made from it. */
    @Test
    fun collectedWhenNoLongerUsed() {
        val table = MutableColumnStoreDataFrame(columnStoreOf("a" to IntColumn(intArrayOf(1, 1, 2)), "v" to IntColumn(intArrayOf(1, 2, 3))))
        val sum = table.getSum("v")!!
        @Suppress("UNCHECKED_CAST")
        val cube = InMemoryCube(table as DataFrame<Any?, Any?, Any?>).query(sum)
        val groups = cube.drillDown("a")
        fun made(): List<WeakReference<Any>> {
            val query = cube.on(groups.cuboid!!, cube.cuboid!!)
            val made = listOf(query, query.order(sum), query.drillDown("v"), query.asDataFrame(true)!!)
            table.setValueAt(0, "a", 3)
            assertEquals(4, query.groups!!.size)
            return made.map { WeakReference(it) }
        }
        val made = made()
        for (i in 0 until 100) {
            if (made.all { it.get() == null }) break
            System.gc()
            Thread.sleep(10)
        }
        assertEquals(listOf<Any?>(null, null, null, null), made.map { it.get() })
        // and is told while it is used
        val used = cube.on(groups.cuboid!!)
        assertEquals(3, used.groups!!.size)
        System.gc()
        table.setValueAt(0, "a", 2)
        assertEquals(2, used.groups!!.size)
        assertNotNull(used)
    }
}
