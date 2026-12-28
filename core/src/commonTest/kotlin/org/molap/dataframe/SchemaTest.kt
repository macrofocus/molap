/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaTest {
    private val df = dataFrameOf("name", "price", "count")("a", 1.5, 2, "b", null, 3)
    private val schema = dataSchemaOf(
        SchemaColumn("name", String::class, false),
        SchemaColumn("price", Double::class, true),
        SchemaColumn("count", Int::class, false),
    )

    @Test
    fun nullabilityAndSchema() {
        assertFalse(df.isNullable("name"))
        assertTrue(df.isNullable("price"))
        assertEquals(schema.columns, df.schema().columns)
        assertTrue(df.filter { it["price"] != null }.let { !it.isNullable("price") })
    }

    @Test
    fun castAndConvert() {
        assertEquals(df, df.cast(schema))
        val strict = dataSchemaOf(SchemaColumn("price", Double::class, false), SchemaColumn("other", Int::class, false))
        val failure = assertFailsWith<IllegalArgumentException> { df.cast(strict) }
        assertTrue("price has nulls" in failure.message!! && "no column other" in failure.message!!)
        assertTrue(df.cast(dataSchemaOf(SchemaColumn("count", Number::class, false))) === df)

        val loose = dataFrameOf("count", "name")("4", "x")
        val converted = loose.convertTo(schema)
        assertEquals(listOf("name", "price", "count"), converted.columns().toList())
        assertEquals(Int::class, converted.getColumnClass("count"))
        assertEquals(listOf("x", null, 4), converted.columns().map { converted.getValueAt(0, it) })
        assertFailsWith<IllegalArgumentException> { dataFrameOf("x")(1).convertTo(schema) }
    }
}
