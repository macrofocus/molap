/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.molap.datetime.DateTimeTz
import org.molap.json.cellToJson
import org.molap.json.readJson
import org.molap.json.toJson
import org.molap.json.tree.JSON
import org.molap.json.tree.JsonValue
import org.molap.units.Distance
import org.molap.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

class JsonColumnStoreTest {
    @Test
    fun readsRecords() {
        val df = ColumnStoreDataFrame.readJson(
            """[{"name":"a","n":1,"x":1.5,"ok":true,"address":{"city":"Zurich","zip":8000},"tags":["p","q"]},
               {"name":"b","n":3000000000,"x":2,"extra":null},
               {"name":null,"n":2,"address":{"city":"Bern"}}]""",
        )
        assertEquals(listOf("name", "n", "x", "ok", "address.city", "address.zip", "tags", "extra"), df.columns().toList())
        assertEquals(Long::class, df.getColumnClass("n"))
        assertEquals(Double::class, df.getColumnClass("x"))
        assertEquals(listOf(1L, 3000000000L, 2L), df.readValues("n").toList())
        assertEquals(listOf(1.5, 2.0, null), df.readValues("x").toList())
        assertEquals(listOf("Zurich", null, "Bern"), df.readValues("address.city").toList())
        assertEquals(listOf(listOf("p", "q"), null, null), df.readValues("tags").toList())
        assertEquals(2, ColumnStoreDataFrame.readJson("""{"data":[{"a":1},{"a":2}]}""").rowCount)
    }

    @Test
    fun readsIntegersBeyond64Bits() {
        fun read(number: String) = ColumnStoreDataFrame.readJson("[{\"n\":$number}]").getValueAt(0, "n")
        for (n in listOf("18446744073709551616", "18446744073709551623", "39457680698538991951", "-18446744073709551617", "9223372036854775808"))
            assertEquals<Any?>(n.toDouble(), read(n), n)
        assertEquals<Any?>(Long.MAX_VALUE, read("9223372036854775807"))
        assertEquals<Any?>(Long.MIN_VALUE, read("-9223372036854775808"))
        assertEquals<Any?>(9007199254740993L, read("9007199254740993"))
        assertEquals(1000.0, (read("1e3") as Number).toDouble())
    }

    @Test
    fun writesRecords() {
        val df = dataFrameOf("name", "x", "tags")("a", 1.5, listOf(1, 2), null, Double.NaN, null)
        val json = df.toJson()
        assertEquals("""[{"name":"a","x":1.5,"tags":[1,2]},{"name":null,"x":null,"tags":null}]""", json)
        val back = ColumnStoreDataFrame.readJson(json)
        assertEquals(listOf("a", null), back.readValues("name").toList())
    }

    /** The text written as the JsonElements of every cell would make it (as toJson was written before). */
    private fun reference(df: DataFrame<*, String, *>): String {
        fun element(value: Any?): JsonElement = when (value) {
            null -> JsonNull
            is Double -> if (value.isNaN() || value.isInfinite()) JsonNull else JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is String -> JsonPrimitive(value)
            is Iterable<*> -> JsonArray(value.map { element(it) })
            else -> JsonPrimitive(value.toString())
        }
        val columns = df.columns().toList()
        val values = columns.map { df.readValues(it) }
        return JsonArray(List(df.rowCount) { r -> JsonObject(columns.indices.associate { c -> columns[c] to element(values[c][r]) }) }).toString()
    }

    @Test
    fun writesEveryKindOfColumnAsJsonElementsWould() {
        val n = 40
        val doubles = DoubleArray(n) { when (it % 8) { 0 -> Double.NaN; 1 -> Double.POSITIVE_INFINITY; 2 -> -0.0; 3 -> 1e-7; 4 -> 123456789.125; else -> it / 3.0 } }
        val texts = listOf("plain", "a \"quote\"", "back\\slash", "new\nline", "control\u0001", "Zürich ✓", "")
        val df = columnStoreOf(
            "d" to DoubleColumn(doubles, NullMask.of(n) { it % 7 == 6 }),
            "i" to IntColumn(IntArray(n) { it - 20 }, NullMask.of(n) { it % 5 == 4 }),
            "l" to LongColumn(LongArray(n) { it * 3000000000L }),
            "s" to dataColumnOf(String::class, List(n) { if (it % 9 == 8) null else texts[it % texts.size] }),
            "o" to dataColumnOf(Any::class, List(n) { if (it % 2 == 0) listOf(it, "x") else it.toString() }),
        )
        ParallelGroups.forced = true
        try {
            assertEquals(reference(df), df.toJson())
            val view = df.sortBy("i")
            assertEquals(reference(view), view.toJson())
        } finally {
            ParallelGroups.forced = false
        }
        assertEquals(reference(df), df.toJson())
        assertEquals("[]", df.take(0).toJson())
    }

    /** The record written of a cell of the [value] alone, without its name and braces. */
    private fun written(value: Any?): String {
        val text = columnStoreOf("a" to dataColumnOf(Any::class, listOf(value))).toJson().removePrefix("""[{"a":""").removeSuffix("}]")
        assertEquals(text, cellToJson(value))
        return text
    }

    /** An array of any type is written by its elements, bytes as their hexadecimal text; also within lists, maps and arrays. */
    @Test
    fun writesArraysByTheirElements() {
        val arrays = listOf(
            intArrayOf(1, -2) to "[1,-2]", longArrayOf(1L shl 60) to "[1152921504606846976]", shortArrayOf(1) to "[1]",
            doubleArrayOf(1.5, Double.NaN) to "[1.5,null]", floatArrayOf(0.5f, Float.NEGATIVE_INFINITY) to "[0.5,null]",
            booleanArrayOf(true, false) to "[true,false]", charArrayOf('a', '"') to """["a","\""]""", intArrayOf() to "[]",
            byteArrayOf(1, -1) to "\"01ff\"", arrayOf("x", null, arrayOf(true)) to """["x",null,[true]]""",
        )
        for ((array, text) in arrays) {
            assertEquals(text, written(array))
            assertEquals("[$text]", written(arrayOf<Any?>(array)))
            assertEquals("[$text,$text]", written(listOf(array, array)))
            assertEquals("""{"k":$text}""", written(mapOf("k" to array)))
        }
    }

    /** The JSON that a reader left in a cell is written as it is, not as a text of it. */
    @Test
    fun writesJsonAsItIs() {
        for (text in listOf("""{"b":[1.5,"a \"text\"",null,true],"":{"c":{}}}""", "{}")) {
            val value = JSON.parse<JsonValue>(text)
            assertEquals(text, written(value))
            assertEquals("[$text]", written(arrayOf<Any?>(value)))
            assertEquals("""{"k":[$text]}""", written(mapOf("k" to listOf(value))))
        }
    }

    @OptIn(ExperimentalTime::class)
    @Test
    fun writesQuantitiesAndTimes() {
        assertEquals("1.5", written(Quantity(1.5, Distance.Meter)))
        assertEquals("[null]", written(listOf(Quantity(Double.NaN, Distance.Meter))))
        val time = DateTimeTz(Instant.parse("2026-01-02T03:04:05Z"), UtcOffset(hours = 2).asTimeZone())
        assertEquals("\"" + time.toISOString() + "\"", written(time))
    }
}
