/*
 * Copyright (c) 2027 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import kotlinx.datetime.DateTimeArithmeticException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.molap.dataframe.TemporalColumns
import org.molap.subset.RangeOrder
import kotlin.math.sign
import kotlin.reflect.KClass
import kotlin.time.Instant

/** The classes of dates and times, from the one that holds the least to the one that holds the most. */
internal val TIME_CLASSES: List<KClass<*>> = listOf(LocalDate::class, LocalDateTime::class, Instant::class)

/** The function that SqlTranslator writes around an operand to compare it as a value of the class [type], one of [TIME_CLASSES]. */
internal fun timeFunction(type: KClass<*>): String = LOGIC + when (type) {
    LocalDate::class -> "DATE"
    LocalDateTime::class -> "DATETIME"
    else -> "INSTANT"
}

/**
 * The functions of [timeFunction]: a date, a time or a text as a value of one class, those without a zone read in UTC ([TemporalColumns]);
 * null for a text that is none. In a column of no one type only the dates and times are, its other values stay as they are.
 */
internal fun FunctionTable.registerTimeFunctions() {
    for (type in TIME_CLASSES) addFunction(timeFunction(type)) {
        // a literal is read once, not for each row
        var literal: Any? = null
        ObjectFunction(timeFunction(type), 1, 1, { s -> param(0).getType(s).let { if (RangeOrder.isOpen(it)) it else type } }) { t ->
            val e = param(0)
            if (isTimeLiteral(e)) literal ?: asTime(e.get(t), type).also { literal = it }
            else e.get(t).let { value -> if (value is String && RangeOrder.isOpen(e.getType(t.schema))) value else asTime(value, type) }
        }
    }
}

/** Whether [e] is a literal, also as a date or time by one of these functions. */
private fun isTimeLiteral(e: Expression): Boolean = e is ObjectLiteral || (e is FunctionExpression && TIME_CLASSES.any { e.name == timeFunction(it) } && isTimeLiteral(e.param(0)))

/** The date, time or text [value] as one of the class [type], null if it is a text that is none; any other value as it is. */
internal fun asTime(value: Any?, type: KClass<*>): Any? {
    if (value != null && value::class == type) return value
    if (value is String && type == Instant::class) return instantOrNull(value)
    val time = when (value) {
        is Instant, is LocalDateTime, is LocalDate -> dateTime(value)
        is String -> timeOrNull(value) ?: return null
        else -> return value
    }
    return when (type) {
        LocalDate::class -> time.date
        LocalDateTime::class -> time
        else -> TemporalColumns.toInstant(time)
    }
}

/** The [text] as a date and time; null if it is none. */
internal fun timeOrNull(text: String): LocalDateTime? = try {
    dateTime(text)
} catch (e: IllegalArgumentException) {
    null
} catch (e: DateTimeArithmeticException) {
    null
}

/**
 * The class that values of the [classes] are to be compared as if there are dates or times among them and not all are of one class: the
 * instant if there is one, the times without a zone being in UTC; else the date and time, or the date if there is nothing but dates
 * ([hasTimes]: among the texts are times of a day, or may be). Null if there is nothing to convert. Numbers and other values do not count.
 */
internal fun commonTime(classes: Collection<KClass<*>>, hasTimes: Boolean): KClass<*>? {
    val times = TIME_CLASSES.filter { it in classes }
    val isMixed = times.size > 1 || classes.any { it == String::class || RangeOrder.isOpen(it) }
    return when {
        times.isEmpty() || !isMixed -> null
        Instant::class in times -> Instant::class
        LocalDateTime::class in times || hasTimes || classes.any { RangeOrder.isOpen(it) } -> LocalDateTime::class
        else -> LocalDate::class
    }
}

/** The [type] of the values of an expression, null if it is NULL, and their [classes]: more than one only if of dates and times. */
internal class ValueTypes(val type: KClass<*>?, classes: Set<KClass<*>>) {
    val classes: Set<KClass<*>> = if (classes.isNotEmpty() && classes.all { it in TIME_CLASSES }) classes else setOfNotNull(type)

    val isOfTimes: Boolean get() = classes.isNotEmpty() && classes.all { it in TIME_CLASSES }
}

/**
 * The types of the values of the [expression], those of the branches of a CASE and the arguments of COALESCE, as of COALESCE(at, day).
 * The type of each is asked once: that of a calculated column asks those of others, which would multiply.
 */
internal fun typesOf(expression: Expression, schema: Schema): ValueTypes {
    val name = (expression as? FunctionExpression)?.name
    val values = when {
        expression is IfExpression -> listOf(typesOf(expression.thenExpression, schema), typesOf(expression.elseExpression, schema))
        name == "COALESCE" -> expression.parameters.map { typesOf(it, schema) }
        // of a class of its argument
        name == "NULLIF" && expression.paramCount == 2 -> return typesOf(expression.param(0), schema).orAny()
        name == "DATE_TRUNC" && expression.paramCount == 2 -> return typesOf(expression.param(1), schema).orAny()
        else -> return ValueTypes(TypeLib.valueType(expression, schema), emptySet())
    }
    val types = values.map { it.type }
    return ValueTypes(if (name == null) TypeLib.sharedType(types) else TypeLib.typeOfValues(types), values.flatMapTo(HashSet()) { it.classes })
}

private fun ValueTypes.orAny() = if (type != null) this else ValueTypes(Any::class, emptySet())

internal fun classesOf(expression: Expression, schema: Schema): Set<KClass<*>> = typesOf(expression, schema).classes

/** Whether all values of the [expression] are dates or times. */
private fun isOfTimes(expression: Expression, schema: Schema): Boolean = typesOf(expression, schema).isOfTimes

/**
 * The order of the value [a] of [left] and [b] of [right] if they are dates or times of two classes, or one and a text: that of their
 * instants, those without a zone in UTC ([TemporalColumns]). Null if they are not, or if an operand may have texts and times, in which a
 * text is one; fails if the text is no date or time.
 */
internal fun compareTimes(left: Expression, a: Any, right: Expression, b: Any, schema: Schema): Int? {
    if (a::class == b::class) return null
    val x = TemporalColumns.toInstant(a)
    val y = TemporalColumns.toInstant(b)
    return when {
        x != null && y != null -> x.compareTo(y).sign
        x != null && b is String && right.getType(schema) == String::class && isOfTimes(left, schema) -> x.compareTo(instantOf(right, b)).sign
        y != null && a is String && left.getType(schema) == String::class && isOfTimes(right, schema) -> instantOf(left, a).compareTo(y).sign
        else -> null
    }
}

/** The [text] that the [expression] gave as an instant; that of a literal is read once, not for each row. */
private fun instantOf(expression: Expression, text: String): Instant =
    (if (expression is ObjectLiteral) expression.instant else instantOrNull(text)) ?: throw IllegalArgumentException("'$text' is not a date or time")

/** The [text] as an instant, without a zone in UTC; null if it is no date or time. */
internal fun instantOrNull(text: String): Instant? = try {
    // not by way of a date and time, which does not go as far
    zonedInstant(text) ?: TemporalColumns.toInstant(dateTime(text))
} catch (e: IllegalArgumentException) {
    null
} catch (e: DateTimeArithmeticException) {
    null
}

/** The order of the instants of [a] and [b] if they are dates or times of two classes, null if not. */
internal fun compareInstants(a: Any, b: Any): Int? {
    if (a::class == b::class) return null
    val x = TemporalColumns.toInstant(a) ?: return null
    return TemporalColumns.toInstant(b)?.let { x.compareTo(it).sign }
}

/**
 * The class that the [values] of GREATEST or LEAST, of the [types], are compared as if they are dates, times and texts of several classes;
 * null if not.
 */
internal fun timeOfAll(values: List<Expression>, types: List<ValueTypes>): KClass<*>? {
    val classes = types.flatMapTo(HashSet()) { it.classes }
    if (classes.any { it !in TIME_CLASSES && it != String::class }) return null
    return commonTime(classes, hasTimes = values.indices.any { types[it].type == String::class && hasTimeOfDay((values[it] as? ObjectLiteral)?.value as? String) })
}

/** Whether the [text] has a time of the day, or may have one if it is not known. */
internal fun hasTimeOfDay(text: String?): Boolean = text == null || timeStart(text) >= 0

/**
 * Fails if a text of the [expression], parsed from the [source], is compared with dates or times and is none: no row would ever be right.
 */
internal fun checkTimes(expression: Expression, source: String, schema: Schema) {
    // each column asked once
    val known = object : Schema {
        private val types = HashMap<String, KClass<*>>()
        override fun getColumnType(field: String): KClass<*> = types[field] ?: schema.getColumnType(field).also { types[field] = it }
    }
    fun check(literal: Expression, isCompared: () -> Boolean) {
        if (literal !is ObjectLiteral || literal.value !is String || literal.instant != null) return
        // the type of an expression that is wrong in another way: its rows are null
        val isWrong = try { isCompared() } catch (t: Throwable) { false }
        if (isWrong) throw ParseException("'${literal.value}' is not a date or time", source, literal.position)
    }
    fun check(a: Expression, b: Expression) {
        check(a) { isOfTimes(b, known) }
        check(b) { isOfTimes(a, known) }
    }
    expression.visit(object : ExpressionVisitor {
        override fun visitExpression(expression: Expression) = when {
            expression is ComparisonPredicate && expression.comparator === DefaultLiteralComparator -> check(expression.left, expression.right)
            expression is RangePredicate && expression.comparator === DefaultLiteralComparator -> {
                check(expression.middle, expression.left)
                check(expression.middle, expression.right)
            }
            expression is InPredicate -> expression.items.forEach { check(expression.value, it) }
            expression is FunctionExpression && expression.name == "NULLIF" -> check(expression.param(0), expression.param(1))
            expression is FunctionExpression && (expression.name == "GREATEST" || expression.name == "LEAST") ->
                expression.parameters.forEach { check(it) { timeOfAll(expression.parameters, expression.parameters.map { p -> typesOf(p, known) }) != null } }
            else -> {}
        }
    })
}
