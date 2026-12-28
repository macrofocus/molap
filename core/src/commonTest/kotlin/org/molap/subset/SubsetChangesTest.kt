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
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A [SubsetDataFrame] that follows the changes of its filters by the rows they change (crossfilter.js's way)
 * gives the same subset, output filter events, counts of the bins, groups and dimension events as one
 * that recomputes them from the active indices of all its dimensions (its former way, still taken with a timer: here
 * one that fires at once), over random sequences of range filters (numbers with nulls and NaN, integers, strings;
 * inverted; dragged), categories, bins of a histogram, filters cleared, and a dimension added while others filter.
 */
class SubsetChangesTest {
    private val rows = 600

    /** A timer that fires at once: the subset then takes its former way, synchronously. */
    private class ImmediateTimer : UpdateTimer {
        private val listeners = ArrayList<UpdateTimerListener>()
        override fun restart() = listeners.toList().forEach { it.timerTriggered() }
        override fun addTimerListener(listener: UpdateTimerListener) { listeners.add(listener) }
        override fun removeTimerListener(listener: UpdateTimerListener) { listeners.remove(listener) }
    }

    private fun frame(seed: Int): DataFrame<Int, String, Any?> {
        val random = Random(seed)
        return columnStoreOf(
            "d" to dataColumnOf(Double::class, List(rows) { if (it % 23 == 0) null else if (it % 37 == 0) Double.NaN else random.nextDouble(-10.0, 10.0) }),
            "i" to dataColumnOf(Int::class, List(rows) { if (it % 19 == 0) null else random.nextInt(0, 40) }),
            "s" to dataColumnOf(String::class, List(rows) { "s" + random.nextInt(30).toString().padStart(2, '0') }),
            "cat" to dataColumnOf(String::class, List(rows) { "c" + random.nextInt(6) }),
            "e" to dataColumnOf(Double::class, List(rows) { random.nextDouble() }),
        )
    }

    /** A subset with its dimensions, and what their events said. */
    private inner class Twin(frame: DataFrame<Int, String, Any?>, legacy: Boolean) {
        val subset = SubsetDataFrame(frame, SimpleIndexFilter<Int>(), null).also { if (legacy) it.setTimer(ImmediateTimer()) }
        val d = subset.getOrdinalDimension("d")
        val i = subset.getOrdinalDimension("i")
        val s = subset.getOrdinalDimension("s")
        val cat = subset.getCategoricalDimension("cat")
        val e = subset.getDistributionDimension("e", FixedDistributionStrategy<Any?>(10, 0.0, 1.0))
        val binnings = ArrayList<BinningDimension<Int, *>>()
        val groups = HashMap<BinningDimension<Int, *>, Group<Int, Any?>>()

        /** The rows filtered out according to the events of the output filter, and per binning dimension those of the others. */
        val filteredByEvents = HashSet<Int>()
        val otherFilteredByEvents = HashMap<BinningDimension<Int, *>, HashSet<Int>>()

        init {
            subset.getOutputFilter()!!.addFilterListener(object : FilterListener<Int> {
                override fun filterChanged(event: FilterEvent<Int>) {
                    filteredByEvents.addAll(event.filtered)
                    filteredByEvents.removeAll(event.unfiltered.toSet())
                }
            })
            follow(cat)
            follow(e)
        }

        @Suppress("UNCHECKED_CAST")
        fun follow(dimension: BinningDimension<Int, *>) {
            binnings.add(dimension)
            groups[dimension] = (dimension as BinningDimension<Int, Any?>).getGroup(DefaultReducer())
            val others = HashSet<Int>()
            // As the others filter now (the dimension may be added while they do)
            for (r in 0 until rows) if (subsetDimensions().any { it !== dimension && it.isFilteredAt(r) }) others.add(r)
            otherFilteredByEvents[dimension] = others
            dimension.addDimensionListener(object : DimensionListener<Int> {
                override fun dimensionChanged(event: DimensionEvent<Int>) {
                    event.filtered?.let { others.addAll(it) }
                    event.unfiltered?.let { others.removeAll(it.toSet()) }
                }

                override fun selectedCountChanged() {}
            })
        }

        fun subsetDimensions(): List<Dimension<Int>> = listOf(d, i, s) + binnings
    }

    private fun compare(step: String, a: Twin, b: Twin) {
        assertEquals(b.subset.rows().toList(), a.subset.rows().toList(), "$step: rows of the subset")
        val filter = a.subset.getOutputFilter()!!
        val legacyFilter = b.subset.getOutputFilter()!!
        val filtered = (0 until rows).filter { filter.isFiltered(it) }
        assertEquals((0 until rows).filter { legacyFilter.isFiltered(it) }, filtered, "$step: output filter")
        assertEquals(legacyFilter.filteredCount, filter.filteredCount, "$step: filtered count")
        assertEquals(filtered.toSet(), a.filteredByEvents, "$step: output filter events")
        assertEquals(b.filteredByEvents, a.filteredByEvents, "$step: output filter events (former way)")
        for ((x, y) in listOf(a.d to b.d, a.i to b.i, a.s to b.s)) {
            assertEquals(y.activeIndices?.toList(), x.activeIndices?.toList(), "$step: rows in the range of ${x.name}")
            for (r in 0 until rows) assertEquals(y.isFilteredAt(r), x.isFilteredAt(r), "$step: ${x.name} leaves out $r")
        }
        assertEquals(b.binnings.size, a.binnings.size)
        for (k in a.binnings.indices) {
            @Suppress("UNCHECKED_CAST")
            val x = a.binnings[k] as BinningDimension<Int, Any?>
            @Suppress("UNCHECKED_CAST")
            val y = b.binnings[k] as BinningDimension<Int, Any?>
            val bins = y.bins!!.toList()
            assertEquals(bins, x.bins!!.toList(), "$step: bins of ${x.name}")
            for (bin in bins) {
                assertEquals(y.getFilterDensity(bin), x.getFilterDensity(bin), "$step: filter density of ${x.name} at $bin")
                assertEquals(b.groups[y]!!.getValue(bin), a.groups[x]!!.getValue(bin), "$step: group of ${x.name} at $bin")
            }
            assertEquals(y.activeBins!!.toList(), x.activeBins!!.toList(), "$step: active bins of ${x.name}")
            assertEquals<Set<Int>?>(b.otherFilteredByEvents[y], a.otherFilteredByEvents[x], "$step: events of ${x.name}")
            val others = (0 until rows).filter { r -> a.subsetDimensions().any { it !== x && it.isFilteredAt(r) } }.toSet()
            assertEquals<Set<Int>>(others, a.otherFilteredByEvents[x]!!, "$step: events of ${x.name} against the filters")
        }
    }

    private fun run(seed: Int, steps: Int) {
        val frame = frame(seed)
        val a = Twin(frame, legacy = false)
        val b = Twin(frame, legacy = true)
        val random = Random(seed * 31 + 1)
        var dFrom = 0.0
        var dTo = 0.0
        var added = false
        for (step in 0 until steps) {
            val op = random.nextInt(10)
            val label = "seed $seed, step $step, op $op"
            when (op) {
                0 -> {
                    dFrom = random.nextDouble(-12.0, 12.0); dTo = random.nextDouble(-12.0, 12.0)
                    a.d.filterRange(dFrom, dTo); b.d.filterRange(dFrom, dTo)
                }
                1, 2 -> {
                    // dragged: moved by a little, as the brush of an axis
                    if (a.d.hasFilter) {
                        val delta = random.nextDouble(-1.0, 1.0)
                        dFrom += delta; dTo += delta
                        a.d.filterRange(dFrom, dTo); b.d.filterRange(dFrom, dTo)
                    }
                }
                3 -> {
                    val from = random.nextInt(-2, 42); val to = random.nextInt(-2, 42)
                    a.i.filterRange(from, to); b.i.filterRange(from, to)
                }
                4 -> {
                    val from = "s" + random.nextInt(30).toString().padStart(2, '0')
                    val to = "s" + random.nextInt(30).toString().padStart(2, '0')
                    a.s.filterRange(from, to); b.s.filterRange(from, to)
                }
                5 -> {
                    val chosen = List(random.nextInt(1, 4)) { "c" + random.nextInt(6) }.distinct()
                    a.cat.filterExactIterable(chosen); b.cat.filterExactIterable(chosen)
                }
                6 -> {
                    val chosen = List(random.nextInt(1, 4)) { random.nextInt(10) }.distinct()
                    a.e.filterExactIterable(chosen); b.e.filterExactIterable(chosen)
                }
                7 -> {
                    val which = random.nextInt(5)
                    for (t in listOf(a, b)) listOf(t.d, t.i, t.s, t.cat, t.e)[which].filterAll()
                }
                9 -> {
                    // a timer for a while (the former way), then none again: what was followed is settled first
                    a.subset.setTimer(ImmediateTimer())
                    val from = random.nextInt(-2, 42); val to = random.nextInt(-2, 42)
                    a.i.filterRange(from, to); b.i.filterRange(from, to)
                    a.subset.setTimer(null)
                }
                8 -> {
                    if (!added && step > steps / 3) {
                        added = true
                        for (t in listOf(a, b)) t.follow(t.subset.getDistributionDimension("d", FixedDistributionStrategy<Any?>(8, -10.0, 10.0)))
                    }
                }
            }
            compare(label, a, b)
        }
        assertTrue(a.subset.changesFollowed > steps / 2, "changes followed by their rows: ${a.subset.changesFollowed} of $steps")
        assertEquals(0, b.subset.changesFollowed)
    }

    @Test
    fun sameAsRecomputing() {
        for (seed in 1..6) run(seed, 150)
    }
}
