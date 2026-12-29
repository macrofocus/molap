/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.FixedOffsetTimeZone
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.UtcOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * The operations of Kotlin DataFrame added last: sorting column by column, joins with a condition, replace,
 * inferType, pivotMatches, the rows one by one, the rows of groups (first, last, minBy, maxBy, sortByKey, sortByCount,
 * sortBy within groups, cumSum), the statistics of a row (rowSum, rowMean…, rowPercentile) and the conversions of dates
 * and times in a time zone (convert…toInstant(zone)…).
 */
class FurtherOperationsTest {
    private fun people(): ColumnStoreDataFrame<Int, String> =
        ColumnStoreBuilder("name" to String::class, "city" to String::class, "price" to Double::class, "count" to Int::class)
            .addRow("a", "Zurich", 3.0, 1)
            .addRow("b", "Bern", null, 2)
            .addRow("c", "Zurich", 1.0, null)
            .addRow("d", "Basel", 2.0, 4)
            .addRow("e", null, Double.NaN, 5)
            .build()

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    private fun <C> cells(df: DataFrame<*, C, *>, column: C): List<Any?> {
        @Suppress("UNCHECKED_CAST")
        val frame = df as DataFrame<Any?, C, *>
        return frame.rows().map { frame.getValueAt(it, column) }
    }

    // ---- sorting

    @Test
    fun sortsColumnByColumn() {
        val df = people()
        assertEquals(listOf("d", "b", "a", "c", "e"), values(df.sortBy { "city".asc() and "price".desc() }, "name"))
        assertEquals(listOf("c", "a", "b", "d", "e"), values(df.sortBy { "count".nullsFirst() }, "name"))
        assertEquals(listOf("e", "d", "b", "a", "c"), values(df.sortBy { "count".desc() }, "name"))
        assertEquals(listOf("c", "e", "d", "b", "a"), values(df.sortBy { "count".desc().nullsFirst() }, "name"))
        assertEquals(listOf("a", "c", "b", "d", "e"), values(df.sortBy { "city".desc() and "name".asc() }, "name"))
        val count = ColumnKey.of<String, Int>("count")
        assertEquals(listOf("a", "b", "d", "e", "c"), values(df.sortBy { count.asc() }, "name"))
        assertEquals(values(df.sortBy { "city".asc() and "price".desc() }, "name"), cells(df.sortBy { "city".asc() and "price".desc() }, "name"))
    }

    // ---- joins with a condition

    private fun events() = columnStoreOf("time" to doubleColumnOf(1.0, 5.0, 12.0, 25.0), "what" to dataColumnOf("x", "y", "z", "w"))

    private fun periods() = columnStoreOf(
        "start" to doubleColumnOf(0.0, 10.0, 30.0),
        "end" to doubleColumnOf(10.0, 20.0, 40.0),
        "label" to dataColumnOf("p1", "p2", "p3"),
    )

    private val within: (DataRow<*, String>, DataRow<*, String>) -> Boolean =
        { e, p -> e.double("time") >= p.double("start") && e.double("time") < p.double("end") }

    @Test
    fun joinsWithACondition() {
        val inner = events().joinWith(periods(), condition = within)
        assertEquals(listOf("time", "what", "start", "end", "label"), inner.columns().toList())
        assertEquals(listOf("x", "y", "z"), values(inner, "what"))
        assertEquals(listOf("p1", "p1", "p2"), values(inner, "label"))
        assertEquals(listOf("p1", "p1", "p2"), cells(inner, "label"))

        val left = events().joinWith(periods(), JoinType.LEFT, condition = within)
        assertEquals(listOf("p1", "p1", "p2", null), values(left, "label"))
        val right = events().joinWith(periods(), JoinType.RIGHT, condition = within)
        assertEquals(listOf("x", "y", "z", null), values(right, "what"))
        assertEquals(listOf("p1", "p1", "p2", "p3"), values(right, "label"))
        val full = events().joinWith(periods(), JoinType.FULL, condition = within)
        assertEquals(listOf("x", "y", "z", "w", null), values(full, "what"))
        assertEquals(values(left, "label"), values(events().leftJoinWith(periods(), condition = within), "label"))
        assertEquals(values(full, "label"), values(events().fullJoinWith(periods(), condition = within), "label"))
        assertEquals(values(right, "what"), values(events().rightJoinWith(periods(), condition = within), "what"))
        assertEquals(values(inner, "what"), values(events().innerJoinWith(periods(), condition = within), "what"))
        assertEquals(listOf("p1", "p1", "p2", null, "p3"), cells(full, "label"))

        // a pair of rows for every match, the columns of both kept (a key in both renamed)
        val a = columnStoreOf("k" to intColumnOf(1, 2, 3))
        val b = columnStoreOf("k" to intColumnOf(2, 3, 4))
        val smaller = a.joinWith(b, onCollision = { "${it}2" }) { x, y -> (x["k"] as Int) < (y["k"] as Int) }
        assertEquals(listOf(1, 1, 1, 2, 2, 3), values(smaller, "k"))
        assertEquals(listOf(2, 3, 4, 3, 4, 4), values(smaller, "k2"))
        assertFailsWith<IllegalArgumentException> { a.joinWith(b) { _, _ -> true }.columns() }

        assertEquals(listOf("x", "y", "z"), values(events().filterJoinWith(periods(), within), "what"))
        assertEquals(listOf("w"), values(events().excludeJoinWith(periods(), within), "what"))
    }

    @Test
    fun conditionJoinsFollowTheirSources() {
        val periods = MutableColumnStoreDataFrame(periods())
        val joined = events().joinWith(periods, condition = within)
        assertEquals(3, joined.rowCount)
        periods.setValueAt(2, "start", 20.0)
        assertEquals(listOf("x", "y", "z", "w"), values(joined, "what"))
        assertEquals("p3", joined.getValueAt(3, "label"))
    }

    // ---- replace, inferType

    @Test
    fun replacesAColumnInItsPlace() {
        val df = people()
        val replaced = df.replace("price").with("double") { it.double("price") * 2 }
        assertEquals(listOf("name", "city", "double", "count"), replaced.columns().toList())
        assertEquals(Double::class, replaced.getColumnClass("double"))
        assertEquals(6.0, replaced.getValueAt(0, "double"))
        assertEquals(listOf(6.0, 2.0, 4.0), values(replaced, "double").filter { it is Double && !it.isNaN() })
        val same = df.replace("count").with("count") { (it["count"] as Int?)?.times(10) }
        assertEquals(df.columns().toList(), same.columns().toList())
        assertEquals(listOf(10, 20, null, 40, 50), values(same, "count"))
        // a column of the new key elsewhere is replaced too
        val over = df.replace("price").with("name") { "n" + it["name"] }
        assertEquals(listOf("city", "name", "count"), over.columns().toList())
        assertEquals(listOf("na", "nb", "nc", "nd", "ne"), cells(over, "name"))
    }

    @Test
    fun infersTheClassOfColumns() {
        val df = columnStoreOf(
            "x" to dataColumnOf(Any::class, listOf(1, 2.5, null)),
            "s" to dataColumnOf(Any::class, listOf("a", "b", null)),
            "n" to dataColumnOf(Any::class, listOf(null, null, null)),
            "i" to intColumnOf(1, 2, 3),
        )
        val inferred = df.inferType()
        assertEquals(Double::class, inferred.getColumnClass("x"))
        assertEquals(listOf(1.0, 2.5, null), values(inferred, "x"))
        assertEquals(listOf(1.0, 2.5, null), cells(inferred, "x"))
        assertEquals(String::class, inferred.getColumnClass("s"))
        assertEquals(Any::class, inferred.getColumnClass("n"))
        assertEquals(Int::class, inferred.getColumnClass("i"))
        assertEquals(Any::class, df.inferType("x").getColumnClass("s"))
    }

    // ---- pivots

    @Test
    fun pivotsMatches() {
        val df = columnStoreOf("k" to dataColumnOf("x", "x", "y"), "v" to dataColumnOf("a", "b", "a"), "n" to intColumnOf(1, 2, 3))
        val matches = df.groupBy("k").pivotMatches("v")
        assertEquals(listOf("k", "a", "b"), matches.columns().toList())
        assertEquals(Boolean::class, matches.getColumnClass("a"))
        assertEquals(listOf(true, true), values(matches, "a"))
        assertEquals(listOf(true, false), values(matches, "b"))
        assertEquals(listOf(true), values(df.pivotMatches("v"), "b"))
        val sums = df.pivot("v").sum("n")
        assertEquals(1, sums.rowCount)
        assertEquals(listOf("a", "b"), sums.columns().toList())
        assertEquals(4.0, sums.getValueAt(0, "a"))
        assertEquals(listOf(2), values(df.pivot("v").count(), "a"))
    }

    // ---- rows

    @Test
    fun choosesRows() {
        val df = people()
        assertEquals(listOf("e", "d", "c", "b", "a"), values(df.reverse(), "name"))
        assertEquals(listOf("e", "d", "c", "b", "a"), cells(df.reverse(), "name"))
        assertEquals(listOf("d", "e"), values(df.tail(2), "name"))
        assertEquals(listOf("a", "b", "c"), values(df.takeWhile { it["city"] != "Basel" }, "name"))
        assertEquals(listOf("d", "e"), values(df.dropWhile { it["city"] != "Basel" }, "name"))
        val zurich = df.xs("city" to "Zurich")
        assertEquals(listOf("name", "price", "count"), zurich.columns().toList())
        assertEquals(listOf("a", "c"), values(zurich, "name"))
        assertEquals(listOf("a"), values(df.xs("city" to "Zurich", "count" to 1), "name"))
        assertEquals(listOf("a", "b", "d", "e"), values(df.distinctBy("city"), "name"))
    }

    @Test
    fun repeatsAndAddsRows() {
        val df = people()
        val twice = df.take(2).duplicateRows(2)
        assertEquals(listOf("a", "a", "b", "b"), values(twice, "name"))
        assertEquals(listOf("a", "a", "b", "b"), cells(twice, "name"))
        assertEquals(0, df.duplicateRows(0).rowCount)

        val appended = df.append("f", "Geneva", 4.0, 6, "g", null, null, null)
        assertEquals(7, appended.rowCount)
        assertEquals(listOf("a", "b", "c", "d", "e", "f", "g"), values(appended, "name"))
        assertEquals(Double::class, appended.getColumnClass("price"))
        assertEquals(Int::class, appended.getColumnClass("count"))
        assertEquals(6, appended.getValueAt(5, "count"))
        assertFailsWith<IllegalArgumentException> { df.append("f", "Geneva") }

        val numbered = df.addId()
        assertEquals(listOf("id", "name", "city", "price", "count"), numbered.columns().toList())
        assertEquals(listOf(0, 1, 2, 3, 4), values(numbered, "id"))
        assertEquals(listOf(0, 1), values(df.filter { it["city"] == "Zurich" }.addId(), "id"))
    }

    @Test
    fun readsRowsOneByOne() {
        val df = people()
        assertEquals("a", df.first()["name"])
        assertEquals("d", df.first { it["city"] == "Basel" }["name"])
        assertNull(df.firstOrNull { it["city"] == "Geneva" })
        assertFailsWith<NoSuchElementException> { df.first { it["city"] == "Geneva" } }
        assertEquals("e", df.last()["name"])
        assertEquals("c", df.lastOrNull { it["city"] == "Zurich" }?.get("name"))
        assertEquals("b", df.single { it["name"] == "b" }["name"])
        assertNull(df.singleOrNull { it["city"] == "Zurich" })
        assertFailsWith<IllegalArgumentException> { df.single() }
        assertEquals("a", df.take(1).single()["name"])
        assertNull(df.take(0).firstOrNull())

        assertTrue(df.any { (it["count"] as Int?)?.let { c -> c > 4 } == true })
        assertTrue(df.all { it["name"] != null })
        assertTrue(df.none { it["city"] == "Geneva" })
        assertEquals(2, df.count { it["city"] == "Zurich" })
        assertTrue(df.take(0).isEmpty())
        assertFalse(df.isEmpty())
        assertTrue(df.isNotEmpty())

        assertEquals(listOf("a", "b", "c", "d", "e"), df.map { it["name"] })
        assertEquals("Zurich", df.associateBy { it["name"] }["c"]?.get("city"))
        assertEquals<Map<Any?, Any?>>(mapOf("a" to 1, "b" to 2, "c" to null, "d" to 4, "e" to 5), df.associate { it["name"] to it["count"] })
    }

    @Test
    fun findsTheSmallestAndLargest() {
        val df = people()
        assertEquals("c", df.minBy("price")["name"])
        assertEquals("a", df.maxBy("price")["name"])
        assertEquals("d", df.minBy("city")["name"])
        assertEquals("a", df.maxBy("city")["name"])
        assertEquals("a", df.minByOrNull { it["count"] as Int? }?.get("name"))
        assertEquals("e", df.maxByOrNull { it["count"] as Int? }?.get("name"))
        assertNull(df.filter { it["name"] == "b" }.minByOrNull("price"))
        assertFailsWith<NoSuchElementException> { df.filter { it["name"] == "b" }.maxBy("price") }
    }

    // ---- groups

    @Test
    fun reducesGroupsToRows() {
        val byCity = people().groupBy("city")
        assertEquals(listOf("a", "b", "d", "e"), values(byCity.first(), "name"))
        assertEquals(listOf("c", "b", "d", "e"), values(byCity.last(), "name"))
        // Bern has no price, the city null only NaN: left out
        assertEquals(listOf("c", "d"), values(byCity.minBy("price"), "name"))
        assertEquals(listOf("a", "d"), values(byCity.maxBy("price"), "name"))
        assertEquals(listOf("a", "b", "d", "e"), values(byCity.minBy("count"), "name"))
    }

    @Test
    fun ordersGroupsByKeys() {
        val byCity = people().groupBy("city")
        assertEquals(listOf("Basel", "Bern", "Zurich", null), values(byCity.sortByKey().keys(), "city"))
        assertEquals(listOf("Zurich", "Bern", "Basel", null), values(byCity.sortByKey(descending = true).keys(), "city"))
        assertEquals(listOf("d", "b", "a", "e"), values(byCity.sortByKey().first(), "name"))
        assertEquals(listOf("d", "b", "a", "c", "e"), values(byCity.sortByKey().concat(), "name"))
        assertEquals(listOf(4, 2, 1, 5), values(byCity.sortByKey().sum("count"), "count").map { (it as Long).toInt() })
        assertEquals(listOf("Basel", "Bern", "Zurich", null), byCity.sortByKey().map { key, _ -> key["city"] })
    }

    @Test
    fun ordersGroupsByCountEitherWay() {
        val byCity = people().groupBy("city")
        assertEquals(listOf("Zurich", "Bern", "Basel", null), values(byCity.sortByCount().keys(), "city"))
        assertEquals(listOf("Bern", "Basel", null, "Zurich"), values(byCity.sortByCount(descending = false).keys(), "city"))
    }

    @Test
    fun ordersGroupsBySomeOfTheirKeys() {
        val df = columnStoreOf(
            "country" to dataColumnOf("CH", "FR", "CH", "FR"),
            "city" to dataColumnOf("Zurich", "Lyon", "Bern", "Paris"),
            "n" to dataColumnOf(Int::class, listOf(1, 2, 3, 4)),
        )
        val groups = df.groupBy("country", "city")
        assertEquals(listOf("Bern", "Lyon", "Paris", "Zurich"), values(groups.sortByKey("city").keys(), "city"))
        assertEquals(listOf("Zurich", "Paris", "Lyon", "Bern"), values(groups.sortByKey("city", descending = true).keys(), "city"))
        assertEquals(listOf("Bern", "Zurich", "Lyon", "Paris"), values(groups.sortByKey().keys(), "city"))
        assertFailsWith<IllegalArgumentException> { groups.sortByKey("n") }
    }

    @Test
    fun sortsTheRowsWithinGroups() {
        val df = columnStoreOf(
            "k" to dataColumnOf("x", "y", "x", "x", "y"),
            "v" to dataColumnOf(Int::class, listOf(2, 5, 3, 1, 4)),
            "name" to dataColumnOf("a", "b", "c", "d", "e"),
        )
        // the groups stay in the order they first appear (x, then y), their rows sorted
        assertEquals(listOf("d", "a", "c", "e", "b"), values(df.groupBy("k").sortBy("v").concat(), "name"))
        assertEquals(listOf("c", "b"), values(df.groupBy("k").sortByDescending("v").first(), "name"))
        assertEquals(listOf("d", "e"), values(df.groupBy("k").sortByDescending("v").last(), "name"))
        assertEquals(listOf(1.0, 3.0, 6.0, 4.0, 9.0), values(df.groupBy("k").sortBy("v").cumSum("v", "cum"), "cum"))
        assertEquals(listOf("c", "b"), values(df.groupBy("k").sortBy { "v".desc() and "name".asc() }.first(), "name"))
        assertEquals(listOf("x", "y"), values(df.groupBy("k").sortBy("v").keys(), "k"))
        // a view: the order follows the values
        val mutable = MutableColumnStoreDataFrame(df)
        val top = mutable.groupBy("k").sortByDescending("v").first()
        assertEquals(listOf("c", "b"), values(top, "name"))
        mutable.setValueAt(3, "v", 9)
        assertEquals(listOf("d", "b"), values(top, "name"))
    }

    @Test
    fun computesStatisticsOfARow() {
        val df = columnStoreOf(
            "name" to dataColumnOf("a", "b", "c"),
            "q1" to dataColumnOf(Double::class, listOf(1.0, null, 2.0)),
            "q2" to dataColumnOf(Int::class, listOf(3, null, 4)),
            "q3" to dataColumnOf(Double::class, listOf(5.0, null, Double.NaN)),
        )
        val a = DataRow(df, 0)
        assertEquals(9.0, a.rowSum())
        assertEquals(4.0, a.rowSum("q1", "q2"))
        assertEquals(3.0, a.rowMean())
        assertEquals(1.0, a.rowMin())
        assertEquals(5.0, a.rowMax())
        assertEquals(3.0, a.rowMedian())
        assertEquals(2.0, a.rowStd(), 1e-12)
        assertEquals(kotlin.math.sqrt(8.0 / 3), a.rowStd(ddof = 0), 1e-12)
        assertEquals(2.0, a.rowMedian("q1", "q2"))
        assertEquals(1.0, a.rowPercentile(0.0))
        assertEquals(4.0, a.rowPercentile(75.0))
        assertEquals(5.0, a.rowPercentile(100.0))
        assertEquals(2.5, a.rowPercentile(75.0, "q1", "q2"))
        assertFailsWith<IllegalArgumentException> { a.rowPercentile(101.0) }
        val b = DataRow(df, 1)
        assertEquals(0.0, b.rowSum())
        assertTrue(b.rowMean().isNaN())
        assertNull(b.rowMin())
        assertNull(b.rowMedian())
        assertNull(b.rowPercentile(50.0))
        assertTrue(DataRow(df, 2).rowSum().isNaN())
        assertEquals(listOf(4.0, 0.0, 6.0), values(df.add("total", Double::class) { it.rowSum("q1", "q2") }, "total"))
    }

    @Test
    fun convertsDatesAndTimesInATimeZone() {
        val zurich = FixedOffsetTimeZone(UtcOffset(hours = 1))
        val df = columnStoreOf(
            "local" to dataColumnOf(LocalDateTime::class, listOf(LocalDateTime(2026, 12, 7, 0, 30), null)),
            "day" to dataColumnOf(LocalDate::class, listOf(LocalDate(2026, 12, 7), null)),
            "instant" to dataColumnOf(Instant::class, listOf(Instant.parse("2026-12-06T23:30:00Z"), null)),
            "millis" to dataColumnOf(Long::class, listOf(Instant.parse("2026-12-06T23:30:00Z").toEpochMilliseconds(), null)),
            "text" to dataColumnOf(String::class, listOf("2026-12-07T00:30", "2026-12-06T23:30:00Z")),
            "other" to dataColumnOf(String::class, listOf("not a date", null)),
        )
        val instant = Instant.parse("2026-12-06T23:30:00Z")
        // a date and time without a time zone taken as one in Zurich, an instant as it is there
        val instants = df.convert("local", "day", "instant", "millis", "text").toInstant(zurich)
        assertEquals(Instant::class, instants.getColumnClass("local"))
        assertEquals(listOf(instant, null), values(instants, "local"))
        assertEquals(listOf(Instant.parse("2026-12-06T23:00:00Z"), null), values(instants, "day"))
        assertEquals(listOf(instant, null), values(instants, "instant"))
        assertEquals(listOf(instant, null), values(instants, "millis"))
        assertEquals(listOf(instant, instant), values(instants, "text"))
        val local = df.convert("instant", "millis", "day", "text").toLocalDateTime(zurich)
        assertEquals(listOf(LocalDateTime(2026, 12, 7, 0, 30), null), values(local, "instant"))
        assertEquals(listOf(LocalDateTime(2026, 12, 7, 0, 30), null), values(local, "millis"))
        assertEquals(listOf(LocalDateTime(2026, 12, 7, 0, 0), null), values(local, "day"))
        assertEquals(listOf(LocalDateTime(2026, 12, 7, 0, 30), LocalDateTime(2026, 12, 7, 0, 30)), values(local, "text"))
        // the date and time in Zurich, a day later than in UTC
        assertEquals(listOf(LocalDate(2026, 12, 7), null), values(df.convert("instant").toLocalDate(zurich), "instant"))
        assertEquals(listOf(LocalDate(2026, 12, 6), null), values(df.convert("instant").toLocalDate(), "instant"))
        assertEquals(listOf(LocalDate(2026, 12, 7), null), values(df.convert("local").toLocalDate(), "local"))
        assertEquals(listOf(LocalTime(0, 30), null), values(df.convert("instant").toLocalTime(zurich), "instant"))
        // to() in UTC
        assertEquals(listOf(Instant.parse("2026-12-07T00:30:00Z"), null), values(df.convert("local").to<Instant>(), "local"))
        assertEquals(listOf(LocalDate(2026, 12, 7), LocalDate(2026, 12, 6)), values(df.convert("text").to<LocalDate>(), "text"))
        assertFailsWith<IllegalArgumentException> { values(df.convert("other").toInstant(zurich), "other") }
        assertFailsWith<IllegalArgumentException> { values(df.convert("day").toLocalTime(), "day") }
    }

    /** A row of numbers whose columns can change, its index of columns a new one each time. */
    private class ChangingColumns(var values: Map<String, Double>) : AbstractDataFrame<Int, String, Any?>() {
        override val rowIndex: org.molap.index.UniqueIndex<Int> = org.molap.index.IntegerRangeUniqueIndex(0, 0)
        override var columnIndex: org.molap.index.UniqueIndex<String> = org.molap.index.DefaultUniqueIndex(values.keys.toMutableList())
        fun change(values: Map<String, Double>) {
            this.values = values
            columnIndex = org.molap.index.DefaultUniqueIndex(values.keys.toMutableList())
        }
        override fun getRowClass(row: Int): kotlin.reflect.KClass<*>? = null
        override fun getColumnClass(column: String): kotlin.reflect.KClass<*> = Double::class
        override fun getValueAt(row: Int, column: String): Any? = values[column]
    }

    @Test
    fun findsTheNumericColumnsOfEachDataFrame() {
        // the numeric columns of the last data frame are kept: asked of another, or after its columns change, found again
        val a = columnStoreOf("x" to doubleColumnOf(1.0), "name" to dataColumnOf("a"))
        val b = columnStoreOf("y" to doubleColumnOf(10.0), "z" to dataColumnOf(Int::class, listOf(5)))
        repeat(2) {
            assertEquals(1.0, DataRow(a, 0).rowSum())
            assertEquals(15.0, DataRow(b, 0).rowSum())
            assertEquals(5.0, DataRow(b.select("z"), 0).rowSum())
        }
        val changing = ChangingColumns(mapOf("p" to 1.0))
        assertEquals(1.0, DataRow(changing, 0).rowSum())
        changing.change(mapOf("p" to 1.0, "q" to 2.0))
        assertEquals(3.0, DataRow(changing, 0).rowSum())
        assertEquals(1.5, DataRow(changing, 0).rowMean())
    }

    @Test
    fun readsTheRowsOfAddAndFilterByAddress() {
        // add and filter read the cells of their rows from the columns found once, by address: the same values as
        // through the keys, nulls, conversions, views and data frames without slices included
        val df = columnStoreOf(
            "v" to DoubleColumn(doubleArrayOf(3.0, 0.0, 1.0, 2.0), NullMask.of(4) { it == 1 }),
            "n" to dataColumnOf(Int::class, listOf(30, 10, null, 20)),
            "s" to dataColumnOf("c", "a", "b", "d"),
        )
        val v = ColumnKey.of<String, Double?>("v")
        val n = ColumnKey.of<String, Int?>("n")
        val nAsDouble = ColumnKey.of<String, Double?>("n")
        val sorted = df.sortBy("s")
        assertEquals(listOf(1, 2, 0, 3), values(sorted.add("key") { it.key }, "key"))
        assertEquals(listOf(0, 1, 2, 3), values(sorted.add("index") { it.index }, "index"))
        assertEquals(listOf(null, 1.0, 3.0, 2.0), values(sorted.add("x") { it[v] }, "x"))
        assertEquals(listOf(10.0, null, 30.0, 20.0), values(sorted.add("x") { it[nAsDouble] }, "x"))
        assertEquals(listOf(10, null, 30, 20), values(sorted.add("x") { it[n] }, "x"))
        assertEquals(listOf("a", "b", "c", "d"), values(sorted.add("x") { it["s"] }, "x"))
        assertTrue(cells(sorted.add("x") { it.double("v") }, "x")[0].let { it is Double && it.isNaN() })
        assertEquals(listOf(10, -1, 30, 20), values(sorted.add("x") { it.int("n", -1) }, "x"))
        // several columns, read in an order that changes from row to row
        assertEquals(listOf(10.0, 1.0, 33.0, 22.0),
            values(sorted.add("x") { if (it.index % 2 == 0) (it[n] ?: 0) + (it[v] ?: 0.0) else (it[v] ?: 0.0) + (it[n] ?: 0) }, "x"))
        assertEquals(listOf("c", "d"), values(df.filter { (it[v] ?: 0.0) >= 2.0 }, "s"))
        assertEquals(listOf(3, 0), df.filter { (it[v] ?: 0.0) >= 2.0 }.sortBy("n").add("key") { it.key }.readValues("key").toList())
        // a column the data frame does not have fails as through the keys
        assertFailsWith<RuntimeException> { df.add("x") { it["missing"] }.readValues("x") }
        // a data frame without slices: read through the keys
        val changing = ChangingColumns(mapOf("p" to 1.5))
        assertEquals(listOf(1.5), values(changing.add("x") { it["p"] }, "x"))
        assertEquals(listOf(0), values(changing.add("x") { it.key }, "x"))
    }

    @Test
    fun cumulatesWithinGroups() {
        val df = columnStoreOf("k" to dataColumnOf("x", "y", "x", "x", "y", "x"), "v" to dataColumnOf(Int::class, listOf(1, 2, 3, null, 4, 5)))
        assertEquals(listOf(1.0, 2.0, 4.0, null, 6.0, 9.0), values(df.groupBy("k").cumSum("v", "cum"), "cum"))
        assertEquals(listOf(1.0, 2.0, 4.0, null, 6.0, null), values(df.groupBy("k").cumSum("v", "cum", skipNull = false), "cum"))
    }

    @Test
    fun aggregatesEveryNumericColumn() {
        val df = people()
        val sums = df.groupBy("city").sum()
        assertEquals(listOf("city", "price", "count"), sums.columns().toList())
        assertEquals(4.0, sums.getValueAt(0, "price"))
        assertEquals(listOf("city", "price", "count"), df.groupBy("city").mean().columns().toList())
        val std = columnStoreOf("k" to dataColumnOf("a", "a", "a"), "v" to doubleColumnOf(1.0, 2.0, 3.0)).groupBy("k").std()
        assertEquals(1.0, std.getValueAt(0, "v") as Double, 1e-12)
    }

    // ---- statistics

    @Test
    fun statisticsOfRows() {
        val df = columnStoreOf("v" to doubleColumnOf(1.0, 2.0, 3.0, 4.0))
        assertEquals(1.25, df.variance("v", ddof = 0), 1e-12)
        assertEquals(5.0 / 3.0, df.variance("v"), 1e-12)
        assertEquals(kotlin.math.sqrt(1.25), df.std("v", ddof = 0), 1e-12)
        assertTrue(columnStoreOf("v" to doubleColumnOf(1.0)).std("v").isNaN())

        val people = people()
        assertEquals(12.0, people.sumOf { it["count"] as Int? })
        assertEquals(3.0, people.meanOf { it["count"] as Int? })
        assertEquals("a", people.minOf { it["name"] as String })
        assertEquals("Zurich", people.maxOf { it["city"] as String? })
        assertNull(people.take(0).minOf { it["name"] as String })
        assertTrue(people.take(0).meanOf { it["count"] as Int? }.isNaN())
    }

    // ---- whole columns at once: as the values one by one

    @Test
    fun parsesNumbersAsTheConverter() {
        // the basic converter wrapped: parse cannot tell it is the basic one, and converts as before
        val slow = object : org.molap.convert.AutoConverter {
            private val basic = org.molap.convert.BasicAutoConverter()
            override fun convert(input: org.molap.convert.TypeConverter.Input, output: org.molap.convert.TypeConverter.Output): Boolean = basic.convert(input, output)
        }
        val random = kotlin.random.Random(3)
        val decimals = List(500) { if (it % 50 == 0) null else if (it % 70 == 0) "  " else (random.nextDouble() * 2000 - 1000).toString() }
        val samples = mapOf(
            "ints" to listOf("1", " 2", "-3 ", null, "", "+4", "2147483647"),
            "big" to listOf("1", "2147483648", null, " ", "-9223372036854775808", " 1234567890123456781"),
            "beyond" to listOf("1", "2147483648", "9223372036854775808"),
            "bigThenDecimal" to listOf("1", "2147483648", "0.5"),
            "mixed" to listOf("1", "2.5", "1e3", "-0.0", "NaN", ".5", "7."),
            "decimals" to decimals,
            "text" to listOf("1", "x"),
            "booleans" to listOf("true", "false", null),
            "blank" to listOf(" ", null),
        )
        val classes = HashMap<String, kotlin.reflect.KClass<*>>()
        for ((column, texts) in samples) {
            val df = columnStoreOf(column to dataColumnOf(String::class, texts))
            val fast = df.parse()
            val reference = df.parse(autoConverter = slow)
            assertEquals(reference.getColumnClass(column), fast.getColumnClass(column), column)
            assertEquals(values(reference, column), values(fast, column), column)
            assertEquals(cells(reference, column), cells(fast, column), column)
            classes[column] = fast.getColumnClass(column)
        }
        assertEquals(Int::class, classes["ints"])
        assertEquals(Long::class, classes["big"])
        assertEquals(Double::class, classes["beyond"])
        assertEquals(Double::class, classes["bigThenDecimal"])
        assertEquals(Double::class, classes["mixed"])
        assertEquals(Boolean::class, classes["booleans"])
    }

    @Test
    fun convertsNumbersAsOneByOne() {
        val df = columnStoreOf(
            "i" to dataColumnOf(Int::class, listOf(1, null, -3, 4)),
            "d" to dataColumnOf(Double::class, listOf(1.7, -2.5, null, Double.NaN)),
            "l" to dataColumnOf(Long::class, listOf(5L, 1L shl 40, null, -7L)),
        ).filter { true }.reverse()
        for (column in listOf("i", "d", "l")) {
            for (type in listOf(Double::class, Int::class, Long::class)) {
                val converted = df.convert(column).to(type)
                assertEquals(type, converted.getColumnClass(column))
                assertEquals(cells(converted, column), values(converted, column), "$column to ${type.simpleName}")
            }
        }
        assertEquals(listOf(4.0, -3.0, null, 1.0), values(df.convert("i").to<Double>(), "i"))
        assertEquals(listOf(0, null, -2, 1), values(df.convert("d").to<Int>(), "d"))
    }

    @Test
    fun concatenatesUnboxed() {
        val a = columnStoreOf(
            "x" to dataColumnOf(Double::class, listOf(1.0, null, 3.0)),
            "n" to intColumnOf(1, 2, 3),
            "s" to dataColumnOf("a", "b", null),
            "b" to dataColumnOf(Boolean::class, listOf(true, null, false)),
            "l" to dataColumnOf(Long::class, listOf(1L, 2L, 3L)),
        )
        val b = columnStoreOf(
            "x" to doubleColumnOf(4.0, 5.0),
            "s" to dataColumnOf("c", "a"),
            "b" to dataColumnOf(Boolean::class, listOf(true, true)),
            "l" to dataColumnOf(Long::class, listOf(null, 9L)),
        )
        val all = a.concat(b.reverse(), a.filter { it["n"] != 2 })
        for (column in listOf("x", "n", "s", "b", "l")) assertEquals(cells(all, column), values(all, column), column)
        assertEquals(listOf(1.0, null, 3.0, 5.0, 4.0, 1.0, 3.0), values(all, "x"))
        assertEquals(listOf(1, 2, 3, null, null, 1, 3), values(all, "n"))
        assertEquals(listOf("a", "b", null, "a", "c", "a", null), values(all, "s"))
        assertEquals(String::class, all.getColumnClass("s"))
    }

    // ---- views

    @Test
    fun followTheirSource() {
        val df = MutableColumnStoreDataFrame(people())
        val sorted = df.sortBy { "count".desc() }
        val replaced = df.replace("price").with("double") { it.double("price") * 2 }
        val cheapest = df.groupBy("city").minBy("price")
        val reversed = df.reverse()
        assertEquals("e", sorted.first()["name"])
        df.setValueAt(0, "count", 9)
        df.setValueAt(0, "price", 0.5)
        assertEquals("a", sorted.first()["name"])
        assertEquals(1.0, replaced.getValueAt(0, "double"))
        assertEquals(listOf("a", "d"), values(cheapest, "name"))
        assertEquals(9, reversed.last()["count"])
    }
}
