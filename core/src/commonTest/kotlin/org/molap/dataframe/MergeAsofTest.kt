/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime

/** mergeAsof: the rows pandas 3.1's merge_asof pairs. */
class MergeAsofTest {
    @AfterTest
    fun reset() {
        ParallelGroups.forced = false
    }

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    private val left = columnStoreOf("t" to dataColumnOf(Int::class, listOf(1, 5, 10)), "a" to dataColumnOf("x", "y", "z"))
    private val right = columnStoreOf("t" to dataColumnOf(Int::class, listOf(0, 5, 5, 7, 9, 11)), "b" to dataColumnOf(Int::class, listOf(10, 51, 52, 70, 90, 110)))

    @Test
    fun directions() {
        val backward = left.mergeAsof(right, "t")
        assertEquals(listOf("t", "a", "b"), backward.columns().toList())
        assertEquals(listOf(1, 5, 10), values(backward, "t"))
        assertEquals(listOf(10, 52, 90), values(backward, "b"))
        assertEquals(listOf(51, 51, 110), values(left.mergeAsof(right, "t", direction = AsofDirection.FORWARD), "b"))
        assertEquals(listOf(10, 52, 90), values(left.mergeAsof(right, "t", direction = AsofDirection.NEAREST), "b"))
    }

    @Test
    fun withoutExactMatches() {
        assertEquals(listOf(10, 10, 90), values(left.mergeAsof(right, "t", allowExactMatches = false), "b"))
        assertEquals(listOf(51, 70, 110), values(left.mergeAsof(right, "t", direction = AsofDirection.FORWARD, allowExactMatches = false), "b"))
        assertEquals(listOf(10, 70, 90), values(left.mergeAsof(right, "t", direction = AsofDirection.NEAREST, allowExactMatches = false), "b"))
    }

    @Test
    fun withinATolerance() {
        assertEquals(listOf(10, 52, 90), values(left.mergeAsof(right, "t", tolerance = 1), "b"))
        assertEquals(listOf(null, 51, 110), values(left.mergeAsof(right, "t", direction = AsofDirection.FORWARD, tolerance = 1), "b"))
        assertEquals(listOf(null, 52, null), values(left.mergeAsof(right, "t", tolerance = 0.5), "b"))
    }

    @Test
    fun theClosestBeforeWhenTwoAreAsClose() {
        val l = columnStoreOf("t" to doubleColumnOf(2.0), "a" to dataColumnOf("q"))
        val r = columnStoreOf("t" to doubleColumnOf(1.0, 3.0), "b" to dataColumnOf(Int::class, listOf(1, 3)))
        assertEquals(listOf(1), values(l.mergeAsof(r, "t", direction = AsofDirection.NEAREST), "b"))
    }

    @Test
    fun quotesOfTheSameSymbol() {
        fun at(s: String) = LocalDateTime.parse("2026-01-01T10:00:$s")
        // unsorted on both sides: the rows of the left stay in their order
        val trades = columnStoreOf(
            "time" to dataColumnOf(LocalDateTime::class, listOf("08", "01", "07", "03").map(::at)),
            "sym" to dataColumnOf("B", "A", "A", "B"),
            "px" to doubleColumnOf(4.0, 1.0, 3.0, 2.0),
        )
        val quotes = columnStoreOf(
            "time" to dataColumnOf(LocalDateTime::class, listOf("05", "00", "06", "02").map(::at)),
            "sym" to dataColumnOf("A", "A", "C", "B"),
            "bid" to doubleColumnOf(2.9, 0.9, 9.9, 1.9),
        )
        val merged = trades.mergeAsof(quotes, "time", "sym")
        assertEquals(listOf("time", "sym", "px", "bid"), merged.columns().toList())
        assertEquals(listOf(4.0, 1.0, 3.0, 2.0), values(merged, "px"))
        assertEquals(listOf(1.9, 0.9, 2.9, 1.9), values(merged, "bid"))
        assertEquals(listOf(null, 0.9, 2.9, 1.9), values(trades.mergeAsof(quotes, "time", "sym", tolerance = 2.seconds), "bid"))
    }

    @Test
    fun keysOfOtherNames() {
        val prices = columnStoreOf("day" to dataColumnOf(LocalDate::class, listOf(LocalDate(2026, 3, 2), LocalDate(2026, 3, 20))), "p" to doubleColumnOf(1.0, 2.0))
        val rates = columnStoreOf(
            "from" to dataColumnOf(LocalDate::class, listOf(LocalDate(2026, 3, 1), LocalDate(2026, 3, 15))),
            "rate" to doubleColumnOf(0.9, 0.95),
        )
        val merged = prices.mergeAsof(rates, "day", rightOn = "from")
        assertEquals(listOf("day", "p", "rate"), merged.columns().toList())
        assertEquals(listOf(0.9, 0.95), values(merged, "rate"))
        assertEquals(listOf(0.9, null), values(prices.mergeAsof(rates, "day", rightOn = "from", tolerance = 3.days), "rate"))
    }

    @Test
    fun nullsNeverMatch() {
        val l = columnStoreOf("t" to dataColumnOf(Double::class, listOf(1.0, null, 3.0)), "k" to dataColumnOf("a", "a", null))
        val r = columnStoreOf("t" to dataColumnOf(Double::class, listOf(0.0, null)), "k" to dataColumnOf("a", "a"), "v" to doubleColumnOf(1.0, 2.0))
        assertEquals(listOf(1.0, null, null), values(l.mergeAsof(r, "t", "k"), "v"))
        val any = l.mergeAsof(r, "t", onCollision = { "$it of quotes" })
        assertEquals(listOf("t", "k", "k of quotes", "v"), any.columns().toList())
        assertEquals(listOf(1.0, null, 1.0), values(any, "v"))
    }

    @Test
    fun matchesAgainAfterAChange() {
        val quotes = MutableColumnStoreDataFrame(right)
        val merged = left.mergeAsof(quotes, "t")
        assertEquals(listOf(10, 52, 90), values(merged, "b"))
        quotes.setValueAt(4, "t", 12)
        assertEquals(listOf(10, 52, 70), values(merged, "b"))
    }

    @Test
    fun rejectsKeysThatCannotBeCompared() {
        assertFailsWith<IllegalArgumentException> { left.mergeAsof(right, "a", rightOn = "b") }
        assertFailsWith<IllegalArgumentException> { left.mergeAsof(right, "t", tolerance = 1.seconds) }
        assertFailsWith<IllegalArgumentException> { left.mergeAsof(right, "t", tolerance = -1) }
        assertFailsWith<IllegalArgumentException> { left.mergeAsof(right, "missing") }
    }

    /**
     * The rows of random series matched as by looking at every right row: series of very different sizes, the left keys
     * mostly later and later within a series (as the search steps on from where it last found one) but at times
     * earlier, repeated keys on the right, nulls among the keys and the series, infinite left keys; every direction,
     * with and without exact matches and a tolerance; in chunks (forced) and not.
     */
    @Test
    fun asByLookingAtEveryRow() {
        val random = Random(5)
        for (n in listOf(1, 10, 300, 2_000)) {
            fun series() = if (random.nextInt(40) == 0) null else "s${(random.nextDouble().let { it * it } * 12).toInt()}"
            val rightKeys = List(n) { if (random.nextInt(40) == 0) null else random.nextInt(0, 400).toDouble() }
            val rightSeries = List(n) { series() }
            var last = 0.0
            val leftKeys = List(n) {
                last += random.nextDouble(0.0, 1.0)
                when (random.nextInt(60)) {
                    0 -> null
                    1 -> Double.POSITIVE_INFINITY
                    2 -> Double.NEGATIVE_INFINITY
                    3, 4 -> random.nextDouble(0.0, 400.0)
                    else -> random.nextInt(0, 2).toDouble() + last * 400.0 / n
                }
            }
            val leftSeries = List(n) { series() }
            val l = columnStoreOf("s" to dataColumnOf(String::class, leftSeries), "t" to dataColumnOf(Double::class, leftKeys))
            val r = columnStoreOf("s" to dataColumnOf(String::class, rightSeries), "t" to dataColumnOf(Double::class, rightKeys), "row" to dataColumnOf(Int::class, List(n) { it }))
            for (direction in AsofDirection.entries) for (exact in listOf(true, false)) for (tolerance in listOf(null, 3.0)) {
                val expected = List(n) { i ->
                    val x = leftKeys[i]
                    val s = leftSeries[i]
                    if (x == null || s == null) return@List null
                    val candidates = (0 until n).filter { rightSeries[it] == s && rightKeys[it] != null }
                    val before = candidates.filter { if (exact) rightKeys[it]!! <= x else rightKeys[it]!! < x }
                        .maxWithOrNull(compareBy<Int> { rightKeys[it]!! }.thenBy { it })
                    val after = candidates.filter { if (exact) rightKeys[it]!! >= x else rightKeys[it]!! > x }
                        .minWithOrNull(compareBy<Int> { rightKeys[it]!! }.thenBy { it })
                    fun within(j: Int?) = j?.takeIf { (x - rightKeys[it]!!).let { d -> kotlin.math.abs(d) <= (tolerance ?: Double.POSITIVE_INFINITY) } }
                    val b = within(before)
                    val a = within(after)
                    when (direction) {
                        AsofDirection.BACKWARD -> b
                        AsofDirection.FORWARD -> a
                        AsofDirection.NEAREST -> if (b == null) a else if (a == null) b
                            else if (x - rightKeys[b]!! <= rightKeys[a]!! - x) b else a
                    }
                }
                for (forced in listOf(false, true)) {
                    ParallelGroups.forced = forced
                    val matched = l.mergeAsof(r, "t", "s", direction = direction, tolerance = tolerance, allowExactMatches = exact)
                    assertEquals(expected, values(matched, "row"), "$n rows, $direction, exact $exact, tolerance $tolerance, forced $forced")
                }
            }
        }
    }
}
