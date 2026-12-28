/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.dataFrameOf
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.json.readJson
import org.molap.json.toJson
import org.molap.json.tree.JSON
import org.molap.json.tree.JsonValue
import org.molap.units.Distance
import org.molap.units.Quantity
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.file.Path
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class JSONDataFrameWriterTest {
    /** [text] parsed, its unquoted values checked too: kotlinx.serialization takes any characters for them. */
    private fun strict(text: String): JsonElement {
        fun check(element: JsonElement) {
            when (element) {
                is JsonArray -> element.forEach(::check)
                is JsonObject -> element.values.forEach(::check)
                is JsonPrimitive -> check(element.isString || LITERAL.matches(element.content)) { "Not a JSON value: ${element.content} in $text" }
            }
        }
        return Json.parseToJsonElement(text).also(::check)
    }

    private fun written(dataFrame: DataFrame<*, *, *>): String = FileDataFrameExporter.exportJSon(dataFrame)

    /** The records written of [dataFrame], as JSON text without the spaces. */
    private fun records(dataFrame: DataFrame<*, *, *>): String = (strict(written(dataFrame)) as JsonObject).getValue("data").toString()

    private fun rows(count: Int) = dataFrameOf("a", "b")(*Array<Any?>(2 * count) { if (it % 2 == 0) it else "x$it" })

    private fun withoutColumns(count: Int) = ColumnStoreDataFrame<Int, String>(IntegerRangeUniqueIndex(0, count - 1), emptyList())

    @Test
    fun anyNumberOfRows() {
        for (count in 0..3) assertEquals(rows(count).toJson(), records(rows(count)), "$count rows")
    }

    /** A record without fields per row, as toJson. */
    @Test
    fun withoutColumns() {
        for (count in 0..3) assertEquals(withoutColumns(count).toJson(), records(withoutColumns(count)), "$count rows")
    }

    /** The [tables] in one text, by [JSONDataFrameWriter.start] and [JSONDataFrameWriter.end]: the records of each. */
    private fun records(tables: List<DataFrame<Int, String, Any?>>): List<String> {
        val text = StringBuilder()
        val writer = JSONDataFrameWriter(StringDataFrameOutput(text), "\n")
        tables.forEachIndexed { i, table ->
            writer.start("table \"$i\"")
            for (column in table.columns()) writer.writeColumnName(table.getColumnName(column), true)
            writer.nextRow()
            for (row in table.rows()) {
                for (column in table.columns()) {
                    writer.writeCell(table.getValueAt(row, column), table, row, column)
                    writer.nextColumn(true)
                }
                writer.nextRow()
            }
            writer.end()
        }
        writer.terminate()
        val root = strict(text.toString()) as JsonObject
        assertEquals(tables.indices.map { "table \"$it\"" }, root.keys.toList())
        return root.values.map { it.toString() }
    }

    @Test
    fun severalTables() {
        val tables = listOf(rows(0), rows(1), withoutColumns(1), rows(2), rows(3), rows(1), withoutColumns(0))
        assertEquals(tables.map { it.toJson() }, records(tables))
    }

    /** Whether the dates of a column have a time is asked for each table. */
    @Test
    fun datesOfSeveralTables() {
        val day = dataFrameOf("a")(Date(0))
        val time = dataFrameOf("a")(Date(3_600_000))
        assertEquals(
            listOf("""[{"a":"1970-01-01"}]""", """[{"a":"01.01.1970 01:00:00"}]""", """[{"a":"1970-01-01"}]"""),
            records(listOf(day, time, day)),
        )
    }

    /** The dates of a column with other values are written as those of a column of dates. */
    @Test
    fun datesAmongOtherValues() {
        assertEquals("""[{"a":"x"},{"a":"1970-01-01"},{"a":null},{"a":1}]""", records(dataFrameOf("a")("x", Date(0), null, 1)))
        assertEquals("""[{"a":"01.01.1970 00:00:00"},{"a":"x"},{"a":"01.01.1970 01:00:00"}]""", records(dataFrameOf("a")(Date(0), "x", Date(3_600_000))))
    }

    @Test
    fun numbersThatAreNotFiniteAreNull() {
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Float.NaN, Float.POSITIVE_INFINITY, Quantity(Double.NaN, Distance.Meter))) {
            assertEquals("""[{"a":null,"b":1}]""", records(dataFrameOf("a", "b")(value, 1)), "$value")
        }
        // beyond the range of Double
        assertEquals("""[{"a":1${"0".repeat(400)}}]""", records(dataFrameOf("a")(BigDecimal("1E400"))))
        assertEquals("""[{"a":1${"0".repeat(400)}}]""", records(dataFrameOf("a")(BigInteger.TEN.pow(400))))
    }

    @Test
    fun namesAreEscaped() {
        for (name in listOf("a \"quoted\" name", "back\\slash", "new\nline", "a/b", "\u000C")) {
            assertEquals(dataFrameOf(name)(1).toJson(), records(dataFrameOf(name)(1)))
        }
    }

    @Test
    fun bytesAreTheirHexadecimalText() {
        assertEquals("""[{"a":"01ff"}]""", records(dataFrameOf("a")(byteArrayOf(1, -1))))
    }

    /** The elements of an array by their type, those of the JSON tree of MOLAP too. */
    @Test
    fun arrays() {
        fun written(vararg values: Any?) = records(dataFrameOf("a")(values)).removePrefix("""[{"a":""").removeSuffix("}]")
        assertEquals("[]", written())
        assertEquals("""["x","","a \"quoted\" \\ text"]""", written("x", "", "a \"quoted\" \\ text"))
        assertEquals("""[1,2.5,null,null,true,"x"]""", written(1, 2.5, Double.NaN, null, true, "x"))
        assertEquals("""[[1,[]],["01ff"]]""", written(arrayOf(1, arrayOf<Any?>()), arrayOf(byteArrayOf(1, -1))))
        assertEquals("""[[1,null,["x"]],"1970-01-01T00:00:00Z",["2001-02-03T04:05:06.789Z"]]""", written(
            listOf(1, null, arrayOf("x")), Date(0), listOf(java.sql.Timestamp(981173106789))))
        val tree = JSON.parse<JsonValue>("""["x", 1.5, null, true, [1, "y"], {"b": [2, null], "": 3}, {"": 4}]""").asJsonArray()!!
        assertEquals("""["x",1.5,null,true,[1,"y"],{"b":[2,null],"":3},{"":4}]""", written(*Array(tree.length()) { tree.get<JsonValue>(it) }))
    }

    /** A cell by its type, as toJson: a list as an array, a map as an object. */
    @Test
    fun listsAndMaps() {
        for (value in listOf(
            listOf(1, "x", null, listOf(2)), emptyList<Any?>(), setOf("a", "b"), 1..3,
            mapOf("k" to 1, "a \"quoted\" name" to listOf(mapOf("" to null))), emptyMap<Any?, Any?>(), mapOf(1 to "x", "1" to "y", null to true),
            arrayOf<Any?>(mapOf("k" to 1), setOf(1)),
        )) {
            val frame = dataFrameOf("a")(value)
            assertEquals(frame.toJson(), records(frame), "$value")
        }
        assertEquals("""[{"a":{"k":"1970-01-01T00:00:00Z"}}]""", records(dataFrameOf("a")(mapOf("k" to Date(0)))))
        // A path is an Iterable of paths, without end
        assertEquals("""[{"a":"x"}]""", records(dataFrameOf("a")(Path.of("x"))))
    }

    /** What only the JVM has in a cell, by the same rules in toJson: the text of a path, the instant of a date. */
    @Test
    @OptIn(ExperimentalUnsignedTypes::class)
    fun pathsAndDates() {
        val path = Path.of("x/y")
        for ((value, text) in listOf(
            path to "\"x/y\"", listOf(path, Path.of("")) to """["x/y",""]""", mapOf(path to arrayOf(path)) to """{"x/y":["x/y"]}""",
            arrayOf(Date(0)) to """["1970-01-01T00:00:00Z"]""", uintArrayOf(1u, 2u) to """["1","2"]""",
        )) {
            assertEquals("""[{"a":$text}]""", records(dataFrameOf("a")(value)))
            assertEquals("""[{"a":$text}]""", dataFrameOf("a")(value).toJson())
        }
        assertEquals("""[{"a":"1970-01-01T00:00:00Z"}]""", dataFrameOf("a")(Date(0)).toJson())
    }

    @Test
    fun primitiveArrays() {
        val arrays = mapOf(
            intArrayOf(1, -2) to "[1,-2]", longArrayOf(1L shl 60) to "[1152921504606846976]", shortArrayOf(1) to "[1]",
            doubleArrayOf(1.5, Double.NaN) to "[1.5,null]", floatArrayOf(0.1f) to "[0.1]", booleanArrayOf(true, false) to "[true,false]",
            charArrayOf('a', '"') to """["a","\""]""", intArrayOf() to "[]",
        )
        for ((array, written) in arrays) {
            assertEquals("""[{"a":$written}]""", records(dataFrameOf("a")(array)))
            assertEquals("""[{"a":[$written]}]""", records(dataFrameOf("a")(arrayOf<Any?>(array))))
            assertEquals(records(dataFrameOf("a")(array)), dataFrameOf("a")(array).toJson())
        }
    }

    /** The JSON that a reader left in a cell is written as it is, and read again the same. */
    @Test
    fun objectsReadAgain() {
        val text = """[{"a":{"b":[1,"x"],"":{"c":null}}},{"a":{}},{"a":null}]"""
        val read = DataFrame.readJson(text)
        assertEquals(text, records(read))
        assertEquals(text, read.toJson())
        val again = DataFrame.readJson(written(read))
        assertEquals(read.getColumnClass("a"), again.getColumnClass("a"))
        assertEquals(text, records(again))
    }

    /** An empty text is a text, as toJson: not a value that misses. */
    @Test
    fun emptyTexts() {
        val frame = dataFrameOf("a", "b")("", null, "x", "")
        assertEquals(frame.toJson(), records(frame))
        val again = DataFrame.readJson(written(frame))
        assertEquals(listOf("", null, "x", ""), again.rows().flatMap { row -> again.columns().map { again.getValueAt(row, it) } }.toList())
    }

    @Test
    fun arraysReadAgain() {
        val text = """{"data": [{"a": ["x", 1.5, null, true, [1.5, "y"]]}]}"""
        val read = DataFrame.readJson(text)
        val again = DataFrame.readJson(written(read))
        fun elements(dataFrame: DataFrame<Int, String, Any?>) = (dataFrame.getValueAt(0, "a") as Array<*>).map { if (it is Array<*>) it.toList() else it }
        assertEquals(listOf("x", 1.5, null, true, listOf(1.5, "y")), elements(again))
        assertEquals(elements(read), elements(again))
    }

    /** A cell that cannot be read is left out: the rest is still JSON. */
    @Test
    fun aCellThatFailsIsLeftOut() {
        val frame = dataFrameOf("a", "b", "c")(1, 2, 3, 4, 5, 6)
        for ((failingColumn, records) in mapOf("a" to """[{"a":1,"b":2,"c":3},{"b":5,"c":6}]""", "b" to """[{"a":1,"b":2,"c":3},{"a":4,"c":6}]""")) {
            val failing = object : DataFrame<Int, String, Any?> by frame {
                override fun getValueAt(row: Int, column: String): Any? =
                    if (row == 1 && column == failingColumn) throw IllegalStateException("not loaded") else frame.getValueAt(row, column)
            }
            assertEquals(records, records(failing))
        }
    }

    /** A date that cannot be read is left out alone, and the others have the format that they have without it. */
    @Test
    fun aDateThatFailsIsLeftOutAlone() {
        val rows = 30
        for ((hour, first) in listOf(0L to "1970-01-01", 3_600_000L to "01.01.1970 01:00:00")) {
            val frame = dataFrameOf("a", "d")(*Array<Any?>(2 * rows) { if (it % 2 == 0) it / 2 else Date(it / 2 * 86_400_000L + hour) })
            var reads = 0
            fun failing(vararg failingRows: Int) = object : DataFrame<Int, String, Any?> by frame {
                override fun getValueAt(row: Int, column: String): Any? {
                    reads++
                    return if (row in failingRows && column == "d") throw IllegalStateException("not loaded") else frame.getValueAt(row, column)
                }
            }
            val all = strict(records(frame)) as JsonArray
            assertEquals(JsonPrimitive(first), (all[0] as JsonObject)["d"])
            val records = strict(records(failing(0, 7, rows - 1))) as JsonArray
            assertEquals(all.mapIndexed { r, record -> if (r in setOf(0, 7, rows - 1)) JsonObject(mapOf("a" to JsonPrimitive(r))) else record }, records.toList<JsonElement>())
            // Each cell to write it, and the dates once more to know their format
            assertEquals(3 * rows, reads)
        }
    }

    /** The other exports write the same: none with a byte order mark, which JSON does not allow (RFC 8259, section 8.1). */
    @Test
    fun toAStream() {
        assertEquals('{', written(rows(1)).first())
        val stream = ByteArrayOutputStream()
        FileDataFrameExporter.exportJSon(rows(1), stream)
        assertContentEquals(written(rows(1)).encodeToByteArray(), stream.toByteArray())
    }

    private companion object {
        val LITERAL = Regex("""null|true|false|-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?""")
    }
}
