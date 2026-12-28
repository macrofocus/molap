/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import java.lang.reflect.Proxy
import java.sql.PreparedStatement
import java.sql.Types
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Parameters bound or written as literals, never pasted. */
class SqlLoaderTest {
    @Test
    fun parametersBecomePlaceholdersInOrder() {
        val statement = SqlLoader.prepare("SELECT * FROM t WHERE a = :a AND b BETWEEN :from AND :to AND c = :a", mapOf("a" to 1, "from" to "x", "to" to "y"))
        assertEquals("SELECT * FROM t WHERE a = ? AND b BETWEEN ? AND ? AND c = ?", statement.sql)
        assertEquals(listOf<Any?>(1, "x", "y", 1), statement.parameters)
    }

    @Test
    fun aNameMatchesWhole() {
        val statement = SqlLoader.prepare("SELECT :id, :id2, :id_x FROM t", mapOf("id" to 1, "id2" to 2, "id_x" to 3))
        assertEquals("SELECT ?, ?, ? FROM t", statement.sql)
        assertEquals(listOf<Any?>(1, 2, 3), statement.parameters)
        assertEquals("SELECT 1, 2 FROM t", SqlLoader.inline("SELECT :id, :id2 FROM t", mapOf("id" to 1, "id2" to 2)))
        // :id2 without its value is not :id followed by 2
        assertFailsWith<IllegalArgumentException> { SqlLoader.prepare("SELECT :id2 FROM t", mapOf("id" to 1)) }
    }

    @Test
    fun castsLiteralsAndCommentsAreLeftAlone() {
        val template = """
            -- :datetime = '2025-07-01 18:00:00'
            SELECT x::int, ':notAParameter', "col:umn", '12:30' /* :neither */
            FROM t WHERE w.validdate = :datetime::TIMESTAMP AND s = 'it''s :not'
        """.trimIndent()
        val statement = SqlLoader.prepare(template, mapOf("datetime" to "2025-07-01T18:00:00Z"))
        assertEquals(template.replace("= :datetime::TIMESTAMP", "= ?::TIMESTAMP"), statement.sql)
        assertEquals(listOf<Any?>("2025-07-01T18:00:00Z"), statement.parameters)
    }

    @Test
    fun aValueCannotChangeTheStatement() {
        val injection = "x' OR '1'='1"
        val statement = SqlLoader.prepare("SELECT * FROM t WHERE id = :id", mapOf("id" to injection))
        assertEquals("SELECT * FROM t WHERE id = ?", statement.sql)
        assertEquals(listOf<Any?>(injection), statement.parameters)
        assertEquals("SELECT * FROM t WHERE id = 'x'' OR ''1''=''1'", SqlLoader.inline("SELECT * FROM t WHERE id = :id", mapOf("id" to injection)))
        assertEquals("'1h; DROP TABLE x'", SqlLoader.literal("1h; DROP TABLE x"))
    }

    @Test
    fun literalsOfEachType() {
        assertEquals("NULL", SqlLoader.literal(null))
        assertEquals("TRUE", SqlLoader.literal(true))
        assertEquals("42", SqlLoader.literal(42L))
        assertEquals("1.5", SqlLoader.literal(1.5))
        assertEquals("''''", SqlLoader.literal("'"))
        assertFailsWith<IllegalArgumentException> { SqlLoader.literal(Double.NaN) }
        assertFailsWith<IllegalArgumentException> { SqlLoader.literal("a\u0000b") }
        assertFailsWith<IllegalArgumentException> { SqlLoader.literal(Any()) }
    }

    @Test
    fun valuesAreBoundToTheStatement() {
        val calls = mutableListOf<String>()
        val statement = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PreparedStatement::class.java)) { _, method, args ->
            calls.add(method.name + args.orEmpty().toList())
            null
        } as PreparedStatement
        SqlLoader.bind(statement, listOf("a'b", 2, null))
        assertEquals(listOf("setString[1, a'b]", "setObject[2, 2]", "setNull[3, ${Types.NULL}]"), calls)
        calls.clear()
        SqlLoader.bind(statement, listOf("2025-07-01T18:00:00Z"), untypedStrings = true)
        assertEquals(listOf("setObject[1, 2025-07-01T18:00:00Z, ${Types.OTHER}]"), calls)
    }

    @Test
    fun aResourceIsPrepared() {
        val statement = SqlLoader.prepareSqlFile(javaClass, "/org/molap/jdbc/sqlloader-test.sql", mapOf("id" to 1, "id2" to 2))
        assertEquals("SELECT * FROM t WHERE a = ? AND b = ?", statement.sql.trim())
        assertEquals(listOf<Any?>(1, 2), statement.parameters)
    }
}
