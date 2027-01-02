/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import kotlin.math.PI
import kotlin.math.abs
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A tuple backed by a map; field types are given explicitly. */
private class MapTuple(private val values: Map<String, Any?>, private val types: Map<String, KClass<*>>, override val row: Int = 0) :
    Tuple, Schema {
    override val schema: Schema get() = this
    override fun getColumnType(field: String): KClass<*> = types[field] ?: Any::class
    override fun get(field: String): Any? = values[field]
}

class ExpressionParserTest {
    private val tuple = MapTuple(
        mapOf("x" to 10, "y" to 2.5, "l" to 7L, "name" to "Alice", "flag" to true, "my field" to 3, "true" to 42, "n" to null),
        mapOf(
            "x" to Int::class, "y" to Double::class, "l" to Long::class, "name" to String::class,
            "flag" to Boolean::class, "my field" to Int::class, "true" to Int::class, "n" to String::class,
        ),
        row = 5,
    )

    private fun eval(expression: String): Any? = ExpressionParser.parse(expression).get(tuple)

    private fun type(expression: String): KClass<*> = ExpressionParser.parse(expression).getType(tuple)

    private fun assertClose(expected: Double, actual: Any?) {
        assertTrue(actual is Double && abs(expected - actual) < 1e-9, "expected $expected but was $actual")
    }

    @Test
    fun precedence() {
        assertEquals(7, eval("1 + 2 * 3"))
        assertEquals(9, eval("(1 + 2) * 3"))
        assertEquals(5, eval("1 + 2 ^ 2"))
        assertEquals(true, eval("1 + 1 = 2 AND 3 > 2"))
        // AND binds tighter than XOR, which binds tighter than OR
        assertEquals(true, eval("TRUE OR FALSE AND FALSE"))
        assertEquals(false, eval("TRUE XOR TRUE AND TRUE"))
        assertEquals(true, eval("FALSE XOR TRUE OR FALSE"))
        // unary minus binds tightest
        assertEquals(4, eval("-2 ^ 2"))
        assertEquals(-6, eval("-x / 5 * 3"))
    }

    @Test
    fun associativity() {
        assertEquals(5, eval("10 - 3 - 2"))
        assertEquals(1, eval("12 / 3 / 4"))
        assertEquals(64, eval("2 ^ 3 ^ 2"))
        // % shares the precedence of + and -
        assertEquals(0, eval("10 - 4 % 3"))
        assertEquals(0, eval("7 % 4 - 3"))
    }

    @Test
    fun numericPromotion() {
        assertEquals(Int::class, type("1 + 2"))
        assertEquals(3, eval("7 / 2"))
        assertEquals(Long::class, type("1 + 2L"))
        assertEquals(9L, eval("2L + x - 3"))
        assertEquals(Float::class, type("1 + 2.5f"))
        assertEquals(3.5f, eval("1 + 2.5f"))
        assertEquals(Double::class, type("1.5f + 2.0"))
        assertEquals(3.5, eval("7 / 2.0"))
        assertEquals(Double::class, type("x * y"))
        assertEquals(25.0, eval("x * y"))
        assertEquals(Long::class, type("l * 2"))
        assertEquals(14L, eval("l * 2"))
        assertEquals(Int::class, type("2 ^ 10"))
        assertEquals(1024, eval("2 ^ 10"))
        // floating point % uses prefuse's IEEE-style remainder
        assertEquals(-0.5, eval("7.5 % 2"))
        assertEquals(1, eval("7 % 2"))
    }

    @Test
    fun literals() {
        assertEquals(31, eval("0x1F"))
        assertEquals(-1, eval("0xFFFFFFFF"))
        assertEquals(255L, eval("0xFFL"))
        assertEquals(12L, eval("12L"))
        assertEquals(0.5, eval(".5"))
        assertEquals(2000000.0, eval("2e6"))
        assertEquals(0.025, eval("2.5E-2"))
        assertEquals(1.5f, eval("1.5f"))
        assertEquals(Float::class, type("1.5F"))
        assertEquals("it's", eval("'it\\'s'"))
        assertEquals("a\"b\tc", eval("\"a\\\"b\\tc\""))
        assertEquals("A", eval("'\\101'"))
        assertNull(eval("null"))
        assertEquals(Any::class, type("NULL"))
        assertEquals(true, eval("TRUE"))
        assertEquals(false, eval("false"))
    }

    @Test
    fun stringConcatenation() {
        assertEquals(String::class, type("'a' + 'b'"))
        assertEquals("ab", eval("'a' + 'b'"))
        assertEquals("Alice is 10", eval("name + ' is ' + x"))
        assertEquals("x=12", eval("'x=' + (x + 2)"))
        assertEquals("Alice", eval("name + n"))
    }

    @Test
    fun comparisons() {
        assertEquals(true, eval("x = 10"))
        assertEquals(true, eval("x == 10.0"))
        assertEquals(true, eval("x != 11"))
        assertEquals(true, eval("x <> 11"))
        assertEquals(true, eval("y < x"))
        assertEquals(true, eval("y <= 2.5"))
        assertEquals(true, eval("l >= 7"))
        assertEquals(false, eval("l > 7"))
        assertEquals(true, eval("name = 'Alice'"))
        assertEquals(true, eval("name < 'Bob'"))
        assertEquals(true, eval("'apple' < 'cherry'"))
        assertEquals(false, eval("name > 'Bob'"))
        assertEquals(true, eval("n = null"))
        assertEquals(true, eval("name != null"))
    }

    @Test
    fun logic() {
        assertEquals(true, eval("TRUE AND TRUE"))
        assertEquals(false, eval("TRUE && FALSE"))
        assertEquals(true, eval("FALSE OR TRUE"))
        assertEquals(false, eval("FALSE || FALSE"))
        assertEquals(true, eval("TRUE XOR FALSE"))
        assertEquals(false, eval("TRUE XOR TRUE"))
        assertEquals(true, eval("TRUE XOR TRUE XOR TRUE"))
        assertEquals(false, eval("NOT TRUE"))
        assertEquals(true, eval("!FALSE"))
        assertEquals(true, eval("NOT NOT TRUE"))
        assertEquals(true, eval("flag AND x > 5"))
        assertEquals(false, eval("NOT (flag OR x < 5)"))
        assertIs<NotPredicate>(ExpressionParser.parse("NOT flag"))
        assertIs<ColumnExpression>(ExpressionParser.parse("NOT NOT flag"))
        val and = assertIs<AndPredicate>(ExpressionParser.parse("flag AND flag AND x > 1"))
        assertEquals(3, and.size)
    }

    @Test
    fun ifThenElse() {
        assertEquals("big", eval("IF x > 5 THEN 'big' ELSE 'small'"))
        assertEquals("small", eval("if x > 50 then 'big' else 'small'"))
        assertEquals(String::class, type("IF flag THEN 'a' ELSE 'b'"))
        assertEquals(Double::class, type("IF flag THEN 1 ELSE 2.5"))
        assertEquals(1.0, eval("IF flag THEN 1 ELSE 2.5"))
        assertEquals(3, eval("IF FALSE THEN 1 ELSE IF TRUE THEN 3 ELSE 4"))
        assertEquals(12, eval("2 + IF flag THEN x ELSE 0"))
    }

    @Test
    fun fieldReferences() {
        assertEquals(4, eval("[my field] + 1"))
        assertEquals(42, eval("[true]"))
        assertEquals(10, eval("[x]"))
        assertEquals(Int::class, type("[my field]"))
        assertEquals(setOf("x", "my field", "name"), ExpressionAnalyzer.getReferencedColumns(ExpressionParser.parse("x + [my field] > LENGTH(name)")))
    }

    @Test
    fun caseInsensitiveKeywords() {
        assertEquals(true, eval("true and not false"))
        assertEquals(true, eval("TRUE AND NOT FALSE"))
        assertEquals(true, eval("false xor true or false"))
        assertEquals(true, eval("n = NULL"))
        assertEquals("small", eval("IF x > 50 THEN 'big' ELSE 'small'"))
        // function names are case-insensitive
        assertEquals(3.0, eval("sqrt(9)"))
        assertEquals(3.0, eval("Sqrt(9)"))
        // mixed-case keywords are field references, as in prefuse
        assertIs<ColumnExpression>(ExpressionParser.parse("True"))
    }

    @Test
    fun mathFunctions() {
        assertEquals(true, eval("ISNAN(0.0 / 0.0)"))
        assertEquals(false, eval("ISNAN(1.5)"))
        assertEquals(Boolean::class, type("ISNAN(1.5)"))
        assertEquals(3.0, eval("ABS(-3)"))
        assertEquals(Double::class, type("ABS(-3)"))
        assertEquals(4.0, eval("CEIL(3.2)"))
        assertEquals(4.0, eval("CEILING(3.2)"))
        assertEquals(3.0, eval("FLOOR(3.8)"))
        assertEquals(3.0, eval("ROUND(2.5)"))
        assertEquals(-2.0, eval("ROUND(-2.5)"))
        assertEquals(0.0, eval("ROUND(0.49999999999999994)"))
        assertEquals(0.0, eval("ROUND(-0.3)"))
        // neither 0 nor the largest Long
        assertEquals(Double.NaN, eval("ROUND(0.0 / 0.0)"))
        assertEquals(1e19, eval("ROUND(1e19)"))
        assertEquals(Double.NEGATIVE_INFINITY, eval("ROUND(-1.0 / 0.0)"))
        assertEquals(5.0, eval("MAX(1, 5, 3)"))
        assertEquals(1.0, eval("MIN(4, 1, 3)"))
        assertEquals(9.0, eval("SUM(2, 3, 4)"))
        assertEquals(8.0, eval("POW(2, 3)"))
        assertEquals(8.0, eval("POWER(2, 3)"))
        assertEquals(1.0, eval("MOD(7, 3)"))
        assertEquals(-1, eval("SIGN(-4.2)"))
        assertEquals(Int::class, type("SIGN(x)"))
        assertClose(PI, eval("PI()"))
        assertClose(2.0, eval("LOG10(100)"))
        assertClose(3.0, eval("LOG2(8)"))
        assertClose(3.0, eval("LOG(2, 8)"))
        assertClose(1.0, eval("LOG(E())"))
        assertClose(180.0, eval("DEGREES(PI())"))
        assertClose(-3.0, eval("SAFESQRT(-9)"))
        assertClose(0.0, eval("SIN(0)"))
        assertEquals(5, eval("ROW()"))
        val r = eval("RAND()") as Double
        assertTrue(r >= 0.0 && r < 1.0)
    }

    @Test
    fun stringFunctions() {
        assertEquals("ALICE", eval("UPPER(name)"))
        assertEquals("alice", eval("LCASE(name)"))
        assertEquals(5, eval("LENGTH(name)"))
        assertEquals(Int::class, type("LENGTH(name)"))
        assertEquals("Hello World", eval("CAP('hELLO wORLD')"))
        assertEquals("abc", eval("CONCAT('a', 'b', NULL, 'c')"))
        assertEquals("a-b-c", eval("CONCAT_WS('-', 'a', 'b', 'c')"))
        assertEquals("Al", eval("LEFT(name, 2)"))
        assertEquals("ce", eval("RIGHT(name, 2)"))
        assertEquals("lic", eval("SUBSTRING(name, 1, 3)"))
        assertEquals("ice", eval("MID(name, 2)"))
        // clamped to the string when it is shorter than asked
        assertEquals("Alice", eval("LEFT(name, 10)"))
        assertEquals("Alice", eval("RIGHT(name, 10)"))
        assertEquals("", eval("LEFT(name, -1)"))
        assertEquals("ice", eval("SUBSTRING(name, 2, 10)"))
        assertEquals("", eval("SUBSTRING(name, 7, 2)"))
        assertEquals("", eval("MID(name, 9)"))
        assertEquals("", eval("SUBSTRING(name, 1, -1)"))
        assertEquals(2, eval("POSITION('ic', name)"))
        assertEquals("ecilA", eval("REVERSE(name)"))
        assertEquals("ababab", eval("REPEAT('ab', 3)"))
        assertEquals("Alyce", eval("REPLACE(name, 'i', 'y')"))
        // the text itself, not a pattern
        assertEquals("a-b", eval("REPLACE('a.b', '.', '-')"))
        assertEquals("axb", eval("REPLACE('axb', '.', '-')"))
        assertEquals("c-d", eval("REPLACE('c+d', '+', '-')"))
        assertEquals("a\$1", eval("REPLACE('ab', 'b', '\$1')"))
        assertEquals("ba", eval("REPLACE('aaa', 'aa', 'b')"))
        assertEquals("abc", eval("REPLACE('abc', '', '-')"))
        assertEquals("a-b", eval("REGEXP_REPLACE('a.b', '[.]', '-')"))
        assertEquals("xyxAl", eval("LPAD('Al', 5, 'xy')"))
        assertEquals("Alxyx", eval("RPAD('Al', 5, 'xy')"))
        assertEquals("   ", eval("SPACE(3)"))
        assertEquals("AXYce", eval("INSERT(name, 1, 2, 'XY')"))
        assertEquals("3.14", eval("FORMAT(3.14159, 2)"))
        assertEquals("-2.50", eval("FORMAT(-2.5, 2)"))
        assertEquals("3", eval("FORMAT(2.5, 0)"))
    }

    @Test
    fun colorFunctions() {
        assertEquals(0xFFFF8000.toInt(), eval("RGB(255, 128, 0)"))
        assertEquals(0x80FF0000.toInt(), eval("RGBA(255, 0, 0, 128)"))
        assertEquals(0xFF808080.toInt(), eval("GRAY(128)"))
        assertEquals(0x40808080, eval("GRAY(128, 64)"))
        assertEquals(0xFF00FF00.toInt(), eval("HEX('#00FF00')"))
        assertEquals(0x8000FF00.toInt(), eval("HEX('8000FF00')"))
        assertEquals(0xFFFF0000.toInt(), eval("HSB(0, 1, 1)"))
        assertEquals(0xFF0000FF.toInt(), eval("HSB(2.0 / 3, 1, 1)"))
        assertEquals(0x80FFFFFF.toInt(), eval("HSBA(0, 0, 1, 0.5)"))
        assertEquals(0xFF808080.toInt(), eval("COLORINTERP(RGB(0, 0, 0), RGB(255, 255, 255), 0.5)"))
        assertEquals(Int::class, type("RGB(1, 2, 3)"))
        assertEquals(0xFF102030.toInt(), ColorLib.rgb(0x10, 0x20, 0x30))
    }

    @Test
    fun deepNesting() {
        for ((open, close) in listOf("(" to ")", "ABS(" to ")", "- " to "", "IF TRUE THEN " to " ELSE 0")) {
            fun nested(depth: Int) = open.repeat(depth) + "1" + close.repeat(depth)
            ExpressionParser.parse(nested(150))
            assertTrue(assertFailsWith<ParseException> { ExpressionParser.parse(nested(100_000)) }.message!!.contains("Nested"))
        }
        // one after the other are not nested
        ExpressionParser.parse(List(1000) { "(1)" }.joinToString(" + "))
        ExpressionParser.parse("IF x = 1 THEN 2 ELSE ".repeat(1000) + "3 + 4")
        assertEquals(
            ExpressionParser.parse("IF a THEN 1 ELSE (IF b THEN 2 ELSE (3 + 4))".replace("a ", "x > 1 ").replace("b ", "x > 2 ")).toString(),
            ExpressionParser.parse("IF x > 1 THEN 1 ELSE IF x > 2 THEN 2 ELSE 3 + 4").toString(),
        )
    }

    @Test
    fun parseErrors() {
        fun error(expression: String): ParseException = assertFailsWith<ParseException> { ExpressionParser.parse(expression) }

        assertTrue(error("").message!!.contains("No expression provided"))
        assertEquals(4, error("1 + ").position)
        assertTrue(error("(1 + 2").message!!.contains("Expected ')'"))
        assertTrue(error("1 2").message!!.contains("Unexpected '2'"))
        assertTrue(error("'abc").message!!.contains("Unterminated string"))
        assertTrue(error("[abc").message!!.contains("Unterminated field reference"))
        assertTrue(error("1 # 2").message!!.contains("Unexpected character '#'"))
        assertTrue(error("FOO(1)").message!!.contains("Unknown function 'FOO'"))
        assertTrue(error("SQRT(1, 2)").message!!.contains("at most 1"))
        assertTrue(error("ATAN2(1)").message!!.contains("at least 2"))
        assertTrue(error("NOT 1").message!!.contains("Can't negate a non-predicate"))
        assertTrue(error("1 AND TRUE").message!!.contains("must be a boolean predicate"))
        assertTrue(error("IF 1 THEN 2 ELSE 3").message!!.contains("IF-statement test must be a predicate"))
        assertTrue(error("IF TRUE THEN 2").message!!.contains("Expected ELSE"))
        assertTrue(error("99999999999").message!!.contains("out of range"))
        assertNull(ExpressionParser.parseOrNull("1 +"))
        assertFailsWith<ParseException> { ExpressionParser.predicate("1 + 2") }
        assertIs<Predicate>(ExpressionParser.predicate("x > 1"))
    }

    @Test
    fun toStringRoundTrip() {
        val e = ExpressionParser.parse("IF [my field] > 1 AND NOT flag THEN SQRT(x * 2) ELSE 'none'")
        assertEquals(e.toString(), ExpressionParser.parse(e.toString()).toString())
        assertEquals("none", ExpressionParser.parse(e.toString()).get(tuple))
    }
}
