/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

/**
 * Thrown when a query cannot be parsed or run: [position] is the 0-based character offset in [query] of the part at
 * fault (of the query as a whole where no part is).
 *
 * @author Luc Girardin
 */
class SqlException(message: String, val query: String, val position: Int) :
    IllegalArgumentException("$message (at position $position: ${excerpt(query, position)})") {
    private companion object {
        fun excerpt(query: String, position: Int): String {
            val from = maxOf(0, position - 20)
            val to = minOf(query.length, position + 30)
            val before = (if (from > 0) "…" else "") + query.substring(from, minOf(position, query.length))
            val after = if (position < query.length) query.substring(position, to) + (if (to < query.length) "…" else "") else ""
            return "\"$before⟨here⟩$after\"".replace('\n', ' ')
        }
    }
}

/**
 * The kinds of tokens of a query.
 *
 * @author Luc Girardin
 */
internal enum class SqlTokenType { WORD, QUOTED, STRING, NUMBER, SYMBOL, EOF }

/**
 * A token of a query: [text] its source, [value] its content (the identifier of a quoted name, the text of a string,
 * the word itself), [position] where it starts.
 *
 * @author Luc Girardin
 */
internal class SqlToken(val type: SqlTokenType, val text: String, val value: String, val position: Int) {
    /** Whether this is the word [word] (in any case). */
    fun isWord(word: String): Boolean = type == SqlTokenType.WORD && value.equals(word, ignoreCase = true)

    fun isWord(words: Set<String>): Boolean = type == SqlTokenType.WORD && value.uppercase() in words

    fun isSymbol(symbol: String): Boolean = type == SqlTokenType.SYMBOL && text == symbol

    fun describe(): String = if (type == SqlTokenType.EOF) "end of query" else "'$text'"
}

/**
 * Splits a query into tokens: words, quoted names ("x", `x`, [x]), strings ('x', '' a quote), numbers, symbols.
 *
 * @author Luc Girardin
 */
internal class SqlLexer(private val query: String) {
    private var pos = 0

    fun tokenize(): List<SqlToken> {
        val tokens = ArrayList<SqlToken>()
        while (true) {
            skipBlanks()
            if (pos >= query.length) {
                tokens.add(SqlToken(SqlTokenType.EOF, "", "", query.length))
                return tokens
            }
            val c = query[pos]
            val start = pos
            when {
                c.isLetter() || c == '_' -> {
                    while (pos < query.length && (query[pos].isLetterOrDigit() || query[pos] == '_' || query[pos] == '$')) pos++
                    val text = query.substring(start, pos)
                    tokens.add(SqlToken(SqlTokenType.WORD, text, text, start))
                }
                c.isDigit() || (c == '.' && query.getOrNull(pos + 1)?.isDigit() == true) -> {
                    while (pos < query.length && query[pos].isDigit()) pos++
                    if (pos < query.length && query[pos] == '.' && query.getOrNull(pos + 1)?.isLetter() != true) {
                        pos++
                        while (pos < query.length && query[pos].isDigit()) pos++
                    }
                    if (pos < query.length && (query[pos] == 'e' || query[pos] == 'E')) {
                        var k = pos + 1
                        if (k < query.length && (query[k] == '+' || query[k] == '-')) k++
                        if (k < query.length && query[k].isDigit()) {
                            pos = k
                            while (pos < query.length && query[pos].isDigit()) pos++
                        }
                    }
                    val text = query.substring(start, pos)
                    tokens.add(SqlToken(SqlTokenType.NUMBER, text, text, start))
                }
                c == '\'' || c == '"' || c == '`' || c == '[' -> {
                    val string = c == '\''
                    val value = quoted(c, if (c == '[') ']' else c, if (string) "string" else "name")
                    tokens.add(SqlToken(if (string) SqlTokenType.STRING else SqlTokenType.QUOTED, query.substring(start, pos), value, start))
                }
                else -> {
                    val two = if (pos + 1 < query.length) query.substring(pos, pos + 2) else ""
                    val symbol = when {
                        two in TWO_CHARACTER_SYMBOLS -> two
                        c in SYMBOLS -> c.toString()
                        else -> throw SqlException("Unexpected character '$c'", query, pos)
                    }
                    pos += symbol.length
                    tokens.add(SqlToken(SqlTokenType.SYMBOL, symbol, symbol, start))
                }
            }
        }
    }

    private fun skipBlanks() {
        while (pos < query.length) {
            val c = query[pos]
            when {
                c.isWhitespace() -> pos++
                c == '-' && query.getOrNull(pos + 1) == '-' -> {
                    while (pos < query.length && query[pos] != '\n') pos++
                }
                c == '/' && query.getOrNull(pos + 1) == '*' -> {
                    val end = query.indexOf("*/", pos + 2)
                    if (end < 0) throw SqlException("Unterminated comment", query, pos)
                    pos = end + 2
                }
                else -> return
            }
        }
    }

    /** The content between the [open] quote at the current position and the [close] one (doubled: itself). */
    private fun quoted(open: Char, close: Char, what: String): String {
        val start = pos
        pos++
        val sb = StringBuilder()
        while (true) {
            if (pos >= query.length) throw SqlException("Unterminated $what", query, start)
            val c = query[pos]
            if (c == close) {
                if (open == close && query.getOrNull(pos + 1) == close) {
                    sb.append(close)
                    pos += 2
                    continue
                }
                pos++
                if (what == "name" && sb.isEmpty()) throw SqlException("Empty name", query, start)
                return sb.toString()
            }
            sb.append(c)
            pos++
        }
    }

    private companion object {
        val TWO_CHARACTER_SYMBOLS = setOf("<=", ">=", "<>", "!=", "==", "||", "::", "&&", "=>")
        const val SYMBOLS = "(),.;*+-/%^=<>!"
    }
}
