/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.filter.FilterEvent
import org.molap.filter.FilterListener
import org.molap.filter.SimpleIndexFilter
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** On the JVM only: elsewhere a full stack is not always an error that a test can catch. */
class EndlessListenersTest {
    /** Listeners that change each other's filter for ever fail once the stack is full, rather than again at each level of it. */
    @Test
    fun theStackOverflowGoesThrough() {
        for (timer in listOf(false, true)) {
            val output = SimpleIndexFilter<Int>()
            val subset = SubsetDataFrame<Int, String, Any?>(
                columnStoreOf(*listOf("a", "b", "c").map { it to dataColumnOf(String::class, listOf("p", "q", "p", "q")) }.toTypedArray()),
                output,
                null
            )
            if (timer) subset.setTimer(ImmediateTimer())
            val dimensions = listOf("a", "b", "c").map { subset.getCategoricalDimension(it) }
            var told = 0
            // Stopped, were it not to end
            fun toggle(k: Int) {
                if (told++ < CALLS) dimensions[k].filterExact(if (dimensions[k].filterExact!!.isSelected("p")) "q" else "p")
            }
            for ((k, dimension) in dimensions.withIndex()) dimension.addDimensionListener(object : DimensionListener<Int> {
                override fun dimensionChanged(event: DimensionEvent<Int>) = toggle((k + 1) % 3)
                override fun selectedCountChanged() {}
            })
            output.addFilterListener(object : FilterListener<Int> {
                override fun filterChanged(event: FilterEvent<Int>) = toggle(0)
            })
            var failure: Throwable? = null
            // A stack of a known size, which far fewer calls fill
            Thread(null, { failure = runCatching { toggle(1) }.exceptionOrNull() }, "small stack", 512L * 1024).apply { start(); join() }
            assertIs<StackOverflowError>(failure)
            assertTrue(told < CALLS, "$told calls, timer $timer")
        }
    }

    private companion object {
        const val CALLS = 5_000
    }
}
