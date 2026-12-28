/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerListUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The typed column keys, the column store and the operations borrowed from Kotlin DataFrame. */
class KotlinDataFrameStyleTest {
    private val name by column<String?>()
    private val city by column<String?>()
    private val price by column<Double?>()
    private val count by column<Int?>()

    private fun sample(): ColumnStoreDataFrame<Int, String> =
        ColumnStoreBuilder("name" to String::class, "city" to String::class, "price" to Double::class, "count" to Int::class)
            .addRow("a", "Zurich", 3.0, 1)
            .addRow("b", "Bern", null, 2)
            .addRow("c", "Zurich", 1.0, null)
            .addRow("d", "Basel", 2.0, 4)
            .addRow("a", "Zurich", 3.0, 1)
            .build()

    // ---- typed keys

    @Test
    fun typedKeys() {
        val df = sample()
        assertEquals("price", price.key)
        assertEquals(3.0, df[0, price])
        assertNull(df[1, price])
        assertEquals("b", df[1, name])
        assertEquals(listOf(3.0, null, 1.0, 2.0, 3.0), df[price].toList())
        assertTrue(price in df)
        assertTrue(ColumnKey.of<String, Double?>("nope") !in df)
        assertContentEquals(doubleArrayOf(1.0, 2.0, Double.NaN, 4.0, 1.0), df[count].toDoubleArray())
    }

    @Test
    fun typedKeysConvertNumbersAndRejectOthers() {
        val df = sample()
        val countAsLong = ColumnKey.of<String, Long?>("count")
        assertEquals(4L, df[3, countAsLong])
        val nameAsDouble = ColumnKey.of<String, Double?>("name")
        val e = assertFailsWith<IllegalStateException> { df[0, nameAsDouble] }
        assertTrue(e.message!!.contains("name"), e.message)
    }

    @Test
    fun dataRows() {
        val df = sample()
        val names = mutableListOf<String?>()
        df.forEachRow { names += it[name] }
        assertEquals<List<String?>>(listOf("a", "b", "c", "d", "a"), names)
        assertEquals(listOf(0, 1, 2, 3, 4), df.dataRows().map { it.index }.toList())
    }

    // ---- column store

    @Test
    fun columnRepresentations() {
        val df = sample()
        assertIs<DoubleColumn>(df.dataColumn("price"))
        assertIs<IntColumn>(df.dataColumn("count"))
        // 3 distinct cities in 5 rows: a dictionary
        val cities = assertIs<DictionaryColumn<*>>(df.dataColumn("city"))
        assertEquals(listOf("Zurich", "Bern", "Basel"), cities.dictionary)
        assertEquals(Double::class, df.getColumnClass("price"))
        assertEquals(5, df.rowCount)

        assertIs<LongColumn>(dataColumnOf(1L, null, 3L))
        assertIs<BooleanColumn>(dataColumnOf(true, null))
        assertEquals(listOf(true, null), dataColumnOf(true, null).toList())
        // a number of another class is converted, another value fails
        assertEquals(listOf(1.0, 2.0), dataColumnOf(Double::class, listOf(1, 2L)).toList())
        assertFailsWith<IllegalArgumentException> { dataColumnOf(Double::class, listOf("x")) }
    }

    @Test
    fun nullMaskBeyondOneWord() {
        val values = (0 until 200).map { if (it % 7 == 0) null else it.toDouble() }
        val column = dataColumnOf(Double::class, values)
        assertEquals(values, column.toList())
        assertEquals(values.slice(listOf(199, 63, 64, 0)), column.slice(intArrayOf(199, 63, 64, 0)).toList())
    }

    @Test
    fun readDoublesUnboxed() {
        val df = sample()
        val into = DoubleArray(3)
        assertTrue(df.readDoubles("price", 1, 4, into))
        assertContentEquals(doubleArrayOf(Double.NaN, 1.0, 2.0), into)
        // strings cannot be read as doubles: the generic reader gives NaN
        assertEquals(false, df.readDoubles("name", 0, 3, into))
        df.readColumnAsDoubles("name", 0, 3, into)
        assertTrue(into.all { it.isNaN() })
    }

    @Test
    fun toColumnStoreCopiesAnyDataFrame() {
        val list = listOf("x" to 1.5, "y" to 2.5).toDataFrame {
            column("key") { it.first }
            column("value") { it.second }
        }
        val store = list.toColumnStore()
        assertEquals(listOf("key", "value"), store.columns().toList())
        assertIs<DoubleColumn>(store.dataColumn("value"))
        assertEquals(2.5, store.getValueAt(1, "value"))
        // a view of a store copied again
        val copy = sample().filter { it[city] == "Zurich" }.toColumnStore()
        assertEquals(listOf("a", "c", "a"), copy[name].toList())
    }

    // ---- operations

    @Test
    fun selectAndRemove() {
        val df = sample()
        assertEquals(listOf("price", "name"), df.select("price", "name").columns().toList())
        assertEquals(listOf("name", "price", "count"), df.select { cols("name") and colsOf<Double>() and colsOf<Int>() }.columns().toList())
        assertEquals(listOf("price", "count"), df.select { numeric() }.columns().toList())
        assertEquals(listOf("name", "city"), df.remove { numeric() }.columns().toList())
        assertEquals(listOf("city", "count"), df.remove("name", "price").columns().toList())
        assertEquals(listOf("name", "city", "count"), df.select { all() except cols("price") }.columns().toList())
        assertFailsWith<IllegalArgumentException> { df.select("nope") }
        assertEquals("Bern", df.select("city")[1, city])
    }

    @Test
    fun rename() {
        val df = sample().rename("price" to "cost")
        assertEquals(listOf("name", "city", "cost", "count"), df.columns().toList())
        assertEquals(1.0, df.getValueAt(2, "cost"))
        assertEquals(Double::class, df.getColumnClass("cost"))
        assertFailsWith<IllegalArgumentException> { sample().rename("price" to "name").columns() }
    }

    @Test
    fun filterTakeDrop() {
        val df = sample()
        val zurich = df.filter { it[city] == "Zurich" }
        assertEquals(listOf(0, 2, 4), zurich.rows().toList())
        // a filter of a filter keeps the row keys of the original
        assertEquals(listOf(2), zurich.filter { it[price] == 1.0 }.rows().toList())
        assertEquals(listOf(0, 1), df.take(2).rows().toList())
        assertEquals(listOf(0, 1, 2, 3, 4), df.take(10).rows().toList())
        assertEquals(listOf(3, 4), df.takeLast(2).rows().toList())
        assertEquals(listOf(2, 3, 4), df.drop(2).rows().toList())
        assertEquals(listOf(0, 1, 2), df.dropLast(2).rows().toList())
        assertEquals(0, df.drop(10).rowCount)
        assertEquals(listOf(0, 2), zurich.take(2).rows().toList())
    }

    @Test
    fun sortAndDistinct() {
        val df = sample()
        // nulls last, a stable sort
        assertEquals(listOf(2, 3, 0, 4, 1), df.sortBy("price").rows().toList())
        assertEquals(listOf(0, 4, 3, 2, 1), df.sortByDescending("price").rows().toList())
        assertEquals(listOf("Basel", "Bern", "Zurich", "Zurich", "Zurich"), df.sortBy("city", "name")[city].toList())
        assertEquals(listOf("a", "a", "c"), df.sortBy("city", "name").takeLast(3)[name].toList())
        assertEquals(listOf(0, 1, 2, 3), df.distinct().rows().toList())
        assertEquals(listOf(0, 1, 3), df.distinct("city").rows().toList())
    }

    @Test
    fun addComputedColumn() {
        val df = sample().add("total") { row -> row[price]?.let { p -> row[count]?.let { p * it } } }
        assertEquals(listOf("name", "city", "price", "count", "total"), df.columns().toList())
        assertEquals(Double::class, df.getColumnClass("total"))
        assertEquals(listOf(3.0, null, null, 8.0, 3.0), df.rows().map { df.getValueAt(it, "total") })
        val label by column<String>()
        val labelled = sample().add(label) { "${it[name]}@${it[city]}" }
        assertEquals("b@Bern", labelled[1, label])
    }

    @Test
    fun concat() {
        val a = columnStoreOf("x" to intColumnOf(1, 2), "y" to dataColumnOf("p", "q"))
        val b = columnStoreOf("x" to doubleColumnOf(3.0), "z" to intColumnOf(9))
        val empty = columnStoreOf("x" to intColumnOf())
        val df = a.concat(empty, b)
        assertEquals(listOf("x", "y", "z"), df.columns().toList())
        assertEquals(3, df.rowCount)
        assertEquals(listOf(1, 2, 3.0), df.rows().map { df.getValueAt(it, "x") })
        assertEquals(listOf("p", "q", null), df.rows().map { df.getValueAt(it, "y") })
        assertEquals(listOf(null, null, 9), df.rows().map { df.getValueAt(it, "z") })
        assertEquals(Any::class, df.getColumnClass("x"))
        assertEquals(Int::class, df.getColumnClass("z"))
    }

    @Test
    fun joins() {
        val people = sample()
        val cantons = columnStoreOf(
            "city" to dataColumnOf("Zurich", "Bern", "Geneva", "Zurich"),
            "canton" to dataColumnOf("ZH", "BE", "GE", "ZH2"),
        )
        val inner = people.innerJoin(cantons, "city")
        assertEquals(listOf("name", "city", "price", "count", "canton"), inner.columns().toList())
        // 3 Zurich rows x 2 + Bern
        assertEquals(7, inner.rowCount)
        assertEquals(listOf("a", "a", "b", "c", "c", "a", "a"), inner.rows().map { inner.getValueAt(it, "name") })
        assertEquals(listOf("ZH", "ZH2", "BE", "ZH", "ZH2", "ZH", "ZH2"), inner.rows().map { inner.getValueAt(it, "canton") })

        val left = people.leftJoin(cantons, "city")
        assertEquals(8, left.rowCount)
        assertEquals(listOf("d"), left.filter { it["canton"] == null }.rows().map { left.getValueAt(it, "name") })

        val prices = columnStoreOf("name" to dataColumnOf("a", "b"), "price" to doubleColumnOf(10.0, 20.0))
        assertFailsWith<IllegalArgumentException> { people.innerJoin(prices, "name").columns() }
        val joined = people.innerJoin(prices, "name", onCollision = { "$it.right" })
        assertEquals(listOf(3.0, null, 3.0), joined[price].toList())
        assertEquals(listOf(10.0, 20.0, 10.0), joined[ColumnKey.of<String, Double?>("price.right")].toList())
    }

    @Test
    fun viewsFollowChanges() {
        val source = AppendableDataFrame(listOf("v" to Int::class))
        source.append(listOf(listOf(3), listOf(1)))
        val sorted = source.sortBy("v")
        val big = source.filter { (it["v"] as Int) > 1 }
        val joined = source.innerJoin(source.rename("v" to "w").add("v") { it["w"] }, "v")
        assertEquals(listOf(1, 3), sorted.rows().map { sorted.getValueAt(it, "v") })
        assertEquals(1, big.rowCount)
        var events = 0
        sorted.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                events++
            }
        })
        source.append(listOf(listOf(2)))
        assertTrue(events > 0)
        assertEquals(listOf(1, 2, 3), sorted.rows().map { sorted.getValueAt(it, "v") })
        assertEquals(2, big.rowCount)
        assertEquals(3, joined.rowCount)
    }

    // ---- indexes (fixed with these operations)

    @Test
    fun indexHeadTailKeep() {
        val range = IntegerRangeUniqueIndex(10, 14)
        assertEquals(listOf(10, 11), range.head(2).keys().toList())
        assertEquals(listOf(13, 14), range.tail(2).keys().toList())
        val list = range.keepAddresses(intArrayOf(4, 1))
        assertEquals(listOf(14, 11), list.keys().toList())
        assertEquals(listOf(11), list.keepAddresses(intArrayOf(1)).keys().toList())
        assertEquals(listOf(11), IntegerListUniqueIndex(intArrayOf(14, 11)).tail(1).keys().toList())
        val keys = DefaultUniqueIndex("a", "b", "c")
        val tail = keys.tail(2)
        assertEquals(listOf("b", "c"), tail.keys().toList())
        assertEquals(0, tail.getAddress("b"))
    }
}
