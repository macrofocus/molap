/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json.tree

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class JsonFactoryTest {
    @Test
    fun parseNumberObjectTest() {
        val `object` = JSON.parse<JsonValue>("{\"a\": 0, \"b\": 1, \"c\": 2.1}")
        assertEquals(JsonType.OBJECT, `object`.type)
        val jsonObject = `object`.asJsonObject()
        assertNotNull(jsonObject)
//        assertEquals(3, jsonObject.keys().size)
        assertEquals(0.0, jsonObject.getNumber("a"))
        assertEquals(1.0, jsonObject.getNumber("b"))
        assertEquals(2.1, jsonObject.getNumber("c"))
    }

    @Test
    fun createObjectTest() {
        val jsonObject = JsonFactory.createObject()
        jsonObject.put("a", "Ford" )
        jsonObject.put("b", 100.1)
        jsonObject.put("c", true)
        jsonObject.put("d", null)
        assertEquals(JsonType.OBJECT, jsonObject.type)
        assertNotNull(jsonObject)
        assertEquals(4, jsonObject.keys().size)
        assertTrue(jsonObject.hasKey("a"))
        assertTrue(jsonObject.hasKey("b"))
        assertTrue(jsonObject.hasKey("c"))
        assertTrue(jsonObject.hasKey("d"))
        assertEquals("Ford", jsonObject.getString("a"))
        assertEquals(100.1, jsonObject.getNumber("b"))
        assertEquals(true, jsonObject.getBoolean("c"))
        assertEquals(JsonType.NULL, jsonObject.get<JsonValue>("d").type)
    }

    @Test
    fun parseStringArrayTest() {
        val array = JSON.parse<JsonValue>("[ \"Ford\", \"BMW\", \"Fiat\" ]")
        assertEquals(JsonType.ARRAY, array.type)
        val jsonArray = array.asJsonArray()
        assertNotNull(jsonArray)
        assertEquals(3, jsonArray.length())
        assertEquals("Ford", jsonArray.getString(0))
        assertEquals("BMW", jsonArray.getString(1))
        assertEquals("Fiat", jsonArray.getString(2))
    }

    @Test
    fun parseArrayTest() {
        val array = JSON.parse<JsonValue>("[ \"Ford\", 100.1, true, null ]")
        assertEquals(JsonType.ARRAY, array.type)
        val jsonArray = array.asJsonArray()
        assertNotNull(jsonArray)
        assertEquals(4, jsonArray.length())
        assertEquals("Ford", jsonArray.getString(0))
        assertEquals(100.1, jsonArray.getNumber(1))
        assertEquals(true, jsonArray.getBoolean(2))
        assertEquals(JsonType.NULL, jsonArray.get<JsonValue>(3).type)
    }

    @Test
    fun createArrayTest() {
        val jsonArray = JsonFactory.createArray()
        jsonArray.set(0, "Ford" )
        jsonArray.set(1, 100.1)
        jsonArray.set(2, true)
        jsonArray.set(3, null)
        assertEquals(JsonType.ARRAY, jsonArray.type)
        assertNotNull(jsonArray)
        assertEquals(4, jsonArray.length())
        assertEquals("Ford", jsonArray.getString(0))
        assertEquals(100.1, jsonArray.getNumber(1))
        assertEquals(true, jsonArray.getBoolean(2))
        assertEquals(JsonType.NULL, jsonArray.get<JsonValue>(3).type)
    }

    /** Every escape of RFC 8259 (section 7), in a value and in a name. */
    @Test
    fun parseEscapesTest() {
        val escapes = mapOf(
            "\\\"" to "\"", "\\\\" to "\\", "\\/" to "/", "\\b" to "\b", "\\f" to "\u000C", "\\n" to "\n", "\\r" to "\r", "\\t" to "\t",
            "\\u0041" to "A", "\\u000c" to "\u000C", "\\u00e9\\u00E9" to "\u00E9\u00E9", "\\ud83d\\ude00" to "\uD83D\uDE00",
        )
        val read = escapes.keys.associateWith { escape ->
            val jsonObject = JSON.parse<JsonValue>("{\"x${escape}y\": \"x${escape}y\"}").asJsonObject()!!
            jsonObject.keys().single() to jsonObject.getString(jsonObject.keys().single())
        }
        assertEquals(escapes.mapValues { (_, text) -> "x${text}y" to "x${text}y" }, read)
    }

    /** An empty name is a name as any other: written as it was read. */
    @Test
    fun emptyNameTest() {
        for (json in listOf("""{"":1}""", """{"":1,"b":2}""", """{"a":[],"":"x","b":{"":null}}""", """[{"":{"":[true]}}]""")) {
            assertEquals(json, JSON.parse<JsonValue>(json).toJson())
        }
    }

    /** Whether the parser is that of JavaScript, which takes no names without quotes, and throws a SyntaxError. */
    private val javaScript = runCatching { JSON.parse<JsonValue>("{a: 1}") }.exceptionOrNull().toString().startsWith("SyntaxError")

    /** The names without quotes that the lenient parser takes. */
    @Test
    fun unquotedNamesTest() {
        if (javaScript) return
        val jsonObject = JSON.parse<JsonValue>("{ab: 1, c2 : 2, 3d:[], \u00E9: {x: 4}}").asJsonObject()!!
        assertEquals(listOf("ab", "c2", "3d", "\u00E9"), jsonObject.keys().toList())
        assertEquals("""{"x":4}""", jsonObject.get<JsonValue>("\u00E9").toJson())
    }

    /** An escape without its four hexadecimal digits, or cut off by the end of the text, is malformed JSON. */
    @Test
    fun malformedEscapesTest() {
        for (escape in listOf("\\uZZZZ\"", "\\u12\"", "\\u-001\"", "\\u+001\"", "\\u 001\"", "\\u\u0661\u0661\u0661\u0661\"", "\\u12", "\\u", "\\")) {
            for (json in listOf("\"$escape", "{\"a\": \"x$escape", "{\"$escape")) {
                val exception = assertFails(json) { JSON.parse<JsonValue>(json) }
                assertTrue(exception is JsonException || javaScript, "$json: $exception")
            }
        }
    }

    /** The names that GWT gave a meaning to are names as any other. */
    @Test
    fun namesOfGwtTest() {
        val json = """{"${'$'}H":1,"a":{"__gwt_ObjectId":[2],"${'$'}H":null},"b":3}"""
        assertEquals(json, JSON.parse<JsonValue>(json).toJson())
    }

    @Test
    fun parseNullTest() {
        val json = JSON.parse<JsonValue>("[ \"Ford\", \"BMW\", null ]")
//        assertIs<JsonArray>(json)
//        assertNull((json as JsonArray)[2])
    }

    @Test
    fun stringTest() {
        assertEquals("Test", JsonFactory.create("Test").asString())
        assertEquals(JsonType.STRING, JsonFactory.create("Test").type)
    }

    @Test
    fun numberTest() {
        assertEquals(10.1, JsonFactory.create(10.1).asNumber())
        assertEquals(JsonType.NUMBER, JsonFactory.create(10.1).type)
    }

    @Test
    fun booleanTest() {
        assertEquals(true, JsonFactory.create(true).asBoolean())
        assertEquals(JsonType.BOOLEAN, JsonFactory.create(true).type)
    }

    @Test
    fun nullTest() {
        assertEquals(null, JsonFactory.createNull().toNative())
    }

    @Test
    fun arrayTest() {
        assertEquals(0, JsonFactory.createArray().length())
        assertEquals(3, JSON.parse<JsonValue>("[ \"Ford\", \"BMW\", \"Fiat\" ]").asJsonArray()?.length())
    }

//    @Test
//    fun objectTest() {
//        assertEquals(0, JsonFactory().createObject().keys().size)
//    }
}