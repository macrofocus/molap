/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.aggregates.cube.Group
import org.molap.aggregates.cube.GroupFactory
import org.molap.aggregates.cube.InMemoryCube
import org.molap.dataframe.DataFrame
import org.molap.dataframe.IntColumn
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.getSum
import org.molap.exporter.DelimitedDataFrameWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

/** The cube groups the arrays of a column by their elements: each array was a group of its own. */
class ArrayCubeTest {
    private val df = columnStoreOf(
        "v" to dataColumnOf(Any::class, listOf(intArrayOf(1, 2), intArrayOf(3), intArrayOf(1, 2), null, listOf(1, 2), intArrayOf(3))),
        "k" to dataColumnOf(String::class, listOf("a", "a", "b", "b", "b", "a")),
        "n" to IntColumn(intArrayOf(1, 2, 4, 8, 16, 32)),
    )
    private val sum = df.getSum("n")!!

    @Suppress("UNCHECKED_CAST")
    private fun query() = InMemoryCube(df as DataFrame<Any?, Any?, Any?>).query(sum)

    private fun Query.read(): Map<String, List<Any?>> = groups!!.associate { group ->
        (group as Group).path.joinToString("/") { if (it == null) "null" else if (it is List<*>) "list" else DelimitedDataFrameWriter.valueToString(it) } to
            aggregations.map { (getValue(group, it) as Number?)?.toInt() }
    }

    @Test
    fun byTheirElements() {
        val expected = mapOf("[1, 2]" to listOf<Any?>(5), "[3]" to listOf<Any?>(34), "null" to listOf<Any?>(8), "list" to listOf<Any?>(16))
        assertEquals(expected, query().drillDown("v").read())
        assertEquals(4, query().drillDown("v").groups!!.size)
        assertEquals(mapOf("a/[1, 2]" to listOf<Any?>(1), "a/[3]" to listOf<Any?>(34), "b/[1, 2]" to listOf<Any?>(4), "b/null" to listOf<Any?>(8), "b/list" to listOf<Any?>(16)),
            query().drillDown("k", "v").read())
    }

    /** Another array of the same elements is found. */
    @Test
    fun diced() {
        assertEquals(mapOf("[1, 2]" to listOf<Any?>(5)), query().drillDown("v").dice(setOf(intArrayOf(1, 2))).read())
        assertEquals(mapOf("[3]" to listOf<Any?>(34), "null" to listOf<Any?>(8)), query().drillDown("v").dice(setOf(intArrayOf(3), null)).read())
    }

    /** One column for each, named by its elements. */
    @Test
    fun pivoted() {
        val pivot = query().drillDown("k", "v").pivot(sum)
        val names = pivot.aggregations.map { it.toString() }
        assertEquals(4, names.size, "$names")
        assertEquals(2, names.count { it == "[1, 2]" } , "$names")
        val first = pivot.groups!!.first() as Group
        assertEquals(listOf(1, 34), pivot.aggregations.mapNotNull { (pivot.getValue(first, it) as Number?)?.toInt() }.filter { it != 0 })
    }

    @Test
    fun groups() {
        val root = GroupFactory.createRoot()
        assertSame(root.drillDown(intArrayOf(1)), root.drillDown(intArrayOf(1)))
        assertNotEquals(root.drillDown(intArrayOf(1)), root.drillDown(listOf(1)))
        assertEquals(true, GroupFactory.create(intArrayOf(1), "a").startsWith(GroupFactory.create(intArrayOf(1))))
    }
}
