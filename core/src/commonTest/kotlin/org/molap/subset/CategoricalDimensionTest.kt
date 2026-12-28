/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.DataFrame
import org.molap.dataframe.DefaultDataFrame
import org.molap.dataframe.toDataFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CategoricalDimensionTest {
    private class Oil(val region: String, val area: String)
    private class Item(val region: String?, val x: Double = 0.0)

    private val oils = listOf(
        Oil("North", "Liguria"),
        Oil("North", "Umbria"),
        Oil("Sardinia", "Coast-Sardinia"),
        Oil("South", "Sicily"),
        Oil("South", "Calabria"),
    )

    /** Filtering a category of another dimension, then removing that filter, makes all the categories active again. */
    @Test
    fun activeBinsAfterFilteringAndUnfilteringAnotherDimension() {
        val dataFrame: DataFrame<Int, String, Any?> = DefaultDataFrame(oils.toDataFrame<Oil, String> {
            column("Region") { it.region }
            column("Area") { it.area }
        })
        val subsetDataFrame = SubsetDataFrame(dataFrame)
        val region = subsetDataFrame.getCategoricalDimension("Region")
        val area = subsetDataFrame.getCategoricalDimension("Area")
        assertEquals(setOf("North", "Sardinia", "South"), region.activeBins!!.toSet())

        area.filterExact("Sicily")
        assertEquals(setOf("South"), region.activeBins!!.toSet())
        assertEquals(setOf("North", "Sardinia", "South"), region.bins!!.toSet())

        area.filterAll()
        assertEquals(setOf("North", "Sardinia", "South"), region.activeBins!!.toSet())
        assertEquals(setOf("North", "Sardinia", "South"), region.bins!!.toSet())
    }

    /**
     * The rows without a value are a bin as the others: kept alone, kept with other values, or left out, the clause
     * saying so with IS NULL.
     */
    @Test
    fun theNullBinIsFilterable() {
        val regions = listOf("North", null, "South", null, "North").map { Item(it) }
        val dataFrame: DataFrame<Int, String, Any?> = DefaultDataFrame(regions.toDataFrame<Item, String> {
            column("Region") { it.region }
        })
        val subset = SubsetDataFrame(dataFrame)
        val region = subset.getCategoricalDimension("Region")
        assertTrue(region.bins!!.toSet().contains(null))

        region.filterExact(null)
        assertTrue(region.filterExact!!.isSelected(null))
        assertEquals(listOf(1, 3), subset.rows().map { dataFrame.getRowAddress(it) })
        assertEquals("[Region] IS NULL", subset.expression)

        region.filterExact!!.setSelectedState("North", true)
        assertEquals(listOf(0, 1, 3, 4), subset.rows().map { dataFrame.getRowAddress(it) })
        assertEquals("([Region] IS NULL OR [Region] = 'North')", subset.expression)

        region.filterExact!!.setSelectedState(null, false)
        assertEquals(listOf(0, 4), subset.rows().map { dataFrame.getRowAddress(it) })

        region.filterAll()
        assertEquals(5, subset.rowCount)
    }

    /** A range set on an ordinal dimension is told to its listeners, whoever set it. */
    @Test
    fun anOrdinalDimensionTellsItsRange() {
        val dataFrame: DataFrame<Int, String, Any?> = DefaultDataFrame((0 until 10).map { Item(null, it.toDouble()) }.toDataFrame<Item, String> {
            column("x") { it.x }
        })
        val subset = SubsetDataFrame(dataFrame)
        val x = subset.getOrdinalDimension("x")
        var told = 0
        val listener = object : DimensionListener<Int> {
            override fun dimensionChanged(event: DimensionEvent<Int>) {
                told++
            }

            override fun selectedCountChanged() {}
        }
        x.addDimensionListener(listener)
        x.filterRange(2.0, 5.0)
        assertEquals(1, told)
        assertEquals(4, subset.rowCount)
        x.filterAll()
        assertEquals(2, told)
    }
}
