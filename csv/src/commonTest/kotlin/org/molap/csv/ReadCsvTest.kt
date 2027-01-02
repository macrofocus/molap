/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.columnSlice
import org.molap.dataframe.readValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.io.readString

/** The double nearest to the decimal [text] (the platform's correctly rounded parsing). */
expect fun correctlyRounded(text: String): Double

class ReadCsvTest {
    @Test
    fun parsesQuotedFields() {
        val records = parseDelimited("a,b,c\r\n1,\"x, y\",\"say \"\"hi\"\"\"\n2,,\"multi\nline\"\n", ',')
        assertEquals(3, records.size)
        assertEquals(listOf("1", "x, y", "say \"hi\""), records[1])
        assertEquals(listOf("2", null, "multi\nline"), records[2])
    }

    @Test
    fun keepsRowsOfEmptyFieldsAndSkipsBlankLines() {
        val text = "a,b,c\n1,2,x\n,,\n\n3,4,y\n"
        val frame = ColumnStoreDataFrame.readCsv(text)
        assertEquals(3, frame.rowCount)
        assertNull(frame.getValueAt(1, "a"))
        assertNull(frame.getValueAt(1, "c"))
        assertEquals("y", frame.getValueAt(2, "c"))
        // as the typed reader, which splits with parseDelimited
        assertEquals(3, DataFrame.readCsv(text).rowCount)
    }

    @Test
    fun readsTypedDataFrame() {
        val dataFrame = DataFrame.readCsv("Company,Market Value,Rank,Industry\nNestlé,251.106,59,\"Food, Drink & Tobacco\"\nPepsiCo,203.813,90,\n")
        assertEquals(2, dataFrame.rowCount)
        assertEquals(4, dataFrame.columnCount)
        assertEquals(251.106, dataFrame.getValueAt(0, "Market Value"))
        assertEquals(90, dataFrame.getValueAt(1, "Rank"))
        assertEquals("Food, Drink & Tobacco", dataFrame.getValueAt(0, "Industry"))
        assertNull(dataFrame.getValueAt(1, "Industry"))
    }

    @Test
    fun readsTabDelimited() {
        val dataFrame = DataFrame.readCsv("x\ty\n1\t2\n", delimiterForFileName("data.txt"))
        assertEquals(2, dataFrame.getValueAt(0, "y"))
    }

    /** The column store read by ColumnStoreDataFrame.readCsv holds the same values, of the same classes, as readCsv. */
    @Test
    fun columnStoreReadsAsReadCsv() {
        val texts = listOf(
            "Company,Market Value,Rank,Industry\nNestlé,251.106,59,\"Food, Drink & Tobacco\"\nPepsiCo,203.813,90,\n",
            "a,b,c\r\n1,\"x, y\",\"say \"\"hi\"\"\"\n2,,\"multi\nline\"\n",
            // blanks, signs, exponents, a value beyond Int, booleans, an empty line, a missing and an extra field
            "i,d,big,flag,s,blank\n 1 ,-1.5e3,3000000000,true,x,\n\n+2,0.1,1,false,y, \n-3,.5,2,TRUE\n4,1e-30,5,false,x,,extra\n",
            // integers of a Long: its bounds, null and quoted; beyond a Long, or with a decimal after them: Double
            "id,bounds,quoted,beyond,late\n1,9223372036854775807,\"1234567890123456781\",1,1234567890123456781\n" +
                "1234567890123456781,-9223372036854775808,,9223372036854775808,\n 1234567890123456782 ,+7,\"3\",2,0.5\n",
            "x\n1.0000000000000002\n123456789012345678\n0.30000000000000004\nNaN\n-0\n",
            "h,h,\n1,2,3\n",
            "only\n",
        )
        for (text in texts) {
            val expected = readCsvAsRows(text)
            val actual = ColumnStoreDataFrame.readCsv(text)
            assertEquals(expected.columns().toList(), actual.columns().toList(), text)
            assertEquals(expected.rowCount, actual.rowCount, text)
            for (column in expected.columns()) {
                assertEquals(expected.getColumnClass(column), actual.getColumnClass(column), "$column of $text")
                for (row in 0 until expected.rowCount) {
                    assertEquals(expected.getValueAt(row, column), actual.getValueAt(row, column), "$column at $row of $text")
                }
            }
        }
    }

    /**
     * Many rows: the numbers parsed and the strings coded in chunks of the rows, then put end to end, as readCsv reads
     * them one after the other: integers until a decimal, a value beyond Int or one beyond Long far down, a number column with a word
     * in its last chunk (strings then), nulls in some chunks only, strings first seen in later chunks.
     */
    @Test
    fun manyRowsReadInChunksAsReadCsv() {
        val n = 20_000
        val text = buildString {
            append("int,late,big,huge,longThenDecimal,word,blank,name\n")
            for (i in 0 until n) {
                append(i).append(',')
                append(if (i == n - 5) "2.5" else (i % 100).toString()).append(',')
                append(if (i == 15_000) "3000000000" else i.toString()).append(',')
                append(if (i == 9_000) "3000000000" else if (i == 17_000) "9223372036854775808" else i.toString()).append(',')
                append(if (i == 100) "3000000000" else if (i == 200) "0.5" else i.toString()).append(',')
                append(if (i == n - 1) "x" else (i * 3).toString()).append(',')
                append(if (i in 9_000 until 9_100) "" else "7").append(',')
                append("n").append(i / 3000).append('\n')
            }
        }
        val expected = readCsvAsRows(text)
        val actual = ColumnStoreDataFrame.readCsv(text)
        assertEquals(n, actual.rowCount)
        assertEquals(Long::class, actual.getColumnClass("big"))
        assertEquals(Double::class, actual.getColumnClass("huge"))
        assertEquals(Double::class, actual.getColumnClass("longThenDecimal"))
        for (column in expected.columns()) {
            assertEquals(expected.getColumnClass(column), actual.getColumnClass(column), column)
            for (row in 0 until n) assertEquals(expected.getValueAt(row, column), actual.getValueAt(row, column), "$column at $row")
        }
    }

    /**
     * A text of more than a million characters without quotes is split at line breaks into chunks read in parallel
     * (on the JVM): the same columns as when it is read in one piece (a quote at its end keeps it whole), with blank
     * lines, \r\n, missing fields and the record of types left out.
     */
    @Test
    fun largeTextReadInChunksAsInOnePiece() {
        val random = kotlin.random.Random(3)
        val text = buildString {
            append("id,value,name,flag\r\n")
            for (i in 0 until 60_000) {
                if (i % 997 == 0) append("\n")
                append(i).append(',')
                if (i % 13 != 0) append(random.nextDouble() * 1000 - 500)
                append(',').append("n").append(random.nextInt(50))
                if (i % 7 != 0) append(',').append(i % 2 == 0)
                append(if (i % 3 == 0) "\r\n" else "\n")
            }
        }
        assertTrue(text.length > 1 shl 20)
        val whole = ColumnStoreDataFrame.readCsv(text + "9,1.0,\"z\",true\n")
        val chunked = ColumnStoreDataFrame.readCsv(text)
        assertEquals(whole.rowCount - 1, chunked.rowCount)
        for (column in whole.columns()) {
            assertEquals(whole.getColumnClass(column), chunked.getColumnClass(column), column)
            assertEquals(whole.readValues(column).toList().dropLast(1), chunked.readValues(column).toList(), column)
        }
    }

    /** The names given to columns without one are unique too, also against the names of the other columns. */
    @Test
    fun generatedColumnNamesAreUnique() {
        val df = ColumnStoreDataFrame.readCsv("a,,1,1\n1,2,3,4\n")
        assertEquals(listOf("a", "1", "1-0", "1-0-0"), df.columns().toList())
        assertEquals(listOf(1, 2, 3, 4), df.columns().map { df.getValueAt(0, it) })
    }

    /** Identifiers of 19 digits, which a Double would round to the same number, keep all their digits. */
    @Test
    fun longIdentifiersKeepTheirDigits() {
        val ids = listOf(1234567890123456781L, 1234567890123456782L, 1234567890123456783L)
        val text = "id\n" + ids.joinToString("\n") + "\n"
        val df = ColumnStoreDataFrame.readCsv(text)
        assertEquals(LongColumn::class, df.dataColumn("id")::class)
        assertEquals(ids, df.readValues("id").toList())
        assertEquals(ids, DataFrame.readCsv(text).readValues("id").toList())
        // an Int until one does not fit; the first and last of a Long
        assertEquals(IntColumn::class, ColumnStoreDataFrame.readCsv("id\n2147483647\n-2147483648\n").dataColumn("id")::class)
        assertEquals(listOf(1L, 2147483648L), ColumnStoreDataFrame.readCsv("id\n1\n2147483648\n").readValues("id").toList())
        assertEquals(listOf(Long.MIN_VALUE, null, Long.MAX_VALUE), ColumnStoreDataFrame.readCsv("id,x\n${Long.MIN_VALUE},1\n,1\n${Long.MAX_VALUE},1\n").readValues("id").toList())
        // beyond a Long, a Double as before
        assertEquals(DoubleColumn::class, ColumnStoreDataFrame.readCsv("id\n1\n9223372036854775808\n").dataColumn("id")::class)
    }

    @Test
    fun columnStoreHoldsColumnsUnboxed() {
        val df = ColumnStoreDataFrame.readCsv("id,category,value\n1,a,0.5\n2,b,\n3,a,1.25\n")
        assertEquals(IntColumn::class, df.dataColumn("id")::class)
        assertEquals(DoubleColumn::class, df.dataColumn("value")::class)
        assertEquals(DictionaryColumn::class, df.dataColumn("category")::class)
        assertNull(df.getValueAt(1, "value"))
    }

    /**
     * The decimals parsed by the column store are the nearest doubles, to the bit: as String.toDouble on the JVM and
     * JavaScript's parseFloat (Kotlin/Wasm's String.toDouble is not always: one ulp off for -498.4651328424317).
     */
    @Test
    fun parsesDecimalsAsToDouble() {
        val random = kotlin.random.Random(3)
        val texts = ArrayList<String>()
        repeat(20_000) { texts.add(random.nextDouble().toString()) }
        repeat(20_000) { texts.add((random.nextDouble() * 1000 - 500).toString()) }
        repeat(20_000) {
            // 16 to 19 digits, a point anywhere, an exponent now and then
            val digits = buildString { repeat(16 + random.nextInt(4)) { append('0' + random.nextInt(10)) } }
            val point = random.nextInt(digits.length + 1)
            var t = digits.substring(0, point) + "." + digits.substring(point)
            if (random.nextInt(4) == 0) t += "e" + (random.nextInt(40) - 20)
            if (random.nextBoolean()) t = "-$t"
            texts.add(t)
        }
        repeat(20_000) {
            // 1 to 16 digits (a mantissa kept in a double up to 15), leading zeros, a point anywhere
            val digits = buildString { repeat(1 + random.nextInt(16)) { append('0' + (if (it == 0 && random.nextInt(3) == 0) 0 else random.nextInt(10))) } }
            val point = random.nextInt(digits.length + 1)
            var t = if (point == digits.length && random.nextBoolean()) digits else digits.substring(0, point) + "." + digits.substring(point)
            if (random.nextBoolean()) t = "-$t"
            texts.add(t)
        }
        texts.addAll(listOf("-0", "-0.0", "0", "1.", ".5", "-.5", "+7", "0.0000000000000000000001", "123456789012345.6", "999999999999999", "9999999999999999"))
        // the middles between two doubles, the hardest to round: 2^53 + 1 and its multiples by powers of ten
        texts.addAll(listOf("9007199254740993", "900719925474099.3", "9007199254740993e5", "0.9007199254740993", "4503599627370497.5", "123456789012345678", "1e22", "1e-22", "9.999999999999999e22"))
        val csv = "x\n" + texts.joinToString("\n") + "\n"
        val column = ColumnStoreDataFrame.readCsv(csv).dataColumn("x") as DoubleColumn
        for (i in texts.indices) {
            assertEquals(correctlyRounded(texts[i]).toRawBits(), column.values[i].toRawBits(), texts[i])
        }
    }

    @Test
    fun readsTypedText() {
        val df = DataFrame.readTypedText("Name\tValue\nString\tDouble\na\t1.5\nb\t\n")
        assertEquals(2, df.rowCount)
        assertEquals(Double::class, df.getColumnClass("Value"))
        assertEquals(1.5, df.getValueAt(0, "Value"))
        assertEquals("b", df.getValueAt(1, "Name"))
    }

    /** The String columns of the type row kept as text: codes that would be numbers. */
    @Test
    fun keepsTheStringColumnsOfTheTypeRowAsText() {
        val df = DataFrame.readTypedText("Zip,Population,Color\nString,Integer,Color\n0800,12,#ff0000\n8001,30,#00ff00\n", ',')
        assertEquals(String::class, df.getColumnClass("Zip"))
        assertEquals("0800", df.getValueAt(0, "Zip"))
        assertEquals(Int::class, df.getColumnClass("Population"))
        assertEquals(30, df.getValueAt(1, "Population"))
        assertEquals(2, df.rowCount)
    }

    /** The second header line of the types, as the Java applications wrote it, told from data. */
    @Test
    fun detectsTheTypeRow() {
        assertTrue(hasTypeRow("Name\tValue\nString\tDouble\na\t1.5\n", '\t'))
        assertTrue(hasTypeRow("\uFEFFName,Value,Date,Other\nString,Double[#.##],Date[yyyy-MM-dd],\na,1.5,2020-01-01,x\n", ','))
        assertTrue(hasTypeRow("Name;Rank\n\"String\";java.math.BigInteger\na;1\n", ';'))
        assertTrue(hasTypeRow("Name\nString\na\n", ','))
        assertFalse(hasTypeRow("Name\tValue\na\t1.5\n", '\t'))
        assertFalse(hasTypeRow("Name,Kind\nString,Text\n", ','), "a field not a type")
        assertFalse(hasTypeRow("Name,Kind\nString,\n", ','), "one type of two columns")
        assertFalse(hasTypeRow("Name,Value\n", ','))
        assertFalse(hasTypeRow("", ','))
    }

    /** A converter of its own is given every column, in order, as the data frames held row by row gave them. */
    @Test
    fun customConverterSeesEveryColumn() {
        val seen = ArrayList<String>()
        val converter = object : org.molap.convert.AutoConverter {
            override fun convert(input: org.molap.convert.TypeConverter.Input, output: org.molap.convert.TypeConverter.Output): Boolean {
                seen.add((0 until input.size()).joinToString { input.get(it).toString() })
                output.setType(String::class)
                return false
            }
        }
        val df = DataFrame.readCsv("zip,n\n00123,1\n00456,2\n", ',', converter)
        assertEquals(listOf("00123, 00456", "1, 2"), seen)
        assertEquals("00123", df.getValueAt(0, "zip"))
        assertEquals(String::class, df.getColumnClass("n"))
    }

    @Test
    fun editsCells() {
        val df = DataFrame.readCsv("a,b\n1,x\n2,y\n") as org.molap.dataframe.MutableDataFrame<Int, String, Any?>
        var events = 0
        df.addDataFrameListener(object : org.molap.dataframe.DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: org.molap.dataframe.DataFrameEvent<Int, String>) { events++ }
        })
        df.setValueAt(1, "a", 5)
        df.setValueAt(0, "b", "z")
        df.setValueAt(0, "a", null)
        assertEquals(listOf(null, 5), listOf(df.getValueAt(0, "a"), df.getValueAt(1, "a")))
        assertEquals("z", df.getValueAt(0, "b"))
        assertEquals(3, events)
    }

    @Test
    fun detectsTheDelimiterOfTheColumnNames() {
        assertEquals(';', detectCsvDelimiter("Car;MPG;Cylinders\nChevrolet Chevelle Malibu;18.0;8\n"))
        // Decimal commas in the values, not in the names
        assertEquals(';', detectCsvDelimiter("Name;Value\nAlpha;1,5\n"))
        assertEquals(',', detectCsvDelimiter("a,b,c\n1;2,3,4\n"))
        assertEquals(',', detectCsvDelimiter("\"Name; with semicolon\",Value\nA,1\n"))
        assertEquals('\t', detectCsvDelimiter("a\tb\tc\r\n1\t2\t3\r\n"))
        assertEquals(',', detectCsvDelimiter("single\n1\n"))
        assertEquals(',', detectCsvDelimiter(""))
    }

    /** Only the columns asked for, in the order asked: the same values and types as of the whole text. */
    @Test
    fun readsOnlyTheColumnsAskedFor() {
        val small = "a,b,,a,note\n1,x,2.5,7,\"q, \"\"r\"\"\"\n,,\n\n2,y\n3,x,1,8,\"q, \"\"r\"\"\"\n"
        // split in parallel, without quotes; and with one
        val large = buildString {
            append("id,name,city,value,when\n")
            for (i in 0 until 60_000) append(i).append(",name ").append(i * 7919L % 30_011).append(",city").append(i % 17).append(',').append(i * 0.5).append(",2027-01-0").append(1 + i % 9).append('\n')
        }
        for (text in listOf(small, large, large + "60000,\"a \"\"b\"\"\",\"city3\",1,2027-01-01\n")) {
            val whole = ColumnStoreDataFrame.readCsv(text)
            val names = whole.columns().toList()
            for (columns in listOf(names, names.reversed(), names.drop(2), listOf(names[1]), emptyList())) {
                for (part in listOf(ColumnStoreDataFrame.readCsv(text, columns), ColumnStoreDataFrame.readCsv(text.toCharArray(), columns))) {
                    assertEquals(whole.rowCount, part.rowCount)
                    assertEquals(columns, part.columns().toList())
                    for (c in columns) {
                        assertEquals(whole.getColumnClass(c), part.getColumnClass(c), c)
                        assertEquals(whole.readValues(c).toList(), part.readValues(c).toList(), c)
                    }
                }
            }
        }
        assertEquals(listOf("b"), ColumnStoreDataFrame.readCsv(small, listOf("b", "b")).columns().toList())
        assertFailsWith<IllegalArgumentException> { ColumnStoreDataFrame.readCsv(small, listOf("a", "none")) }
    }

    /** The dictionary of a large text, coded in parts: its strings once, in the order they first appear. */
    @Test
    fun theStringsOfALargeTextInTheirOrder() {
        val values = List(90_000) { i -> if (i % 11 == 0) null else "key ${(i * 7919L + i / 1000) % 25_013}" }
        val text = buildString { append("k,n\n"); for ((i, v) in values.withIndex()) append(v ?: "").append(',').append(i).append('\n') }
        for (t in listOf(text, text + "\"key 5\",1\n\"new\",2\n")) {
            val expected = if (t === text) values else values + "key 5" + "new"
            val column = ColumnStoreDataFrame.readCsv(t).columnSlice("k")!!.column as DictionaryColumn<*>
            assertEquals(expected, column.toList())
            assertEquals(expected.filterNotNull().distinct(), column.dictionary)
        }
    }
}

class WriteCsvTest {
    @Test
    fun writesWhatReadCsvReads() {
        val text = "name,price,count,ok,note\na,1.5,2,true,\"x, y\"\nb,,3,false,\"say \"\"hi\"\"\"\n\"\",2.25,,true,\"multi\nline\"\n"
        val df = ColumnStoreDataFrame.readCsv(text)
        val written = df.toCsv()
        val back = ColumnStoreDataFrame.readCsv(written)
        for (column in df.columns()) {
            assertEquals(df.getColumnClass(column), back.getColumnClass(column), column)
            assertEquals(df.readValues(column).toList(), back.readValues(column).toList(), column)
        }
        assertEquals("name\tn\na\t1\n", org.molap.dataframe.dataFrameOf("name", "n")("a", 1).toCsv('\t'))
    }

    /** A frame of many rows written in blocks (formatted in parallel on the JVM): the rows in order, as one by one. */
    @Test
    fun writesLargeFramesInOrder() {
        val n = 100_003
        val df = org.molap.dataframe.columnStoreOf(
            "i" to IntColumn(IntArray(n) { it }),
            "d" to DoubleColumn(DoubleArray(n) { it * 0.25 }, org.molap.dataframe.NullMask.of(n) { it % 11 == 0 }),
        )
        val expected = buildString {
            append("i,d\n")
            for (r in 0 until n) { append(r).append(','); if (r % 11 != 0) append(r * 0.25); append('\n') }
        }
        assertEquals(expected, df.toCsv())
        val buffer = kotlinx.io.Buffer()
        df.writeCsv(buffer)
        assertEquals(expected, buffer.readString())
    }

}
