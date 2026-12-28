/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.DefaultUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A data frame that changes in every way a source can: rows appended (Appended), the oldest removed (Removed), values
 * set in place (Updated, not a change of structure) and columns added (Changed). Its rows have keys of their own
 * (strings), not their positions, so that a view mixing up keys and positions shows.
 */
class LiveFrame(columns: List<Pair<String, KClass<*>>>) : AbstractDataFrame<String, String, Any?>() {
    private val keys = ArrayList<String>()
    private val classes = LinkedHashMap<String, KClass<*>>().apply { putAll(columns) }
    private val values = LinkedHashMap<String, ArrayList<Any?>>().apply { columns.forEach { put(it.first, ArrayList()) } }
    private var next = 0

    override var rowIndex: UniqueIndex<String> = DefaultUniqueIndex(ArrayList<String>())
        private set
    override var columnIndex: UniqueIndex<String> = DefaultUniqueIndex(classes.keys.toMutableList())
        private set

    override fun getRowClass(row: String): KClass<*>? = null
    override fun getColumnClass(column: String): KClass<*> = classes.getValue(column)
    override fun getValueAt(row: String, column: String): Any? {
        val address = rowIndex.getAddress(row)
        if (address < 0) fail("No row $row")
        return values[column]?.get(address) ?: if (column in values) null else fail("No column $column")
    }

    fun append(vararg rows: List<Any?>) {
        val added = rows.map { row ->
            val key = "r${next++}"
            keys.add(key)
            for ((i, column) in values.values.withIndex()) column.add(row.getOrNull(i))
            key
        }
        rowIndex = DefaultUniqueIndex(ArrayList(keys))
        notifyDataFrameChanged(DataFrameEvent(added, null, true, DataFrameEvent.Kind.Appended))
    }

    fun removeFirst(count: Int) {
        val removed = keys.take(count)
        keys.subList(0, removed.size).clear()
        for (column in values.values) column.subList(0, removed.size).clear()
        rowIndex = DefaultUniqueIndex(ArrayList(keys))
        notifyDataFrameChanged(DataFrameEvent(removed, null, true, DataFrameEvent.Kind.Removed))
    }

    operator fun set(row: String, column: String, value: Any?) {
        values.getValue(column)[rowIndex.getAddress(row)] = value
        notifyDataFrameChanged(DataFrameEvent(listOf(row), listOf(column), false, DataFrameEvent.Kind.Updated))
    }

    fun addColumn(column: String, type: KClass<*>, value: (Int) -> Any?) {
        classes[column] = type
        values[column] = ArrayList(keys.indices.map(value))
        columnIndex = DefaultUniqueIndex(classes.keys.toMutableList())
        notifyDataFrameChanged(DataFrameEvent(emptyList(), listOf(column), true))
    }
}

/** Every operation follows every kind of change of its source: its content always that of the operation done again. */
class OperationsChangeTest {
    private val cantons = columnStoreOf(
        "city" to dataColumnOf("Zurich", "Bern", "Geneva", "Zurich"),
        "canton" to dataColumnOf("ZH", "BE", "GE", "ZH2"),
    )
    private val extra = columnStoreOf("name" to dataColumnOf("x"), "price" to doubleColumnOf(9.0))

    private fun price(row: DataRow<String, String>) = row["price"] as Double?

    /** The operations, each done on the live source (a view) and on a copy of it (the expected content). */
    private val operations: List<Pair<String, (DataFrame<String, String, Any?>) -> DataFrame<*, String, *>>> = listOf(
        "select" to { df -> df.select("price", "name") },
        "select numeric" to { df -> df.select { numeric() } },
        "remove" to { df -> df.remove("city") },
        "remove numeric" to { df -> df.remove { numeric() } },
        "rename" to { df -> df.rename("price" to "cost") },
        "filter city" to { df -> df.filter { it["city"] == "Zurich" } },
        "filter price" to { df -> df.filter { (price(it) ?: 0.0) > 1.5 } },
        "take" to { df -> df.take(2) },
        "takeLast" to { df -> df.takeLast(2) },
        "drop" to { df -> df.drop(1) },
        "dropLast" to { df -> df.dropLast(1) },
        "head" to { df -> df.head() },
        "sortBy" to { df -> df.sortBy("price") },
        "sortByDescending" to { df -> df.sortByDescending("city", "name") },
        "sortWith" to { df -> df.sortWith(compareBy { (it["name"] as String?)?.length }) },
        "distinct city" to { df -> df.distinct("city") },
        "distinct" to { df -> df.distinct() },
        "add" to { df -> df.add("double") { r -> price(r)?.times(2) } },
        "concat" to { df -> df.concat(extra) },
        "concat itself" to { df -> df.concat(df) },
        "innerJoin" to { df -> df.innerJoin(cantons, "city") },
        "leftJoin" to { df -> df.leftJoin(cantons, "city") },
        "self join" to { df -> df.innerJoin(df.select("name", "city"), "name", onCollision = { "$it.2" }) },
        "cache" to { df -> df.cache() },
        "chain" to { df -> df.filter { it["city"] != "Bern" }.sortBy("price").select { numeric() and cols("name") }.take(3) },
        "add then filter" to { df -> df.add("double") { r -> price(r)?.times(2) }.filter { ((it["double"] as Double?) ?: 0.0) > 3 } },
        "rename then sort" to { df -> df.rename("price" to "cost").sortByDescending("cost") },
        "join then cache" to { df -> df.leftJoin(cantons, "city").cache().sortBy("canton") },
    )

    private fun content(df: DataFrame<*, String, *>): List<Any?> {
        @Suppress("UNCHECKED_CAST")
        val frame = df as DataFrame<Any?, String, Any?>
        val columns = frame.columns().toList()
        return listOf(
            columns,
            columns.map { frame.getColumnClass(it) },
            frame.rows().map { row -> listOf(row) + columns.map { frame.getValueAt(row, it) } },
        )
    }

    private fun contentOrFailure(df: DataFrame<*, String, *>): Any = try {
        content(df)
    } catch (e: Exception) {
        "fails: $e"
    }

    @Test
    fun everyOperationFollowsEveryChange() {
        val source = LiveFrame(listOf("name" to String::class, "city" to String::class, "price" to Double::class))
        source.append(listOf("a", "Zurich", 3.0), listOf("bb", "Bern", null), listOf("c", "Zurich", 1.0))
        val views = operations.map { (name, operation) -> Triple(name, operation(source), intArrayOf(0)) }
        for ((_, view, events) in views) {
            @Suppress("UNCHECKED_CAST")
            (view as DataFrame<Any?, String, Any?>).addDataFrameListener(object : DataFrameListener<Any?, String> {
                override fun dataFrameChanged(event: DataFrameEvent<Any?, String>) {
                    events[0]++
                }
            })
        }

        val changes: List<Pair<String, () -> Unit>> = listOf(
            "append" to { source.append(listOf("d", "Basel", 2.0), listOf("a", "Zurich", 3.0), listOf("eee", "Lugano", 0.5)) },
            "set price" to { source[source.getRowKey(0), "price"] = 0.25 },
            "set city" to { source[source.getRowKey(1), "city"] = "Zurich" },
            "set name" to { source[source.getRowKey(2), "name"] = "a" },
            "remove first" to { source.removeFirst(2) },
            "add column" to { source.addColumn("rating", Int::class) { it * 10 } },
            "append with column" to { source.append(listOf("f", "Bern", 4.0, 7), listOf("g", "Geneva", null, null)) },
            "set new column" to { source[source.getRowKey(0), "rating"] = 99 },
            "remove all" to { source.removeFirst(source.rowCount) },
            "append again" to { source.append(listOf("h", "Zurich", 5.0, 1), listOf("i", "Bern", 6.0, 2)) },
        )

        val failures = ArrayList<String>()
        for ((change, apply) in changes) {
            // read every view before the change, so that what they keep is stale if they miss it
            val before = views.map { (_, view, events) -> contentOrFailure(view) to events[0] }
            apply()
            for ((i, triple) in views.withIndex()) {
                val (name, view, events) = triple
                val expected = try {
                    content(operations[i].second(source.materialize()))
                } catch (e: Exception) {
                    "fails: ${e.message}"
                }
                val actual = contentOrFailure(view)
                if (expected != actual) failures += "$name after $change:\n  expected $expected\n  actual   $actual"
                if (actual != before[i].first && events[0] == before[i].second) failures += "$name after $change: changed without telling its listeners"
            }
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    @Test
    fun viewsOfTheSameRowsPassOnWhatChanged() {
        val source = LiveFrame(listOf("name" to String::class, "price" to Double::class))
        source.append(listOf("a", 1.0))
        val views = listOf(
            source.select("price"),
            source.remove("name"),
            source.rename("price" to "cost"),
            source.add("double") { r -> (r["price"] as Double?)?.times(2) },
            source.cache(),
        )
        val received = views.map { view ->
            ArrayList<DataFrameEvent<String, String>>().also { events ->
                view.addDataFrameListener(object : DataFrameListener<String, String> {
                    override fun dataFrameChanged(event: DataFrameEvent<String, String>) {
                        events += event
                    }
                })
            }
        }
        source.append(listOf("b", 2.0))
        for (events in received) {
            assertEquals(DataFrameEvent.Kind.Appended, events.single().kind)
            assertEquals(listOf("r1"), events.single().affectedRows?.toList())
        }
        source.removeFirst(1)
        for (events in received) assertEquals(DataFrameEvent.Kind.Removed, events.last().kind)
        source["r1", "price"] = 5.0
        for (events in received) {
            assertEquals(DataFrameEvent.Kind.Updated, events.last().kind)
            assertEquals(false, events.last().isStructureChanged)
        }
        // a change of a column not selected is not passed on
        val count = received[0].size
        source["r1", "name"] = "z"
        assertEquals(count, received[0].size)
        assertEquals(10.0, views[3].getValueAt("r1", "double"))
        assertEquals(5.0, views[4].getValueAt("r1", "price"))
    }

    @Test
    fun materializeKeepsKeysAndDetaches() {
        val source = LiveFrame(listOf("name" to String::class, "price" to Double::class))
        source.append(listOf("a", 3.0), listOf("b", 1.0), listOf("c", 2.0))
        val view = source.filter { (it["price"] as Double) > 1.5 }.add("label") { "${it["name"]}!" }
        val copy = view.materialize()
        assertEquals(listOf("r0", "r2"), copy.rows().toList())
        assertEquals("c!", copy.getValueAt("r2", "label"))
        assertIs<DoubleColumn>(copy.dataColumn("price"))
        source["r1", "price"] = 10.0
        source.removeFirst(1)
        assertEquals(listOf("r0", "r2"), copy.rows().toList())
        assertEquals(3.0, copy.getValueAt("r0", "price"))
        assertEquals(listOf("r1", "r2"), view.rows().toList())
        // renumbered from 0
        assertEquals(listOf(0, 1), view.toColumnStore().rows().toList())
    }

    @Test
    fun materializeKeepsValuesOfAnotherClass() {
        val source = LiveFrame(listOf("v" to String::class))
        source.append(listOf("a"), listOf(2), listOf(null))
        val copy = source.materialize()
        assertEquals(listOf("a", 2, null), copy.rows().map { copy.getValueAt(it, "v") })
        assertEquals(String::class, copy.getColumnClass("v"))
        val numbers = LiveFrame(listOf("x" to Double::class))
        numbers.append(listOf(1.0), listOf("oops"), listOf(3))
        assertEquals(listOf(1.0, "oops", 3), numbers.materialize().let { c -> c.rows().map { c.getValueAt(it, "x") } })
    }

    @Test
    fun cacheComputesOnceUntilAChange() {
        val source = LiveFrame(listOf("v" to Int::class))
        source.append(listOf(1), listOf(2))
        var computed = 0
        val cached = source.add("square") { r -> computed++; (r["v"] as Int).let { it * it } }.cache()
        repeat(3) { assertEquals(4, cached.getValueAt("r1", "square")) }
        assertEquals(2, computed)
        source["r1", "v"] = 3
        repeat(3) { assertEquals(9, cached.getValueAt("r1", "square")) }
        assertEquals(4, computed)
        val doubles = DoubleArray(2)
        cached.readColumnAsDoubles("square", 0, 2, doubles)
        assertEquals(listOf(1.0, 9.0), doubles.toList())
        assertTrue(cached is ColumnarDataFrame<*>)
    }
}
