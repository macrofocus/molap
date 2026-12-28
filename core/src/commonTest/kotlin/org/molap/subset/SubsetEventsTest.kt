/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.filter.FilterEvent
import org.molap.filter.FilterListener
import org.molap.filter.SimpleIndexFilter
import org.molap.search.TextIndex
import org.molap.selection.MutableSelection
import org.molap.selection.SelectionEvent
import org.molap.selection.SelectionListener
import org.molap.selection.SimpleSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith

/** A timer that fires when asked to. */
internal class WaitingTimer : UpdateTimer {
    private val listeners = ArrayList<UpdateTimerListener>()
    private var isWaiting = false
    override fun restart() { isWaiting = true }
    override fun addTimerListener(listener: UpdateTimerListener) { listeners.add(listener) }
    override fun removeTimerListener(listener: UpdateTimerListener) { listeners.remove(listener) }

    /** Whether it was waiting. */
    fun fire(): Boolean = isWaiting.also {
        isWaiting = false
        if (it) for (listener in listeners.toList()) listener.timerTriggered()
    }
}

/** An executor whose steps are made when asked to. */
internal class WaitingExecutor : UpdateExecutor {
    private val commands = ArrayList<UpdateExecutor.Command>()
    override fun scheduleIncremental(command: UpdateExecutor.Command): UpdateExecutor.Cancelable {
        commands.add(command)
        return object : UpdateExecutor.Cancelable {
            override val isCancelled: Boolean get() = command !in commands
            override fun cancel() { commands.remove(command) }
        }
    }

    /** Whether there was a step to make. */
    fun step(): Boolean {
        val command = commands.firstOrNull() ?: return false
        if (!command.execute()) commands.remove(command)
        return true
    }
}

/**
 * What the listeners of a [SubsetDataFrame] are told and read when changes meet: another change made by a listener, a
 * change that waits for a timer or for the steps of an executor, a listener or a reducer that fails.
 */
class SubsetEventsTest {
    private fun small() = MutableColumnStoreDataFrame(
        columnStoreOf(
            "x" to dataColumnOf(Double::class, listOf(0.1, 0.2, 0.8, 0.9)),
            "c" to dataColumnOf(String::class, listOf("a", "b", "a", "b")),
            "d" to dataColumnOf(String::class, listOf("p", "p", "q", "q")),
        )
    )

    @Suppress("UNCHECKED_CAST")
    private fun SubsetDataFrame<Int, String, Any?>.categories(column: String) = getCategoricalDimension(column) as BinningDimension<Int, Any?>

    private fun counts(dimension: BinningDimension<Int, Any?>): Map<Any?, Double> = dimension.bins!!.associateWith { dimension.getActiveDensity(it) }

    private fun listen(dimension: Dimension<Int>, told: (DimensionEvent<Int>) -> Unit) = dimension.addDimensionListener(object : DimensionListener<Int> {
        override fun dimensionChanged(event: DimensionEvent<Int>) = told(event)
        override fun selectedCountChanged() {}
    })

    /** The rows left out, as the events of [dimension] tell. */
    private fun toldBy(dimension: Dimension<Int>) = HashSet<Int>().also { rows ->
        listen(dimension) { event ->
            event.filtered?.let { rows.addAll(it) }
            event.unfiltered?.let { rows.removeAll(it.toSet()) }
        }
    }

    /** What the events of the filter and of each dimension tell adds up when a listener makes another change. */
    @Test
    fun theEventsAddUpWhenAListenerMakesAnotherChange() {
        for (timer in listOf(false, true)) for (change in listOf("the same filter cleared", "the same filter", "another filter", "the dimension removed", "rows")) {
            val output = SimpleIndexFilter<Int>()
            val subset = SubsetDataFrame<Int, String, Any?>(small(), output, null)
            if (timer) subset.setTimer(ImmediateTimer())
            val x = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
            val c = subset.categories("c")
            val d = subset.categories("d")
            val told = HashSet<Int>()
            output.addFilterListener(object : FilterListener<Int> {
                override fun filterChanged(event: FilterEvent<Int>) {
                    told.addAll(event.filtered)
                    told.removeAll(event.unfiltered.toSet())
                }
            })
            val toldByC = toldBy(c)
            val toldByD = toldBy(d)
            var isDone = false
            listen(c) {
                if (!isDone) {
                    isDone = true
                    when (change) {
                        "the same filter cleared" -> x.filterAll()
                        "the same filter" -> x.filterExact(1)
                        "another filter" -> d.filterExact("q")
                        "the dimension removed" -> subset.removeDimension(x)
                        else -> subset.setFilteredRows(listOf(0), "a listener")
                    }
                }
            }
            x.filterExact(0)
            val step = "$change, timer $timer"
            val leftOut = when (change) {
                "the same filter" -> setOf(0, 1)
                "another filter" -> setOf(0, 1, 2, 3)
                "rows" -> setOf(0, 2, 3)
                else -> emptySet()
            }
            assertEquals(leftOut, (0..3).filter { output.isFiltered(it) }.toSet(), step)
            assertEquals<Set<Int>>(leftOut, told, "$step: the filter")
            assertEquals<Set<Int>>(leftOut, toldByC, "$step: c")
            // Not told of its own filter
            assertEquals(if (change == "another filter") setOf(2, 3) else leftOut, toldByD, "$step: d")
        }
    }

    /** The next event tells the rows that come back with those that leave, although the bins are others. */
    @Test
    fun theEventAfterTheBinsReplaced() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val x = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
        val c = subset.categories("c")
        val told = toldBy(x)
        // The second one is told by its rows, not by those left
        c.filterExact("b")
        c.filterExact("a")
        x.distributionStrategy = FixedDistributionStrategy(10, 0.0, 1.0)
        c.filterExact("b")
        assertEquals<Set<Int>>(setOf(0, 2), told)
    }

    /** Every dimension counts the change, tells it and gives its rows, although a reducer of one of them fails. */
    @Test
    fun aReducerThatFails() {
        for (timer in listOf(false, true)) {
            val subset = SubsetDataFrame<Int, String, Any?>(small())
            if (timer) subset.setTimer(ImmediateTimer())
            val x = subset.getOrdinalDimension("x")
            val c = subset.categories("c")
            val d = subset.categories("d")
            var fails = false
            val rows = c.getGroup(object : Reducer<Int, Any?> {
                private val counting = DefaultReducer<Int, Any?>()
                override fun getNumber(row: Int): Number? = counting.getNumber(row)
                override fun add(sums: MutableMap<Any?, Double>, bin: Any?, row: Int): Double = counting.add(sums, bin, row)
                override fun remove(sums: MutableMap<Any?, Double>, bin: Any?, row: Int): Double {
                    if (fails) { fails = false; throw IllegalStateException("fails once") }
                    return counting.remove(sums, bin, row)
                }
            })
            fails = true
            assertFailsWith<IllegalStateException> { x.filterRange(0.0, 0.15) }
            assertEquals(listOf(0), subset.rows().toList(), "timer $timer")
            assertEquals(mapOf<Any?, Double>("p" to 1.0, "q" to 0.0), counts(d), "timer $timer")
            assertEquals(mapOf<Any?, Double>("a" to 1.0, "b" to 0.0), counts(c), "timer $timer")
            assertEquals(listOf(1.0, 0.0), listOf(rows.getValue("a"), rows.getValue("b")), "timer $timer")
            x.filterAll()
            assertEquals(mapOf<Any?, Double>("p" to 2.0, "q" to 2.0), counts(d), "timer $timer")
            assertEquals(mapOf<Any?, Double>("a" to 2.0, "b" to 2.0), counts(c), "timer $timer")
        }
    }

    /** What a listener throws is for the change it is told of, not for the one that another listener makes meanwhile. */
    @Test
    fun aListenerThatFailsWhileAnotherMakesAChange() {
        for (timer in listOf(false, true)) {
            val subset = SubsetDataFrame<Int, String, Any?>(small())
            if (timer) subset.setTimer(ImmediateTimer())
            val x = subset.getOrdinalDimension("x")
            val c = subset.categories("c")
            val d = subset.categories("d")
            var failure: Throwable? = null
            var isDone = false
            listen(c) {
                if (!isDone) {
                    isDone = true
                    failure = runCatching { d.filterExact("p") }.exceptionOrNull()
                }
            }
            listen(d) { throw IllegalStateException("fails") }
            assertFailsWith<IllegalStateException>("timer $timer") { x.filterRange(0.0, 0.85) }
            assertEquals(null, failure, "timer $timer")
            assertEquals(listOf(0, 1), subset.rows().toList(), "timer $timer")
            // The listener of d is not told of the filter of d, that of c fails for it
            isDone = true
            listen(c) { throw IllegalArgumentException("fails too") }
            assertFailsWith<IllegalArgumentException>("timer $timer") { d.filterAll() }
        }
    }

    /** A change is made to the end when a listener of another dimension fails: its own listeners are told of it, too. */
    @Test
    fun theOwnListenersWhenAnotherFails() {
        for (timer in listOf(false, true)) {
            val subset = SubsetDataFrame<Int, String, Any?>(small())
            if (timer) subset.setTimer(ImmediateTimer())
            val x = subset.getOrdinalDimension("x")
            val bins = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
            bins.filterExact(0)
            val told = ArrayList<Any?>()
            listen(x) { told.add(x.to) }
            listen(subset.categories("c")) { throw IllegalStateException("fails") }
            assertFailsWith<IllegalStateException>("timer $timer") { x.filterRange(0.0, 0.15) }
            assertEquals(listOf<Any?>(0.15), told, "timer $timer")
            assertEquals(listOf(0), subset.rows().toList(), "timer $timer")
            listen(bins) { told.add("bins") }
            told.clear()
            assertFailsWith<IllegalStateException>("timer $timer") { bins.distributionStrategy = FixedDistributionStrategy<Any?>(4, 0.0, 1.0) }
            assertEquals(listOf<Any?>("bins"), told, "timer $timer")
            assertEquals(setOf(0, 3), bins.bins!!.toSet(), "timer $timer")
            // Also when a listener told of the clearing chooses bins again
            var chooses = true
            listen(subset.categories("d")) {
                if (chooses && !bins.filterExact!!.isActive) {
                    chooses = false
                    bins.filterExact(0)
                }
            }
            chooses = false
            assertFailsWith<IllegalStateException>("timer $timer") { bins.filterExact(3) }
            chooses = true
            told.clear()
            assertFailsWith<IllegalStateException>("timer $timer") { bins.distributionStrategy = FixedDistributionStrategy<Any?>(4, 0.0, 1.0) }
            assertEquals(listOf<Any?>("bins"), told, "timer $timer")
            assertEquals(false, chooses, "timer $timer")
            assertEquals(listOf(0), subset.rows().toList(), "timer $timer")
            // Its next filters wait for its timer
            val wait = WaitingTimer()
            bins.updateTimer = wait
            bins.filterExact(3)
            assertEquals(listOf(0), subset.rows().toList(), "timer $timer")
            assertFailsWith<IllegalStateException>("timer $timer") { wait.fire() }
            assertEquals(emptyList(), subset.rows().toList(), "timer $timer")
        }
    }

    /**
     * An error goes through at once, the others not told: that of a full stack would otherwise come again from each of
     * them, at each level of it. The next change is right.
     */
    @Test
    fun aListenerThatFailsWithAnError() {
        for (timer in listOf(false, true)) {
            val output = SimpleIndexFilter<Int>()
            val subset = SubsetDataFrame<Int, String, Any?>(small(), output, null)
            if (timer) subset.setTimer(ImmediateTimer())
            val x = subset.getOrdinalDimension("x")
            val c = subset.categories("c")
            val d = subset.categories("d")
            var fails = true
            var told = 0
            val left = HashSet<Int>()
            listen(c) { if (fails) throw Error("fails") }
            listen(d) { told++ }
            output.addFilterListener(object : FilterListener<Int> {
                override fun filterChanged(event: FilterEvent<Int>) {
                    left.addAll(event.filtered)
                    left.removeAll(event.unfiltered.toSet())
                }
            })
            assertFailsWith<Error> { x.filterRange(0.0, 0.15) }
            assertEquals(0, told, "timer $timer")
            fails = false
            x.filterRange(0.0, 0.5)
            assertEquals(1, told, "timer $timer")
            assertEquals<Set<Int>>(setOf(2, 3), left, "timer $timer")
            assertEquals(listOf(0, 1), subset.rows().toList(), "timer $timer")
            assertEquals(mapOf<Any?, Double>("p" to 2.0, "q" to 0.0), counts(d), "timer $timer")
        }
    }

    /** A listener of the data frame told of its rows before the subset changes the filters. */
    @Test
    fun theFiltersChangedBeforeTheSubsetIsToldOfTheRows() {
        for (added in listOf(true, false)) {
            val frame = AppendableDataFrame(listOf("c" to String::class, "d" to String::class))
            frame.append(List(6) { listOf(if (it % 2 == 0) "a" else "b", if (it < 3) "p" else "q") })
            var change: (() -> Unit)? = null
            frame.addDataFrameListener(object : DataFrameListener<Int, String> {
                override fun dataFrameChanged(event: DataFrameEvent<Int, String>) { change?.invoke() }
            })
            val subset = SubsetDataFrame<Int, String, Any?>(frame)
            val c = subset.categories("c")
            val d = subset.categories("d")
            d.filterExact("q")
            c.filterExact("a")
            change = { d.filterExact("p"); c.filterAll() }
            if (added) frame.append(listOf(listOf("a", "p"))) else frame.removeFirst(2)
            assertEquals(if (added) listOf(0, 1, 2, 6) else listOf(0), subset.rows().toList())
            assertEquals(if (added) mapOf<Any?, Double>("a" to 3.0, "b" to 1.0) else mapOf("a" to 1.0, "b" to 0.0), counts(c))
            assertEquals(if (added) mapOf<Any?, Double>("p" to 4.0, "q" to 3.0) else mapOf("p" to 1.0, "q" to 3.0), counts(d))
        }
    }

    /** The same when it removes a dimension that filters, or takes the executor away: the rows told are those of now. */
    @Test
    fun aDimensionRemovedBeforeTheSubsetIsToldOfTheRows() {
        for (executor in listOf(false, true)) {
            val frame = AppendableDataFrame(listOf("c" to String::class, "d" to String::class, "x" to Double::class))
            frame.append(List(6) { listOf(if (it % 2 == 0) "a" else "b", if (it < 3) "p" else "q", it / 6.0) })
            var change: (() -> Unit)? = null
            frame.addDataFrameListener(object : DataFrameListener<Int, String> {
                override fun dataFrameChanged(event: DataFrameEvent<Int, String>) { change?.invoke() }
            })
            val subset = SubsetDataFrame<Int, String, Any?>(frame)
            val c = subset.categories("c")
            val x = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
            if (executor) subset.setExecutor(WaitingExecutor())
            subset.categories("d").filterExact("q")
            x.filterExact(0)
            val told = HashSet<Int>()
            listen(c) { event -> for (rows in listOf(event.filtered, event.unfiltered)) rows?.let { told.addAll(it) } }
            change = { if (executor) subset.setExecutor(null) else subset.removeDimension(x) }
            frame.removeFirst(3)
            assertEquals<Set<Int>>(emptySet(), told - frame.rows().toSet(), "executor $executor")
            assertEquals(if (executor) emptyList() else listOf(0, 1, 2), subset.rows().toList(), "executor $executor")
            assertEquals(if (executor) mapOf<Any?, Double>("a" to 0.0, "b" to 0.0) else mapOf("a" to 1.0, "b" to 2.0), counts(c), "executor $executor")
        }
    }

    /** The filter of a dimension that waits for its timer is of no effect until then, whatever is read or changed. */
    @Test
    fun aFilterThatWaitsForTheTimerOfItsDimension() {
        val frame = small()
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val c = subset.categories("c")
        val d = subset.categories("d")
        val timer = WaitingTimer()
        c.updateTimer = timer
        frame.setValueAt(0, "x", 0.3)
        c.filterExact("a")
        // Makes the index of c
        subset.getOrdinalDimension("x").filterRange(0.0, 0.85)
        assertEquals(listOf(0, 1, 2), subset.rows().toList())
        assertEquals(mapOf<Any?, Double>("p" to 2.0, "q" to 1.0), counts(d))
        timer.fire()
        assertEquals(listOf(0, 2), subset.rows().toList())
        assertEquals(mapOf<Any?, Double>("p" to 1.0, "q" to 1.0), counts(d))
    }

    /** Two filters changed before the steps of the executor: each dimension counts both, but its own. */
    @Test
    fun theStepsOfAnExecutorAfterTwoChanges() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val c = subset.categories("c")
        val d = subset.categories("d")
        val executor = WaitingExecutor()
        subset.setExecutor(executor)
        c.filterExact("a")
        d.filterExact("p")
        while (executor.step()) { }
        assertEquals(mapOf<Any?, Double>("p" to 1.0, "q" to 1.0), counts(d))
        assertEquals(mapOf<Any?, Double>("a" to 1.0, "b" to 1.0), counts(c))
        // What is still to be counted is, once there is no executor any more
        c.filterAll()
        subset.setExecutor(null)
        assertEquals(mapOf<Any?, Double>("p" to 2.0, "q" to 2.0), counts(d))
    }

    /** A dimension removed before its step, then rows: the step is no longer made. */
    @Test
    fun theStepsOfAnExecutorAfterADimensionIsRemoved() {
        val frame = AppendableDataFrame(listOf("c" to String::class, "x" to Double::class))
        frame.append(List(6) { listOf(if (it % 2 == 0) "a" else "b", it / 6.0) })
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val c = subset.categories("c")
        val x = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
        x.getGroup(DefaultReducer())
        val executor = WaitingExecutor()
        subset.setExecutor(executor)
        c.filterExact("a")
        subset.removeDimension(x)
        frame.removeFirst(3)
        while (executor.step()) { }
        assertEquals(listOf(1), subset.rows().toList())
    }

    /** The rows selected are counted once, also when a listener told of the selection before the dimension reads them. */
    @Test
    fun theSelectedRowsAreCountedOnce() {
        val frame = small()
        val selection = SimpleSelection<Int>()
        val subset = SubsetDataFrame<Int, String, Any?>(frame, SimpleIndexFilter(), selection)
        val c = subset.categories("c")
        val d = subset.categories("d")
        c.addDimensionListener(object : DimensionListener<Int> {
            override fun dimensionChanged(event: DimensionEvent<Int>) {}
            override fun selectedCountChanged() { for (bin in d.bins!!) d.getSelectionDensity(bin) }
        })
        // The bins of d are made again when they are read
        frame.setValueAt(3, "x", 0.7)
        selection.setSelectedState(0, true)
        assertEquals(1.0, d.getSelectionDensity("p"))
        selection.setSelectedState(0, false)
        assertEquals(0.0, d.getSelectionDensity("p"))
    }

    /** The rows selected that the data frame below leaves out are not counted until they are back. */
    @Test
    fun theSelectedRowsLeftOutBelow() {
        val selection = SimpleSelection<Int>()
        val below = SubsetDataFrame<Int, String, Any?>(small())
        val c = SubsetDataFrame<Int, String, Any?>(below, SimpleIndexFilter(), selection).categories("c")
        below.categories("d").filterExact("p")
        assertEquals(0.0, c.getSelectionDensity("a"))
        selection.setSelectedState(2, true)
        assertEquals(0.0, c.getSelectionDensity("a"))
        below.categories("d").filterAll()
        assertEquals(1.0, c.getSelectionDensity("a"))
    }

    /** A listener of the selection that fails: the dimensions told after it count the selected rows all the same. */
    @Test
    fun aListenerOfTheSelectionThatFails() {
        val selection = SimpleSelection<Int>()
        selection.addSelectionListener(object : SelectionListener<Int> {
            override fun selectionChanged(event: SelectionEvent<Int>) = throw IllegalStateException("fails")
        })
        val c = SubsetDataFrame<Int, String, Any?>(small(), SimpleIndexFilter(), selection).categories("c")
        var told = 0
        for (fails in listOf(true, false)) c.addDimensionListener(object : DimensionListener<Int> {
            override fun dimensionChanged(event: DimensionEvent<Int>) {}
            override fun selectedCountChanged() {
                told++
                if (fails) throw IllegalArgumentException("fails too")
            }
        })
        assertEquals(0.0, c.getSelectionDensity("a"))
        assertFailsWith<IllegalStateException> { selection.setSelectedIterable(listOf(0, 1, 2)) }
        assertEquals(listOf(2.0, 1.0), listOf("a", "b").map { c.getSelectionDensity(it) })
        assertEquals(2, told)
    }

    /** An update that waits for the timer of the subset is not lost with it: made at once without one, else by the new one. */
    @Test
    fun anotherTimerWhileAnUpdateWaits() {
        for (other in listOf(null, ImmediateTimer(), WaitingTimer())) {
            val output = SimpleIndexFilter<Int>()
            val subset = SubsetDataFrame<Int, String, Any?>(small(), output, null)
            val first = WaitingTimer()
            subset.setTimer(first)
            subset.categories("c").filterExact("a")
            assertEquals(4, subset.rowCount)
            subset.setTimer(other)
            if (other is WaitingTimer) {
                assertEquals(4, subset.rowCount)
                // The former one is of no effect any more
                first.fire()
                assertEquals(4, subset.rowCount)
                assertEquals(true, other.fire())
            }
            assertEquals(listOf(0, 2), subset.rows().toList(), "$other")
            assertEquals(2, output.filteredCount, "$other")
            // Made once
            var told = 0
            output.addFilterListener(object : FilterListener<Int> {
                override fun filterChanged(event: FilterEvent<Int>) { told++ }
            })
            subset.setTimer(null)
            assertEquals(0, told, "$other")
        }
    }

    /** The same of a filter that waits for the timer of its dimension. */
    @Test
    fun anotherTimerOfADimensionWhileItsFilterWaits() {
        for (other in listOf(null, ImmediateTimer(), WaitingTimer())) {
            val frame = small()
            val subset = SubsetDataFrame<Int, String, Any?>(frame)
            val c = subset.categories("c")
            val x = subset.getOrdinalDimension("x")
            val search = subset.getSearchDimension()
            val first = WaitingTimer()
            for (dimension in listOf<Dimension<Int>>(c, x, search)) dimension.updateTimer = first
            for ((dimension, filter, rows) in listOf<Triple<Dimension<Int>, () -> Unit, List<Int>>>(
                Triple(c, { c.filterExact("a") }, listOf(0, 2)),
                Triple(x, { x.filterRange(0.0, 0.85) }, listOf(0, 1, 2)),
                Triple(search, { search.search("p", TextIndex.of(frame, listOf("d"))) }, listOf(0, 1)),
            )) {
                filter()
                assertEquals(4, subset.rowCount)
                dimension.updateTimer = other
                if (other is WaitingTimer) {
                    first.fire()
                    assertEquals(4, subset.rowCount)
                    assertEquals(true, other.fire())
                }
                assertEquals(rows, subset.rows().toList(), "${dimension.name}, $other")
                dimension.updateTimer = null
                dimension.filterAll()
            }
        }
    }

    /** A filter that waits for the timer of its dimension when that is removed is in force once it is added again. */
    @Test
    fun aFilterThatWaitsWhenItsDimensionIsRemoved() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val x = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
        val timer = WaitingTimer()
        x.updateTimer = timer
        x.filterExact(1)
        subset.removeDimension(x)
        timer.fire()
        assertEquals(4, subset.rowCount)
        subset.addDimension(x)
        assertEquals(listOf(2, 3), subset.rows().toList())
    }

    /** A step of the executor that fails, after which it makes no other: the dimensions left count the change when they are read. */
    @Test
    fun aStepOfAnExecutorThatFails() {
        for (goesOn in listOf(false, true)) {
            var steps: UpdateExecutor.Command? = null
            val subset = SubsetDataFrame<Int, String, Any?>(small())
            subset.setExecutor(object : UpdateExecutor {
                override fun scheduleIncremental(command: UpdateExecutor.Command): UpdateExecutor.Cancelable? {
                    steps = command
                    return null
                }
            })
            val x = subset.getOrdinalDimension("x")
            val c = subset.categories("c")
            val d = subset.categories("d")
            val rows = d.getGroup(DefaultReducer())
            var fails = true
            listen(c) { if (fails) throw IllegalStateException("fails") }
            val told = toldBy(d)
            x.filterRange(0.0, 0.15)
            assertFailsWith<IllegalStateException> { steps!!.execute() }
            fails = false
            if (goesOn) while (steps!!.execute()) { }
            assertEquals(mapOf<Any?, Double>("p" to 1.0, "q" to 0.0), counts(d), "goes on: $goesOn")
            assertEquals(1.0, rows.getValue("p"), "goes on: $goesOn")
            assertEquals(mapOf<Any?, Double>("a" to 1.0, "b" to 0.0), counts(c), "goes on: $goesOn")
            // The next change tells both
            x.filterRange(0.0, 0.5)
            while (steps!!.execute()) { }
            assertEquals(mapOf<Any?, Double>("p" to 2.0, "q" to 0.0), counts(d), "goes on: $goesOn")
            assertEquals<Set<Int>>(setOf(2, 3), told, "goes on: $goesOn")
        }
    }

    /** A listener of the output filter that fails, then one of the data frame: the exception is that of the first. */
    @Test
    fun theFirstExceptionIsTheOneThrown() {
        for (timer in listOf(false, true)) {
            val output = SimpleIndexFilter<Int>()
            val subset = SubsetDataFrame<Int, String, Any?>(small(), output, null)
            if (timer) subset.setTimer(ImmediateTimer())
            output.addFilterListener(object : FilterListener<Int> {
                override fun filterChanged(event: FilterEvent<Int>) = throw IllegalStateException("the filter")
            })
            subset.addDataFrameListener(object : DataFrameListener<Int, String> {
                override fun dataFrameChanged(event: DataFrameEvent<Int, String>) = throw IllegalArgumentException("the data frame")
            })
            assertFailsWith<IllegalStateException>("timer $timer") { subset.categories("c").filterExact("a") }
            assertEquals(listOf(0, 2), subset.rows().toList())
        }
    }

    /** A dimension removed is no longer told of the selection, nor one that could not be made; one added again is. */
    @Test
    fun theDimensionsToldOfTheSelection() {
        val listeners = ArrayList<SelectionListener<Int>>()
        val selection = object : MutableSelection<Int> by SimpleSelection<Int>() {
            override fun addSelectionListener(listener: SelectionListener<Int>) { listeners.add(listener) }
            override fun removeSelectionListener(listener: SelectionListener<Int>) { listeners.remove(listener) }
        }
        val subset = SubsetDataFrame<Int, String, Any?>(small(), SimpleIndexFilter(), selection)
        subset.categories("c")
        assertEquals(1, listeners.size)
        repeat(3) { assertFails { subset.getCategoricalDimension("nope") } }
        assertFails { subset.getDistributionDimension("nope", FixedDistributionStrategy<Any?>(2, 0.0, 1.0)) }
        assertEquals(1, listeners.size)
        val x = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
        assertEquals(2, listeners.size)
        repeat(2) { subset.removeDimension(x) }
        assertEquals(1, listeners.size)
        repeat(2) { subset.addDimension(x) }
        assertEquals(2, listeners.size)
    }
}
