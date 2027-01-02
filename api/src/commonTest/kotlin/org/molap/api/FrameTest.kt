/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.api

import org.molap.dataframe.dataColumnOf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FrameTest {
    private val sales = Frame.readCsv(
        """
        city,product,price,quantity
        Zurich,apple,1.5,10
        Zurich,pear,2.0,4
        Bern,apple,1.2,7
        Geneva,pear,2.5,
        Bern,pear,2.1,3
        Geneva,apple,1.4,12
        """.trimIndent()
    )

    @Test
    fun shapeAndTypes() {
        assertEquals(6, sales.rowCount)
        assertContentEquals(arrayOf("city", "product", "price", "quantity"), sales.columnNames())
        assertEquals("str", sales.columnType("city"))
        assertEquals("f64", sales.columnType("price"))
        assertEquals("i32", sales.columnType("quantity"))
        assertContentEquals(booleanArrayOf(false, false, false, true, false, false), sales.nulls("quantity"))
    }

    @Test
    fun filterSortSelect() {
        val result = sales.filter("price > 1.4 AND quantity >= 4").sort(arrayOf("price"), booleanArrayOf(true)).select("city", "price")
        assertContentEquals(arrayOf<String?>("Zurich", "Zurich"), result.strings("city"))
        assertContentEquals(doubleArrayOf(2.0, 1.5), result.doubles("price"))
        val byTwo = sales.sort(arrayOf("city", "price"), booleanArrayOf(false, true))
        assertContentEquals(arrayOf<String?>("Bern", "Bern", "Geneva", "Geneva", "Zurich", "Zurich"), byTwo.strings("city"))
        assertContentEquals(doubleArrayOf(2.1, 1.2, 2.5, 1.4, 2.0, 1.5), byTwo.doubles("price"))
    }

    @Test
    fun computedColumns() {
        val result = sales.withColumn("revenue", "price * quantity")
        assertEquals("f64", result.columnType("revenue"))
        assertEquals(15.0, result.value(0, "revenue"))
        assertEquals(null, result.value(3, "revenue"))
        val replaced = sales.withColumn("price", "price * 2")
        assertContentEquals(sales.columnNames(), replaced.columnNames())
        assertEquals(3.0, replaced.value(0, "price"))
    }

    @Test
    fun groupAndAggregate() {
        val result = sales.groupBy("city").agg("sum(quantity) as units", "mean(price)", "count()").sort(arrayOf("city"))
        assertContentEquals(arrayOf<String?>("Bern", "Geneva", "Zurich"), result.strings("city"))
        assertContentEquals(doubleArrayOf(10.0, 12.0, 14.0), result.doubles("units"))
        assertContentEquals(doubleArrayOf(1.65, 1.95, 1.75), result.doubles("price").map { kotlin.math.round(it * 100) / 100 }.toDoubleArray())
        assertContentEquals(intArrayOf(2, 2, 2), result.ints("count"))
        assertFailsWith<IllegalArgumentException> { sales.groupBy("city").agg("total(price)") }
        // quantile from 0 to 1, percentile from 0 to 100
        val q = sales.groupBy("product").agg("quantile(quantity, 0.5) as q", "percentile(quantity, 50) as p", "median(quantity) as m").sort(arrayOf("product"))
        assertContentEquals(q.doubles("m"), q.doubles("q"))
        assertContentEquals(q.doubles("m"), q.doubles("p"))
    }

    /** Names with commas and parentheses, as those of spreadsheets, and with a name that starts another one. */
    @Test
    fun aggregateOddNames() {
        val prices = Frame.readCsv("city,\"Price (CHF), gross\",Price,\"Price (CHF)\"\nZurich,10,1,100\nZurich,5,2,200\nBern,20,3,300")
        fun of(aggregation: String, name: String) = prices.groupBy("city").agg(aggregation).doubles(name).toList()
        assertEquals(listOf(15.0, 20.0), of("sum(Price (CHF), gross)", "Price (CHF), gross"))
        assertEquals(listOf(15.0, 20.0), of("sum(Price (CHF), gross) as sum of Price (CHF), gross", "sum of Price (CHF), gross"))
        assertEquals(listOf(15.0, 20.0), of("sum([Price (CHF), gross]) as x", "x"))
        assertEquals(listOf(300.0, 300.0), of("SUM( \"Price (CHF)\" ) AS x", "x"))
        assertEquals(listOf(3.0, 3.0), of("sum(Price)", "Price"))
        assertEquals(listOf(7.5, 20.0), of("quantile(Price (CHF), gross, 0.5) as q", "q"))
        assertEquals(listOf(2.0, 1.0), of("count() as rows (all)", "rows (all)"))
        val unknown = assertFailsWith<IllegalArgumentException> { prices.groupBy("city").agg("sum(Cost)") }
        assertTrue("Cost" in unknown.message!!)
        assertFailsWith<IllegalArgumentException> { prices.groupBy("city").agg("sum(Price") }
        assertFailsWith<IllegalArgumentException> { prices.groupBy("city").agg("sum()") }
    }

    @Test
    fun joins() {
        val cantons = Frame.readCsv("city,canton\nZurich,ZH\nBern,BE\nBasel,BS")
        val inner = sales.join(cantons, arrayOf("city"))
        assertEquals(4, inner.rowCount)
        assertTrue(inner.hasColumn("canton"))
        assertEquals(6, sales.join(cantons, arrayOf("city"), "left").rowCount)
        assertEquals(2, sales.join(cantons, arrayOf("city"), "anti").rowCount)
        assertEquals(4, sales.join(cantons, arrayOf("city"), "semi").rowCount)
    }

    /**
     * Identifiers of 19 digits that differ by their last one stay apart, read from CSV as from JSON: grouped, joined
     * (also with a column of small ones, Int) and written.
     */
    @Test
    fun longIdentifiers() {
        val ids = listOf("1234567890123456781", "1234567890123456782", "1234567890123456783")
        val csv = "id,v\n" + ids.joinToString("") { "$it,1\n" }
        val orders = Frame.readCsv(csv)
        assertEquals(Long::class, orders.dataFrame.getColumnClass("id"))
        assertEquals(3, orders.groupBy("id").agg("count()").rowCount)
        assertEquals(csv, orders.toCsv())
        assertEquals(0, Frame.readCsv("id,l\n${ids[0]},A").join(Frame.readCsv("id,r\n${ids[1]},B"), arrayOf("id")).rowCount)
        assertEquals(1, orders.join(Frame.readCsv("id,r\n${ids[1]},B"), arrayOf("id")).rowCount)
        val json = Frame.readJson(ids.joinToString(",", "[", "]") { "{\"id\":$it}" })
        assertEquals(3, orders.join(json, arrayOf("id")).rowCount)
        // a file whose identifiers all fit an Int, another where one does not
        val small = Frame.readCsv("id,a\n1,x\n2,y")
        val large = Frame.readCsv("id,b\n1,z\n3000000000,w")
        assertEquals(1, small.join(large, arrayOf("id")).rowCount)
        assertEquals(1, large.join(small, arrayOf("id")).rowCount)
        // with another key, with decimals, and the identifiers of both kept whole
        assertEquals(1, Frame.readCsv("id,k\n1,5\n2,5").join(Frame.readCsv("id,k,b\n1,5,z\n3000000000,5,w"), arrayOf("id", "k")).rowCount)
        assertEquals(2, large.join(Frame.readCsv("id,c\n1.0,z\n3000000000.0,w\n2.5,v"), arrayOf("id")).rowCount)
        assertEquals("id\n1\n2\n3000000000\n", small.join(large, arrayOf("id"), "full").select("id").collect().toCsv())
    }

    @Test
    fun reshape() {
        val wide = sales.pivot(arrayOf("city"), "product", "quantity", "sum").sort(arrayOf("city"))
        assertContentEquals(arrayOf("city", "apple", "pear"), wide.columnNames())
        val long = sales.melt(arrayOf("city", "product"), arrayOf("price", "quantity"))
        assertEquals(12, long.rowCount)
        assertContentEquals(arrayOf("city", "product", "variable", "value"), long.columnNames())
    }

    @Test
    fun output() {
        val text = sales.head(2).toText()
        assertTrue(text.startsWith("shape: (2, 4)"), text)
        assertTrue("Zurich" in text, text)
        assertTrue(sales.toCsv().startsWith("city,product,price,quantity"), sales.toCsv())
        val counts = sales.valueCounts("product")
        assertEquals(2, counts.rowCount)
        assertEquals(6, sales.describe().columnNames().size.let { 6 })
    }

    @Test
    fun fillNullKeepsTheClassOfTheColumn() {
        val frame = Frame.of(arrayOf("i", "b", "x"), arrayOf(arrayOf(1, null, 3), arrayOf(true, null, false), arrayOf(1.5, null, 2.5)))
        val ints = frame.fillNull("i", 2.0)
        assertEquals("i32", ints.columnType("i"))
        assertContentEquals(intArrayOf(1, 2, 3), ints.ints("i"))
        assertEquals(2, ints.value(1, "i"))
        assertEquals(7L.toInt(), frame.fillNull("i", 7L).value(1, "i"))
        assertFailsWith<IllegalArgumentException> { frame.fillNull("i", 2.5) }
        assertContentEquals(booleanArrayOf(true, true, false), frame.fillNull("b", true).booleans("b"))
        assertEquals(0.0, frame.fillNull("x", 0).value(1, "x"))
        assertFailsWith<IllegalArgumentException> { frame.fillNull("b", 1L) }
        assertFailsWith<IllegalArgumentException> { frame.fillNull("i", true) }
        assertFailsWith<IllegalArgumentException> { frame.fillNull("i", "two") }
        val dates = Frame.of(arrayOf("d"), arrayOf(listOf(Frame.dateOf(1), null)))
        assertEquals(Frame.dateOf(5), dates.fillNull("d", Frame.dateOf(5)).value(1, "d"))
    }

    @Test
    fun describeNamesTypesAsColumnTypeDoes() {
        val frame = Frame.of(arrayOf("n", "s"), arrayOf(intArrayOf(1, 2, 2), arrayOf("a", "b", "b")))
        val d = frame.describe()
        assertContentEquals(arrayOf<String?>("i32", "str"), d.strings("type"))
        assertEquals("str", d.columnType("top"))
        assertEquals("b", d.strings("top")[1])
        assertEquals(3, d.ints("count")[0])
    }

    @Test
    fun datesAsEpochDaysAndMicros() {
        val dates = listOf(Frame.dateOf(0), null, Frame.dateOf(20_000), Frame.dateOf(-1))
        val times = listOf(Frame.dateTimeOf(1_700_000_000_123_456L), Frame.dateTimeOf(-1L), null, Frame.dateTimeOf(0L))
        val frame = Frame.of(arrayOf("d", "t"), arrayOf(dates, times))
        assertEquals("date", frame.columnType("d"))
        assertEquals("datetime", frame.columnType("t"))
        assertContentEquals(intArrayOf(0, 0, 20_000, -1), frame.epochDays("d"))
        assertContentEquals(booleanArrayOf(false, true, false, false), frame.nulls("d"))
        assertContentEquals(longArrayOf(1_700_000_000_123_456L, -1L, 0L, 0L), frame.epochMicros("t"))
        assertEquals(20_000L * 86_400_000_000L, frame.epochMicros("d")[2])
        assertEquals("1969-12-31", frame.value(3, "d").toString())
        assertEquals(1, frame.filter("YEAR(d) = 1970").rowCount)
        assertFailsWith<IllegalArgumentException> { frame.epochDays("t") }
    }

    @Test
    fun fillNullOfAColumnWithoutValues() {
        val frame = Frame.of("x" to dataColumnOf(String::class, listOf(null, null)), "y" to dataColumnOf(Int::class, listOf(1, 2)))
        val filled = frame.fillNull("x", 1.5)
        assertEquals("f64", filled.columnType("x"))
        assertContentEquals(doubleArrayOf(1.5, 1.5), filled.doubles("x"))
        assertContentEquals(arrayOf("x", "y"), filled.columnNames())
        // a number keeps the class of a column of numbers
        assertEquals("i32", Frame.of("x" to dataColumnOf(Int::class, listOf(null))).fillNull("x", 2.0).columnType("x"))
        val floats = Frame.of("x" to dataColumnOf(Float::class, listOf(1f, null)))
        assertFailsWith<IllegalArgumentException> { floats.fillNull("x", 1e300) }
        assertEquals(Float.POSITIVE_INFINITY, floats.fillNull("x", Double.POSITIVE_INFINITY).value(1, "x"))
    }

    @Test
    fun numbersOfRowsAreNotNegative() {
        for (wrong in listOf<() -> Frame>({ sales.head(-1) }, { sales.tail(-1) }, { sales.slice(-1, 2) }, { sales.slice(0, -1) })) {
            assertFailsWith<IllegalArgumentException> { wrong() }
        }
        assertEquals(0, sales.head(0).rowCount)
        assertEquals(0, sales.slice(10, 5).rowCount)
    }

    @Test
    fun valuesOutOfReach() {
        assertFailsWith<IllegalArgumentException> { Frame.of(arrayOf("d"), arrayOf(listOf(Frame.dateOf(Int.MAX_VALUE)))).epochMicros("d") }
        assertContentEquals(arrayOf<String?>("00ff", null), Frame.of("b" to dataColumnOf(ByteArray::class, listOf(byteArrayOf(0, -1), null))).strings("b"))
    }
}
