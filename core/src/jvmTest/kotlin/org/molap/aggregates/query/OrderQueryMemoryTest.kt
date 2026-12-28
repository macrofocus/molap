/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import com.sun.management.ThreadMXBean
import org.molap.aggregates.cube.InMemoryCube
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.getSum
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OrderQueryMemoryTest {
    /** Nothing is kept for the aggregations that are not compared: a pivot may have thousands of columns. */
    @Test
    fun onlyTheValuesComparedTakeMemory() {
        val groups = 1_000
        val df = columnStoreOf("a" to IntColumn(IntArray(groups) { it }), "v" to DoubleColumn(DoubleArray(groups) { (it * 7919 % groups).toDouble() }))
        val sum = df.getSum("v")!!
        @Suppress("UNCHECKED_CAST")
        val query = InMemoryCube(df as DataFrame<Any?, Any?, Any?>).query(*Array(2_000) { sum }).drillDown("a")
        assertEquals(groups, query.order(sum).groups!!.size) // the sums computed, and kept by the cube
        val ordered = query.order()
        val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val before = threads.currentThreadAllocatedBytes
        assertEquals(groups, ordered.groups!!.size)
        val allocated = threads.currentThreadAllocatedBytes - before
        // a slot for each of the 2,000 aggregations of each group: 10 MB
        assertTrue(allocated < 2_000_000, "$allocated bytes")
    }
}
