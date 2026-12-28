/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.filter.FilterEvent
import org.molap.filter.FilterListener
import org.molap.filter.SimpleIndexFilter
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.search.TextIndex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The search box of a [SubsetDataFrame] ([SearchDimension]): its rows kept with those of the other dimensions, the
 * counts of the facets following it (by the changes of the rows, and as the former way recomputing them), the output
 * filter and its events, its clause, over random sequences of searches, categories, ranges and clears.
 */
class SearchDimensionTest {
    private val rows = 500
    private val vocabulary = listOf("dell", "apple", "lenovo", "monitor", "laptop", "ultra", "sharp", "crème", "brûlée", "pro", "max", "27", "15")

    private class ImmediateTimer : UpdateTimer {
        private val listeners = ArrayList<UpdateTimerListener>()
        override fun restart() = listeners.toList().forEach { it.timerTriggered() }
        override fun addTimerListener(listener: UpdateTimerListener) { listeners.add(listener) }
        override fun removeTimerListener(listener: UpdateTimerListener) { listeners.remove(listener) }
    }

    private fun frame(seed: Int): DataFrame<Int, String, Any?> {
        val random = Random(seed)
        return columnStoreOf(
            "name" to dataColumnOf(String::class, List(rows) { if (it % 31 == 0) null else List(random.nextInt(1, 4)) { vocabulary[random.nextInt(vocabulary.size)] }.joinToString(" ") }),
            "code" to dataColumnOf(String::class, List(rows) { "AB-" + (1000 + it) }),
            "cat" to dataColumnOf(String::class, List(rows) { "c" + random.nextInt(5) }),
            "x" to dataColumnOf(Double::class, List(rows) { random.nextDouble() }),
        )
    }

    private inner class Twin(frame: DataFrame<Int, String, Any?>, legacy: Boolean) {
        val subset = SubsetDataFrame(frame, SimpleIndexFilter<Int>(), null).also { if (legacy) it.setTimer(ImmediateTimer()) }
        val search = subset.getSearchDimension()
        val cat = subset.getCategoricalDimension("cat")
        val x = subset.getOrdinalDimension("x")
        val filteredByEvents = HashSet<Int>()

        init {
            subset.getOutputFilter()!!.addFilterListener(object : FilterListener<Int> {
                override fun filterChanged(event: FilterEvent<Int>) {
                    filteredByEvents.addAll(event.filtered)
                    filteredByEvents.removeAll(event.unfiltered.toSet())
                }
            })
        }
    }

    @Test
    fun keptWithTheFacets() {
        val frame = frame(1)
        val index = TextIndex.of(frame, listOf("name", "code"))
        val subset = SubsetDataFrame(frame, SimpleIndexFilter<Int>(), null)
        val cat = subset.getCategoricalDimension("cat")
        val search = subset.getSearchDimension()
        assertSame(search, subset.getSearchDimension())
        assertNull(search.clause)
        assertEquals("TRUE", subset.expression)

        search.search("dell mon", index)
        val matched = index.matches("dell mon")!!
        assertTrue(matched.isNotEmpty())
        assertEquals(matched.toList(), search.activeIndices!!.toList())
        assertEquals(matched.map { frame.getRowKey(it) }, subset.rows().toList())
        // The counts of the categories: the rows found in each
        for (c in cat.bins!!) assertEquals(matched.count { frame.getValueAt(frame.getRowKey(it), "cat") == c }.toDouble(), cat.getActiveDensity(c), "$c")
        val clause = subset.clauses.single()
        assertIs<Clause.Search>(clause)
        assertEquals("Search: \"dell mon\"", clause.text)
        assertEquals("dell mon", clause.query)
        assertEquals(listOf<Any?>("name", "code"), clause.columns)
        assertNull(clause.column)
        assertNull(subset.expression)

        // A category chosen: both kept; the counts of the categories still those of the search alone
        cat.filterExact("c1")
        assertEquals(matched.filter { frame.getValueAt(frame.getRowKey(it), "cat") == "c1" }.map { frame.getRowKey(it) }, subset.rows().toList())
        for (c in cat.bins!!) assertEquals(matched.count { frame.getValueAt(frame.getRowKey(it), "cat") == c }.toDouble(), cat.getActiveDensity(c), "$c")
        assertEquals(2, subset.clauses.size)

        // A code with its dash or without
        search.search("ab1007", index)
        assertEquals(listOf(7).filter { frame.getValueAt(it, "cat") == "c1" }, subset.rows().toList())
        cat.filterAll()
        assertEquals(listOf(7), subset.rows().toList())

        // No word: no filter
        search.search("  ", index)
        assertNull(search.activeIndices)
        assertNull(search.clause)
        assertEquals(rows, subset.rowCount)
        search.search("zzz", index)
        assertEquals(0, subset.rowCount)
        for (c in cat.bins!!) assertEquals(0.0, cat.getActiveDensity(c))
        search.clear()
        assertNull(search.text)
        assertEquals(rows, subset.rowCount)
        assertTrue(subset.clauses.isEmpty())
    }

    /** An index of more rows than the data frame (a table that lost rows, its index not built again): those beyond ignored. */
    @Test
    fun rowsBeyondTheDataFrame() {
        val frame = frame(2)
        val names = List(rows) { frame.getValueAt(it, "name") as String? } + listOf("dell beyond", "beyond", "dell")
        val index = TextIndex.build(names.size, listOf("name")) { r, _ -> names[r] }
        val subset = SubsetDataFrame(frame, SimpleIndexFilter<Int>(), null)
        val search = subset.getSearchDimension()
        search.search("beyond", index)
        assertEquals(listOf<Int>(), search.activeIndices!!.toList())
        assertEquals(0, subset.rowCount)
        search.search("dell", index)
        val dell = (0 until rows).filter { r -> TextIndex.words(names[r] ?: "").any { it.startsWith("dell") } }
        assertEquals(dell, search.activeIndices!!.toList())
        assertEquals(dell, subset.rows().toList())
    }

    private fun compare(step: String, frame: DataFrame<Int, String, Any?>, a: Twin, b: Twin, index: TextIndex, text: String?, cats: List<String>?, range: ClosedFloatingPointRange<Double>?) {
        val found = text?.let { index.matches(it) }?.toSet()
        fun searched(r: Int) = found == null || r in found
        fun inCat(r: Int) = cats == null || frame.getValueAt(r, "cat") in cats
        fun inRange(r: Int) = range == null || (frame.getValueAt(r, "x") as Double) in range
        val expected = (0 until rows).filter { searched(it) && inCat(it) && inRange(it) }
        for (t in listOf(a, b)) {
            assertEquals(expected, t.subset.rows().toList(), "$step: rows")
            assertEquals((0 until rows).filter { it !in expected }.toSet(), t.filteredByEvents, "$step: output filter events")
            for (c in t.cat.bins!!) {
                assertEquals((0 until rows).count { searched(it) && inRange(it) && frame.getValueAt(it, "cat") == c }.toDouble(), t.cat.getActiveDensity(c), "$step: count of $c")
            }
            assertEquals(if (found != null) 1 else 0, t.subset.clauses.count { it is Clause.Search }, "$step: clause")
        }
    }

    @Test
    fun sameAsRecomputing() {
        for (seed in 1..4) {
            val frame = frame(seed)
            val index = TextIndex.of(frame, listOf("name", "code"))
            val a = Twin(frame, legacy = false)
            val b = Twin(frame, legacy = true)
            val random = Random(seed * 17)
            var text: String? = null
            var cats: List<String>? = null
            var range: ClosedFloatingPointRange<Double>? = null
            repeat(120) { step ->
                when (random.nextInt(6)) {
                    0, 1 -> {
                        text = List(random.nextInt(1, 3)) { vocabulary[random.nextInt(vocabulary.size)].take(random.nextInt(1, 5)) }.joinToString(" ")
                        for (t in listOf(a, b)) t.search.search(text, index)
                        if (index.matches(text) == null) text = null
                    }
                    2 -> { text = null; for (t in listOf(a, b)) t.search.clear() }
                    3 -> {
                        cats = List(random.nextInt(1, 3)) { "c" + random.nextInt(5) }.distinct()
                        for (t in listOf(a, b)) t.cat.filterExactIterable(cats)
                    }
                    4 -> {
                        val from = random.nextDouble(0.0, 0.6)
                        range = from..(from + 0.4)
                        for (t in listOf(a, b)) t.x.filterRange(from, from + 0.4)
                    }
                    5 -> {
                        if (random.nextBoolean()) { cats = null; for (t in listOf(a, b)) t.cat.filterAll() } else { range = null; for (t in listOf(a, b)) t.x.filterAll() }
                    }
                }
                compare("seed $seed, step $step", frame, a, b, index, text, cats, range)
            }
            assertTrue(a.subset.changesFollowed > 60, "changes followed: ${a.subset.changesFollowed}")
        }
    }
}
