/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import java.math.BigDecimal
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.sql.PreparedStatement
import java.sql.Timestamp
import java.sql.Types

/**
 * SQL read from resources, with `:name` parameters.
 *
 * The values are never pasted into the text: [prepare] turns each `:name` into a `?`
 * bound in order by [bind] (JDBC), and [inline], for an engine without bound parameters (QuestDB's HTTP `/exec`), writes
 * each value as a literal ([literal]: strings quoted, their quotes doubled; numbers and booleans as such; nothing else).
 * Names match whole (`:id` is not the start of `:id2`), and none is looked for in string literals, quoted identifiers,
 * comments or PostgreSQL's `::` casts (`:datetime::TIMESTAMP` is the parameter `datetime` cast).
 *
 * @author Luc Girardin
 */
object SqlLoader {
    /** A statement whose [parameters] are bound, in order, to its `?`. */
    class SqlStatement(val sql: String, val parameters: List<Any?>) {
        override fun toString(): String = "$sql $parameters"
    }

    /** The text of a resource next to [javaClass], margins trimmed. */
    fun readSql(javaClass: Class<*>, fileName: String): String {
        val inputStream = javaClass.getResourceAsStream(fileName)
            ?: throw IllegalArgumentException("File not found: $fileName")
        return inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText().trimMargin() }
    }

    /** The resource [fileName] with its `:name` parameters as `?`, their values from [params], to [bind]. */
    fun prepareSqlFile(javaClass: Class<*>, fileName: String, params: Map<String, Any?>): SqlStatement =
        prepare(readSql(javaClass, fileName), params)

    /** The resource [fileName] with its `:name` parameters written as literals (for engines without bound parameters). */
    fun inlineSqlFile(javaClass: Class<*>, fileName: String, params: Map<String, Any?>): String =
        inline(readSql(javaClass, fileName), params)

    /** [template] with each `:name` as `?`, and the values in their order; a name without a value is refused. */
    fun prepare(template: String, params: Map<String, Any?>): SqlStatement {
        val values = ArrayList<Any?>()
        val sql = substitute(template) { name ->
            require(params.containsKey(name)) { "No value for the parameter :$name" }
            values.add(params[name])
            "?"
        }
        return SqlStatement(sql, values)
    }

    /** [template] with each `:name` replaced by the [literal] of its value; a name without a value is refused. */
    fun inline(template: String, params: Map<String, Any?>): String = substitute(template) { name ->
        require(params.containsKey(name)) { "No value for the parameter :$name" }
        literal(params[name])
    }

    /**
     * [value] as an SQL literal: `NULL`, `TRUE`/`FALSE`, a finite number, or a string in single quotes with its quotes
     * doubled (standard SQL, PostgreSQL with standard_conforming_strings, QuestDB). Other types are refused: format them
     * first (dates as ISO 8601 strings).
     */
    fun literal(value: Any?): String = when (value) {
        null -> "NULL"
        is Boolean -> if (value) "TRUE" else "FALSE"
        is Byte, is Short, is Int, is Long, is BigInteger -> value.toString()
        is BigDecimal -> value.toPlainString()
        is Double -> { require(value.isFinite()) { "Not a finite number: $value" }; value.toString() }
        is Float -> { require(value.isFinite()) { "Not a finite number: $value" }; value.toString() }
        is String -> {
            require(value.indexOf('\u0000') < 0) { "A NUL character in a string literal" }
            "'" + value.replace("'", "''") + "'"
        }
        else -> throw IllegalArgumentException("No SQL literal for a ${value::class.qualifiedName}")
    }

    /**
     * Binds [parameters] to [statement] in order. With [untypedStrings] (PostgreSQL), strings are sent without a type, as
     * a quoted literal would be, so that the server infers it from the context (`datetime = ?` compares timestamps).
     */
    fun bind(statement: PreparedStatement, parameters: List<Any?>, untypedStrings: Boolean = false) {
        parameters.forEachIndexed { i, value ->
            val index = i + 1
            when (value) {
                null -> statement.setNull(index, Types.NULL)
                is String -> if (untypedStrings) statement.setObject(index, value, Types.OTHER) else statement.setString(index, value)
                is java.time.Instant -> statement.setTimestamp(index, Timestamp.from(value))
                else -> statement.setObject(index, value)
            }
        }
    }

    /** [template] with each `:name` outside literals, quoted identifiers, comments and `::` casts given by [replacement]. */
    private fun substitute(template: String, replacement: (String) -> String): String {
        val out = StringBuilder(template.length)
        var i = 0
        val n = template.length
        fun copyUntil(end: Int) { out.append(template, i, end); i = end }
        while (i < n) {
            val c = template[i]
            when {
                c == '\'' || c == '"' -> {
                    // To the closing quote; a doubled quote closes and reopens, which comes to the same
                    val close = template.indexOf(c, i + 1)
                    copyUntil(if (close < 0) n else close + 1)
                }
                c == '-' && i + 1 < n && template[i + 1] == '-' -> {
                    val eol = template.indexOf('\n', i)
                    copyUntil(if (eol < 0) n else eol)
                }
                c == '/' && i + 1 < n && template[i + 1] == '*' -> {
                    val close = template.indexOf("*/", i + 2)
                    copyUntil(if (close < 0) n else close + 2)
                }
                c == ':' && i + 1 < n && template[i + 1] == ':' -> copyUntil(i + 2)
                c == ':' && i + 1 < n && isNameStart(template[i + 1]) && (i == 0 || !isNamePart(template[i - 1])) -> {
                    var end = i + 2
                    while (end < n && isNamePart(template[end])) end++
                    out.append(replacement(template.substring(i + 1, end)))
                    i = end
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    private fun isNameStart(c: Char) = c == '_' || c in 'a'..'z' || c in 'A'..'Z'
    private fun isNamePart(c: Char) = isNameStart(c) || c in '0'..'9'
}
