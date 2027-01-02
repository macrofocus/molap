/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from prefuse, Copyright (c) 2004-2011 Regents of the University of California (BSD licence), and modified:
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.expression

/**
 * Thrown when an expression cannot be parsed. [position] is the 0-based character offset of the error in
 * [expression].
 *
 * @author Luc Girardin
 */
class ParseException(message: String, val expression: String, val position: Int) :
    IllegalArgumentException("$message (at position $position in \"$expression\")")

/**
 * Parser for the prefuse expression language, an SQL-like language for computing values from data fields.
 *
 * - Literals: `TRUE`, `FALSE`, `NULL`, integers (`1`, `0x1F`), longs (`1L`), doubles (`1.0`, `.5`, `2e6`),
 *   floats (`1.0f`), strings (`"text"` or `'text'`, with `\n \t \b \r \f \\ \' \"` and octal escapes).
 * - Field references: `name` or `[name with spaces]` (brackets also allow names clashing with keywords).
 * - Dates and times (LocalDate, LocalDateTime, Instant) compare with each other and with ISO texts, `at > '2027-01-01 05:00'`, those
 *   without a zone in UTC.
 * - Operators, from lowest to highest precedence: `OR`/`||`, `XOR`, `AND`/`&&`, `=`/`==` `!=`/`<>`,
 *   `<` `>` `<=` `>=`, `+` `-` `%`, `*` `/` `^`, unary `+` `-` `NOT`/`!`. All binary operators are
 *   left-associative. `+` concatenates when either side is a String.
 * - `IF test THEN x ELSE y`, parentheses, and function calls such as `SQRT(x)` (see [FunctionTable]).
 * - SQL forms: `CASE WHEN test THEN x [WHEN …] [ELSE y] END` and `CASE x WHEN value THEN y … END` (a missing ELSE is
 *   null), `x [NOT] IN (a, b, …)`, `x [NOT] BETWEEN a AND b` (inclusive), `x IS [NOT] NULL`, `x [NOT] LIKE 'a%_'`
 *   and `ILIKE` (ignoring case). Their words (CASE, WHEN, END, IN, BETWEEN, IS, LIKE, ILIKE) are operators only where
 *   one is expected, so fields of those names still work elsewhere.
 *
 * Keywords are recognized in all upper case or all lower case (a mixed-case word is a field reference); function
 * names are case-insensitive.
 *
 * @author Luc Girardin
 */
object ExpressionParser {
    /** Parses [expression], throwing a [ParseException] if it is not valid. */
    fun parse(expression: String): Expression = Parser(expression, Lexer(expression).tokenize()).parse()

    /**
     * Parses [expression] for the columns of the [schema], throwing a [ParseException] also if it compares dates or times with a text that
     * is none, as `day > 'yesterday'`.
     */
    fun parse(expression: String, schema: Schema): Expression = parse(expression).also { checkTimes(it, expression, schema) }

    /** Parses [expression], returning null if it is not valid. */
    fun parseOrNull(expression: String): Expression? = try {
        parse(expression)
    } catch (e: ParseException) {
        null
    }

    /** Parses [expression] as a predicate, throwing a [ParseException] if it is not a valid boolean expression. */
    fun predicate(expression: String): Predicate {
        val e = parse(expression)
        return e as? Predicate ?: throw ParseException("Expression is not a predicate", expression, 0)
    }
}

/**
 * The kinds of tokens, each with its [description] in the messages of errors.
 *
 * @author Luc Girardin
 */
internal enum class TokenType(val description: String) {
    TRUE("TRUE"), FALSE("FALSE"), NULL("NULL"), IF("IF"), THEN("THEN"), ELSE("ELSE"),
    AND("AND"), OR("OR"), NOT("NOT"), XOR("XOR"),
    INT("integer"), LONG("long"), DOUBLE("double"), FLOAT("float"), STRING("string"),
    QUOTED("[field]"), IDENTIFIER("identifier"),
    LPAREN("'('"), RPAREN("')'"), COMMA("','"),
    EQ("'='"), NE("'!='"), GT("'>'"), LT("'<'"), LE("'<='"), GE("'>='"),
    ADD("'+'"), SUB("'-'"), MUL("'*'"), DIV("'/'"), POW("'^'"), MOD("'%'"), CONCAT("'||'"),
    EOF("end of expression"),
}

/**
 * A token of an expression: its [text], where it starts and, for a literal, its [value].
 *
 * @author Luc Girardin
 */
internal class Token(val type: TokenType, val text: String, val position: Int, val value: Any? = null) {
    fun describe(): String = if (type == TokenType.EOF || type == TokenType.CONCAT) type.description else "'$text'"
}

/**
 * Splits the text of an expression into its tokens.
 *
 * @author Luc Girardin
 */
internal class Lexer(private val input: String) {
    private var pos = 0
    private val tokens = ArrayList<Token>()

    fun tokenize(): List<Token> {
        while (true) {
            while (pos < input.length && input[pos].isWhitespace()) pos++
            if (pos >= input.length) {
                tokens.add(Token(TokenType.EOF, "", pos))
                return tokens
            }
            val c = input[pos]
            when {
                c.isDigit() || (c == '.' && peek(1)?.isDigit() == true) -> number()
                c == '"' || c == '\'' -> string(c)
                c == '[' -> quoted()
                isIdentifierStart(c) -> identifier()
                else -> operator(c)
            }
        }
    }

    private fun peek(offset: Int): Char? = input.getOrNull(pos + offset)

    private fun error(message: String, at: Int = pos): Nothing = throw ParseException(message, input, at)

    private fun add(type: TokenType, start: Int, value: Any? = null) {
        tokens.add(Token(type, input.substring(start, pos), start, value))
    }

    private fun isIdentifierStart(c: Char) = c.isLetter() || c == '_' || c == '$'

    private fun isIdentifierPart(c: Char) = isIdentifierStart(c) || c.isDigit()

    private fun identifier() {
        val start = pos
        while (pos < input.length && isIdentifierPart(input[pos])) pos++
        val text = input.substring(start, pos)
        val keyword = KEYWORDS[text.uppercase()]
        if (keyword != null && (text == text.uppercase() || text == text.lowercase())) {
            add(keyword, start)
        } else {
            add(TokenType.IDENTIFIER, start, text)
        }
    }

    private fun quoted() {
        val start = pos
        val end = input.indexOf(']', pos + 1)
        if (end < 0) error("Unterminated field reference, missing ']'")
        if (end == pos + 1) error("Empty field reference '[]'")
        pos = end + 1
        add(TokenType.QUOTED, start, input.substring(start + 1, end))
    }

    private fun string(quote: Char) {
        val start = pos
        val sb = StringBuilder()
        pos++
        while (true) {
            if (pos >= input.length) error("Unterminated string literal", start)
            val c = input[pos]
            when {
                c == quote -> {
                    pos++
                    add(TokenType.STRING, start, sb.toString())
                    return
                }
                c == '\n' || c == '\r' -> error("Line break in string literal", pos)
                c == '\\' -> {
                    val e = peek(1) ?: error("Unterminated string literal", start)
                    pos += 2
                    when (e) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'r' -> sb.append('\r')
                        'f' -> sb.append('\u000C')
                        '\\', '\'', '"' -> sb.append(e)
                        in '0'..'7' -> {
                            // up to 3 octal digits, the first of a 3-digit escape being 0-3
                            var value = e - '0'
                            val maxDigits = if (e <= '3') 3 else 2
                            var digits = 1
                            while (digits < maxDigits && pos < input.length && input[pos] in '0'..'7') {
                                value = value * 8 + (input[pos] - '0')
                                pos++
                                digits++
                            }
                            sb.append(value.toChar())
                        }
                        else -> error("Invalid escape sequence '\\$e'", pos - 2)
                    }
                }
                else -> {
                    sb.append(c)
                    pos++
                }
            }
        }
    }

    private fun digits(predicate: (Char) -> Boolean): String {
        val start = pos
        while (pos < input.length && predicate(input[pos])) pos++
        return input.substring(start, pos)
    }

    private fun number() {
        val start = pos
        // hexadecimal
        if (input[pos] == '0' && (peek(1) == 'x' || peek(1) == 'X')) {
            pos += 2
            val hex = digits { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            if (hex.isEmpty()) error("Invalid hexadecimal literal", start)
            if (peek(0) == 'l' || peek(0) == 'L') {
                pos++
                if (hex.length > 16) error("Long literal out of range", start)
                add(TokenType.LONG, start, hex.toULong(16).toLong())
            } else {
                if (hex.length > 8) error("Integer literal out of range", start)
                add(TokenType.INT, start, hex.toLong(16).toInt())
            }
            return
        }
        val integerPart = digits { it in '0'..'9' }
        var fractionPart: String? = null
        var exponent = ""
        if (peek(0) == '.') {
            pos++
            fractionPart = digits { it in '0'..'9' }
        }
        val e = peek(0)
        if (e == 'e' || e == 'E') {
            var lookahead = 1
            if (peek(1) == '+' || peek(1) == '-') lookahead++
            if (peek(lookahead)?.let { it in '0'..'9' } == true) {
                val expStart = pos
                pos += lookahead
                digits { it in '0'..'9' }
                exponent = input.substring(expStart, pos)
            }
        }
        if (fractionPart != null || exponent.isNotEmpty()) {
            val normalized = (integerPart.ifEmpty { "0" }) + "." + (fractionPart?.ifEmpty { "0" } ?: "0") + exponent
            if (peek(0) == 'f' || peek(0) == 'F') {
                pos++
                add(TokenType.FLOAT, start, normalized.toFloat())
            } else {
                add(TokenType.DOUBLE, start, normalized.toDouble())
            }
        } else if (peek(0) == 'l' || peek(0) == 'L') {
            pos++
            add(TokenType.LONG, start, integerPart.toLongOrNull() ?: error("Long literal out of range", start))
        } else {
            add(TokenType.INT, start, integerPart.toIntOrNull() ?: error("Integer literal out of range", start))
        }
    }

    private fun operator(c: Char) {
        val start = pos
        val next = peek(1)
        val (type, length) = when (c) {
            '(' -> TokenType.LPAREN to 1
            ')' -> TokenType.RPAREN to 1
            ',' -> TokenType.COMMA to 1
            '=' -> TokenType.EQ to (if (next == '=') 2 else 1)
            '!' -> if (next == '=') TokenType.NE to 2 else TokenType.NOT to 1
            '<' -> when (next) {
                '=' -> TokenType.LE to 2
                '>' -> TokenType.NE to 2
                else -> TokenType.LT to 1
            }
            '>' -> if (next == '=') TokenType.GE to 2 else TokenType.GT to 1
            '&' -> if (next == '&') TokenType.AND to 2 else error("Unexpected character '&' (did you mean '&&'?)")
            '|' -> if (next == '|') TokenType.OR to 2 else error("Unexpected character '|' (did you mean '||'?)")
            '+' -> TokenType.ADD to 1
            '-' -> TokenType.SUB to 1
            '*' -> TokenType.MUL to 1
            '/' -> TokenType.DIV to 1
            '^' -> TokenType.POW to 1
            '%' -> TokenType.MOD to 1
            ConcatExpression.SYMBOL -> TokenType.CONCAT to 1
            else -> error("Unexpected character '$c'")
        }
        pos += length
        add(type, start)
    }

    private companion object {
        val KEYWORDS = mapOf(
            "TRUE" to TokenType.TRUE, "FALSE" to TokenType.FALSE, "NULL" to TokenType.NULL,
            "IF" to TokenType.IF, "THEN" to TokenType.THEN, "ELSE" to TokenType.ELSE,
            "AND" to TokenType.AND, "OR" to TokenType.OR, "NOT" to TokenType.NOT, "XOR" to TokenType.XOR,
        )
    }
}

/**
 * Recursive-descent parser mirroring the productions of the original JavaCC grammar.
 *
 * @author Luc Girardin
 */
internal class Parser(private val input: String, private val tokens: List<Token>) {
    private var index = 0

    private val current: Token
        get() = tokens[index]

    private fun next(): Token = tokens[index++]

    private fun at(vararg types: TokenType): Boolean = current.type in types

    private fun error(message: String, token: Token = current): Nothing = throw ParseException(message, input, token.position)

    private fun expect(type: TokenType): Token {
        if (current.type != type) error("Expected ${type.description} but found ${current.describe()}")
        return next()
    }

    fun parse(): Expression {
        if (at(TokenType.EOF)) error("No expression provided")
        val e = expression()
        if (!at(TokenType.EOF)) error("Unexpected ${current.describe()}")
        return e
    }

    private var depth = 0

    /** What [parse] reads, one level deeper: an error beyond [MAXIMUM_DEPTH], where the stack would overflow at some point. */
    private inline fun deeper(parse: () -> Expression): Expression {
        if (++depth > MAXIMUM_DEPTH) error("Nested more than $MAXIMUM_DEPTH levels deep")
        return parse().also { depth-- }
    }

    private fun expression(): Expression = deeper { orExpression() }

    private fun predicate(e: Expression, operator: String, token: Token): Predicate =
        e as? Predicate ?: error("Operand of $operator must be a boolean predicate, found $e", token)

    private fun orExpression(): Expression {
        var l = xorExpression()
        while (at(TokenType.OR)) {
            val t = next()
            val r = predicate(xorExpression(), "OR", t)
            l = if (l is OrPredicate) l.apply { add(r) } else OrPredicate(predicate(l, "OR", t), r)
        }
        return l
    }

    private fun xorExpression(): Expression {
        var l = andExpression()
        while (at(TokenType.XOR)) {
            val t = next()
            val r = predicate(andExpression(), "XOR", t)
            l = if (l is XorPredicate) l.apply { add(r) } else XorPredicate(predicate(l, "XOR", t), r)
        }
        return l
    }

    private fun andExpression(): Expression {
        var l = equalityExpression()
        while (at(TokenType.AND)) {
            val t = next()
            val r = predicate(equalityExpression(), "AND", t)
            l = if (l is AndPredicate) l.apply { add(r) } else AndPredicate(predicate(l, "AND", t), r)
        }
        return l
    }

    private fun equalityExpression(): Expression {
        var l = relationalExpression()
        while (at(TokenType.EQ, TokenType.NE)) {
            val op = if (next().type == TokenType.EQ) ComparisonPredicate.Operation.EQ else ComparisonPredicate.Operation.NEQ
            l = ComparisonPredicate(op, l, relationalExpression())
        }
        return l
    }

    private fun relationalExpression(): Expression {
        var l = concatExpression()
        while (true) {
            if (at(TokenType.LT, TokenType.GT, TokenType.LE, TokenType.GE)) {
                val op = when (next().type) {
                    TokenType.LT -> ComparisonPredicate.Operation.LT
                    TokenType.GT -> ComparisonPredicate.Operation.GT
                    TokenType.LE -> ComparisonPredicate.Operation.LTEQ
                    else -> ComparisonPredicate.Operation.GTEQ
                }
                l = ComparisonPredicate(op, l, concatExpression())
                continue
            }
            // IN, BETWEEN, LIKE, ILIKE (each possibly after NOT) and IS [NOT] NULL: words that are operators only
            // here, after an operand, so that fields of those names stay fields elsewhere
            val negated = at(TokenType.NOT) && isWord(1, "IN", "BETWEEN", "LIKE", "ILIKE")
            val operator = if (negated) tokens[index + 1] else current
            when {
                isWord(if (negated) 1 else 0, "IN") -> {
                    if (negated) next()
                    next()
                    expect(TokenType.LPAREN)
                    val items = ArrayList<Expression>()
                    if (!at(TokenType.RPAREN)) {
                        do items.add(expression()) while (at(TokenType.COMMA).also { if (it) next() })
                    }
                    expect(TokenType.RPAREN)
                    if (items.isEmpty()) error("IN needs at least one value", operator)
                    l = InPredicate(l, items, negated)
                }
                isWord(if (negated) 1 else 0, "BETWEEN") -> {
                    if (negated) next()
                    next()
                    val low = concatExpression()
                    expect(TokenType.AND)
                    val high = concatExpression()
                    val range = RangePredicate(l, low, high)
                    l = if (negated) NotPredicate(range) else range
                }
                isWord(if (negated) 1 else 0, "LIKE", "ILIKE") -> {
                    if (negated) next()
                    val ignoreCase = (next().value as String).equals("ILIKE", ignoreCase = true)
                    l = LikePredicate(l, concatExpression(), negated, ignoreCase)
                }
                isWord(0, "IS") -> {
                    next()
                    val not = at(TokenType.NOT).also { if (it) next() }
                    expect(TokenType.NULL)
                    l = IsNullPredicate(l, not)
                }
                else -> return l
            }
        }
    }

    /** Whether the token at [offset] from the current one is a field-like word among [words] (all upper or lower case). */
    private fun isWord(offset: Int, vararg words: String): Boolean {
        val t = tokens.getOrNull(index + offset) ?: return false
        if (t.type != TokenType.IDENTIFIER) return false
        val text = t.value as String
        if (text != text.uppercase() && text != text.lowercase()) return false
        return words.any { it.equals(text, ignoreCase = true) }
    }

    /** Texts joined by SQL's `||`, which only SqlTranslator writes ([ConcatExpression]). */
    private fun concatExpression(): Expression {
        var l = additiveExpression()
        while (at(TokenType.CONCAT)) {
            next()
            l = ConcatExpression(l, additiveExpression())
        }
        return l
    }

    private fun additiveExpression(): Expression {
        var l = multiplicativeExpression()
        while (at(TokenType.ADD, TokenType.SUB, TokenType.MOD)) {
            val op = when (next().type) {
                TokenType.ADD -> ArithmeticExpression.Operation.ADD
                TokenType.SUB -> ArithmeticExpression.Operation.SUB
                else -> ArithmeticExpression.Operation.MOD
            }
            l = ArithmeticExpression(op, l, multiplicativeExpression())
        }
        return l
    }

    private fun multiplicativeExpression(): Expression {
        var l = unaryExpression()
        while (at(TokenType.MUL, TokenType.DIV, TokenType.POW)) {
            val op = when (next().type) {
                TokenType.MUL -> ArithmeticExpression.Operation.MUL
                TokenType.DIV -> ArithmeticExpression.Operation.DIV
                else -> ArithmeticExpression.Operation.POW
            }
            l = ArithmeticExpression(op, l, unaryExpression())
        }
        return l
    }

    private fun unaryExpression(): Expression = when (current.type) {
        TokenType.ADD, TokenType.SUB -> {
            val negate = next().type == TokenType.SUB
            val e = deeper { unaryExpression() }
            when {
                !negate -> e
                e is NumericLiteral -> e.negate()
                else -> ArithmeticExpression(ArithmeticExpression.Operation.MUL, NumericLiteral(-1), e)
            }
        }
        TokenType.NOT -> {
            val t = next()
            when (val e = deeper { unaryExpression() }) {
                is NotPredicate -> e.predicate
                is Predicate -> NotPredicate(e)
                else -> error("Can't negate a non-predicate: $e", t)
            }
        }
        else -> primaryExpression()
    }

    private fun primaryExpression(): Expression {
        val t = current
        return when (t.type) {
            TokenType.INT -> NumericLiteral(next().value as Int)
            TokenType.LONG -> NumericLiteral(next().value as Long)
            TokenType.FLOAT -> NumericLiteral(next().value as Float)
            TokenType.DOUBLE -> NumericLiteral(next().value as Double)
            TokenType.STRING -> ObjectLiteral(next().value as String).also { it.position = t.position }
            TokenType.TRUE -> { next(); BooleanLiteral(true) }
            TokenType.FALSE -> { next(); BooleanLiteral(false) }
            TokenType.NULL -> { next(); ObjectLiteral(null) }
            TokenType.IF -> ifStatement()
            TokenType.QUOTED -> ColumnExpression(next().value as String)
            TokenType.IDENTIFIER -> if (isCase()) caseExpression() else identifier()
            TokenType.LPAREN -> {
                next()
                val e = expression()
                expect(TokenType.RPAREN)
                e
            }
            else -> error("Unexpected ${t.describe()}")
        }
    }

    private fun identifier(): Expression {
        val nameToken = next()
        val name = nameToken.value as String
        if (!at(TokenType.LPAREN)) return ColumnExpression(name)
        next()
        val f = try {
            FunctionTable.createFunction(name)
        } catch (e: IllegalArgumentException) {
            error("Unknown function '$name'", nameToken)
        }
        var count = 0
        if (!at(TokenType.RPAREN)) {
            do {
                val argToken = current
                val argument = expression()
                try {
                    f.addParameter(argument)
                } catch (e: IllegalStateException) {
                    error("Function ${f.name} takes at most ${f.parameterCount} parameter(s)", argToken)
                }
                count++
            } while (at(TokenType.COMMA).also { if (it) next() })
        }
        expect(TokenType.RPAREN)
        if (count < f.minimumParameterCount) {
            error("Function ${f.name} requires at least ${f.minimumParameterCount} parameter(s) but got $count", nameToken)
        }
        return f
    }

    /** Whether the current word starts a CASE: followed by WHEN, or by an operand and later a WHEN. */
    private fun isCase(): Boolean {
        if (!isWord(0, "CASE")) return false
        if (isWord(1, "WHEN")) return true
        val next = tokens.getOrNull(index + 1)?.type ?: return false
        if (next !in OPERAND_STARTS) return false
        return (index + 2 until tokens.size).any { isWord(it - index, "WHEN") }
    }

    private companion object {
        /** The levels of parentheses, functions, signs and NOTs: a few hundred overflow the stack of some threads. */
        const val MAXIMUM_DEPTH = 200

        val OPERAND_STARTS = setOf(
            TokenType.IDENTIFIER, TokenType.QUOTED, TokenType.INT, TokenType.LONG, TokenType.DOUBLE, TokenType.FLOAT,
            TokenType.STRING, TokenType.LPAREN, TokenType.TRUE, TokenType.FALSE,
        )
    }

    /**
     * `CASE WHEN test THEN value … [ELSE value] END`, or `CASE operand WHEN value THEN value … END` (the operand compared
     * with each value): nested IFs, the missing ELSE a null.
     */
    private fun caseExpression(): Expression {
        val caseToken = next()
        val operand = if (isWord(0, "WHEN")) null else expression()
        val tests = ArrayList<Predicate>()
        val values = ArrayList<Expression>()
        while (isWord(0, "WHEN")) {
            val whenToken = next()
            val test = expression()
            tests.add(
                if (operand != null) ComparisonPredicate(ComparisonPredicate.Operation.EQ, operand, test)
                else test as? Predicate ?: error("WHEN of a CASE must be a predicate, found $test", whenToken)
            )
            expect(TokenType.THEN)
            values.add(expression())
        }
        if (tests.isEmpty()) error("CASE needs at least one WHEN", caseToken)
        var result: Expression = if (at(TokenType.ELSE)) {
            next()
            expression()
        } else TypedNull(values.first())
        if (!isWord(0, "END")) error("Expected END but found ${current.describe()}")
        next()
        for (i in tests.indices.reversed()) result = IfExpression(tests[i], values[i], result)
        return result
    }

    private fun ifStatement(): Expression {
        val tests = ArrayList<Predicate>()
        val values = ArrayList<Expression>()
        // IF … ELSE IF … ELSE …, a list rather than a nesting, one after the other
        do {
            val ifToken = expect(TokenType.IF)
            val test = expression()
            expect(TokenType.THEN)
            values.add(expression())
            expect(TokenType.ELSE)
            tests.add(test as? Predicate ?: error("IF-statement test must be a predicate, found $test", ifToken))
        } while (at(TokenType.IF))
        var result = expression()
        for (i in tests.indices.reversed()) result = IfExpression(tests[i], values[i], result)
        return result
    }
}
