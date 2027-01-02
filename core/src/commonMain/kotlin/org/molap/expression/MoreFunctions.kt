/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import org.molap.expression.ExpressionFunction.Companion.VARARGS
import kotlin.reflect.KClass
import kotlin.time.Instant

/**
 * A function producing values of a type that depends on its parameters ([type]).
 *
 * @author Luc Girardin
 */
open class ObjectFunction(
    name: String,
    parameterCount: Int,
    minimumParameterCount: Int = if (parameterCount == VARARGS) 0 else parameterCount,
    private val type: ObjectFunction.(Schema) -> KClass<*>,
    private val evaluate: ObjectFunction.(Tuple) -> Any?,
) : FunctionExpression(name, parameterCount, minimumParameterCount) {
    override fun getType(schema: Schema): KClass<*> = type(schema)
    override fun get(tuple: Tuple): Any? = evaluate(tuple)
    override fun getDouble(tuple: Tuple): Double = (get(tuple) as Number).toDouble()
    override fun getInt(tuple: Tuple): Int = (get(tuple) as Number).toInt()
    override fun getLong(tuple: Tuple): Long = (get(tuple) as Number).toLong()
    override fun getFloat(tuple: Tuple): Float = (get(tuple) as Number).toFloat()
    override fun getBoolean(tuple: Tuple): Boolean = get(tuple) as Boolean
}

/**
 * The functions added for the API of the other languages: text (TRIM, CONTAINS, STARTS_WITH, ENDS_WITH, REGEXP_MATCHES,
 * REGEXP_REPLACE, REGEXP_EXTRACT, SPLIT_PART), nulls (COALESCE, NULLIF, GREATEST, LEAST), dates
 * and times (YEAR, MONTH, DAY, HOUR, MINUTE, SECOND, QUARTER, WEEKDAY, DAYOFYEAR, WEEK, DATE_TRUNC, TO_DATE,
 * TO_DATETIME, DATE_DIFF) and numbers (CLIP, LN, TRUNC, IS_NAN, TO_NUMBER). The dates and times are LocalDate, LocalDateTime,
 * Instant (read in UTC) or ISO text.
 */
internal fun FunctionTable.registerMoreFunctions() {
    // text
    addFunction("TRIM") { StringFunction("TRIM", 1) { string(0, it).trim() } }
    addFunction("LTRIM") { StringFunction("LTRIM", 1) { string(0, it).trimStart() } }
    addFunction("RTRIM") { StringFunction("RTRIM", 1) { string(0, it).trimEnd() } }
    addFunction("CONTAINS") { BooleanFunction("CONTAINS", 2) { string(0, it).contains(string(1, it)) } }
    addFunction("STARTS_WITH") { BooleanFunction("STARTS_WITH", 2) { string(0, it).startsWith(string(1, it)) } }
    addFunction("ENDS_WITH") { BooleanFunction("ENDS_WITH", 2) { string(0, it).endsWith(string(1, it)) } }
    addFunction("REGEXP_MATCHES") { BooleanFunction("REGEXP_MATCHES", 2) { regex(this, it).containsMatchIn(string(0, it)) } }
    addFunction("REGEXP_REPLACE") { StringFunction("REGEXP_REPLACE", 3) { string(0, it).replace(regex(this, it), string(2, it)) } }
    addFunction("REGEXP_EXTRACT") {
        ObjectFunction("REGEXP_EXTRACT", 3, 2, { String::class }) { t ->
            val match = regex(this, t).find(string(0, t))
            val group = if (paramCount > 2) param(2).getInt(t) else 0
            match?.groups?.get(group)?.value
        }
    }
    addFunction("SPLIT_PART") {
        ObjectFunction("SPLIT_PART", 3, 3, { String::class }) { t ->
            // 1-based, as in SQL; negative from the end
            val parts = string(0, t).split(string(1, t))
            val n = param(2).getInt(t)
            parts.getOrNull(if (n > 0) n - 1 else parts.size + n)
        }
    }

    // nulls
    addFunction("COALESCE") {
        // the type on the schema last asked (an immutable pair: no lock needed)
        var typed: Pair<Schema, KClass<*>>? = null
        ObjectFunction("COALESCE", VARARGS, 1, { s -> TypeLib.typeOfValues(parameters, s) }) { t ->
            val value = parameters.firstNotNullOfOrNull { p -> valueOrNull(p, t) }
            if (value == null) null else {
                val type = typed?.takeIf { it.first === t.schema }?.second ?: getType(t.schema).also { typed = t.schema to it }
                picked(value, type)
            }
        }
    }
    extreme("GREATEST", 1)
    extreme("LEAST", -1)
    addFunction("NULLIF") {
        ObjectFunction("NULLIF", 2, 2, { s -> param(0).getType(s) }) { t ->
            val a = param(0).get(t)
            val isEqual = a != null && try {
                TypeLib.areEqual(param(0), a, param(1), param(1).get(t), t.schema)
            } catch (x: Throwable) {
                false
            }
            if (isEqual) null else a
        }
    }

    // dates and times
    fun part(name: String, f: (LocalDateTime) -> Int) = addFunction(name) {
        IntFunction(name, 1) { t -> f(dateTime(param(0).get(t) ?: throw NullPointerException("NULL argument to $name"))) }
    }
    part("YEAR") { it.year }
    part("MONTH") { it.month.number }
    part("DAY") { it.day }
    part("HOUR") { it.hour }
    part("MINUTE") { it.minute }
    part("SECOND") { it.second }
    part("QUARTER") { (it.month.number - 1) / 3 + 1 }
    part("WEEKDAY") { it.dayOfWeek.isoDayNumber }
    part("DAYOFYEAR") { it.dayOfYear }
    part("WEEK") { isoWeek(it.date) }
    addFunction("DATE_TRUNC") {
        ObjectFunction("DATE_TRUNC", 2, 2, { s -> param(1).getType(s) }) { t ->
            val value = param(1).get(t) ?: return@ObjectFunction null
            truncate(string(0, t).lowercase(), value)
        }
    }
    addFunction("TO_DATE") { ObjectFunction("TO_DATE", 1, 1, { LocalDate::class }) { t -> param(0).get(t)?.let { dateTime(it).date } } }
    addFunction("TO_DATETIME") { ObjectFunction("TO_DATETIME", 1, 1, { LocalDateTime::class }) { t -> param(0).get(t)?.let { dateTime(it) } } }
    addFunction("DATE_DIFF") {
        // the number of whole units ('day', 'week', 'month', 'year', 'hour', 'minute', 'second') from the second to the third
        ObjectFunction("DATE_DIFF", 3, 3, { Long::class }) { t ->
            val from = param(1).get(t) ?: return@ObjectFunction null
            val to = param(2).get(t) ?: return@ObjectFunction null
            difference(string(0, t).lowercase(), dateTime(from), dateTime(to))
        }
    }

    // numbers
    addFunction("CLIP") {
        DoubleFunction("CLIP", 3) { t -> param(0).getDouble(t).coerceIn(param(1).getDouble(t), param(2).getDouble(t)) }
    }
    addFunction("LN") { DoubleFunction("LN", 1) { kotlin.math.ln(param(0).getDouble(it)) } }
    addFunction("TRUNC") { DoubleFunction("TRUNC", 1) { kotlin.math.truncate(param(0).getDouble(it)) } }
    addFunction(TO_NUMBER) {
        ObjectFunction(TO_NUMBER, 1, 1, { s ->
            val type = param(0).getType(s)
            require(TypeLib.isNumericType(type) || type in NUMBER_SOURCES) { "TO_NUMBER takes numbers, texts and booleans, found ${type.simpleName}" }
            Double::class
        }) { t -> param(0).get(t)?.let { number(it) } }
    }
    addFunction("IS_NAN") { BooleanFunction("IS_NAN", 1) { isNaN(it) } }
}

internal const val TO_NUMBER = "TO_NUMBER"

/** The classes besides those of numbers of which TO_NUMBER takes a column: texts, booleans, and what may hold some. */
private val NUMBER_SOURCES: Set<KClass<*>> = setOf(String::class, Boolean::class, Number::class, Any::class, Comparable::class, Nothing::class)

/** The [value] picked among some whose type is [type]: null if they are numbers and it is none, a text of a column of no type. */
private fun picked(value: Any, type: KClass<*>): Any? = if (value is Number) widened(value, type) else if (TypeLib.isNumericType(type)) null else value

/** The number [value] as one of the [type] that several numbers share, if that holds more (1 as 1.0, never 1.5 as 1). */
internal fun widened(value: Number, type: KClass<*>): Number = when (type) {
    Double::class -> value.toDouble()
    Float::class -> if (isWhole(value)) value.toFloat() else value
    // in JavaScript 1.5 is an Int too
    Long::class -> if (isWhole(value) && value.toLong().toDouble() == value.toDouble()) value.toLong() else value
    Int::class -> if (value is Double) value else if (value is Short || value is Byte) value.toInt() else value
    else -> value
}

/** Whether the [value] is of a class of whole numbers. */
internal fun isWhole(value: Any?): Boolean = value is Int || value is Long || value is Short || value is Byte

/** The [value] as a Double: a number, a boolean (1 or 0) or a text; null of one that is no number. Zero has no sign, or it would not equal 0. */
private fun number(value: Any): Double? = when (value) {
    is Number -> value.toDouble() + 0.0
    is Boolean -> if (value) 1.0 else 0.0
    is String -> value.trim().let { text ->
        // what toDoubleOrNull takes besides (1.5f, 0x1p3) differs by platform
        if (text.all { it in '0'..'9' || it in "+-.eE" }) text.toDoubleOrNull()?.plus(0.0) else when (text.lowercase().removePrefix("+")) {
            "nan" -> Double.NaN
            "inf", "infinity" -> Double.POSITIVE_INFINITY
            "-inf", "-infinity" -> Double.NEGATIVE_INFINITY
            else -> null
        }
    }
    else -> null
}

private fun regex(f: FunctionExpression, t: Tuple): Regex = Regex(f.string(1, t))

internal fun valueOrNull(e: Expression, t: Tuple): Any? = try {
    e.get(t)
} catch (x: Throwable) {
    null
}

/**
 * The function [name] of the greatest ([sign] 1) or least (-1) of its arguments that are not null: numbers, texts, dates and others that
 * compare. Dates, times and texts of several classes as those of one ([timeOfAll]), the texts that are none left out.
 */
private fun FunctionTable.extreme(name: String, sign: Int) = addFunction(name) {
    // the type on the schema last asked, and the class of times the arguments are compared as
    var typed: Triple<Schema, KClass<*>, KClass<*>?>? = null
    fun ObjectFunction.typeOn(schema: Schema): Triple<Schema, KClass<*>, KClass<*>?> {
        val types = parameters.map { typesOf(it, schema) }
        val time = timeOfAll(parameters, types)
        return Triple(schema, time ?: TypeLib.typeOfValues(types.map { it.type }), time)
    }
    ObjectFunction(name, VARARGS, 1, { s -> typeOn(s).second }) { t ->
        val (_, type, time) = typed?.takeIf { it.first === t.schema } ?: typeOn(t.schema).also { typed = it }
        var best: Any? = null
        for (p in parameters) {
            val value = valueOrNull(p, t).let { if (time == null) it else asTime(it, time) } ?: continue
            // in columns of no one type too, the times by their instants
            if (best == null || (compareInstants(value, best) ?: DefaultLiteralComparator.compare(value, best)) * sign > 0) best = value
        }
        best?.let { picked(it, type) }
    }
}

/** Where the time of the day starts in the [text] of a date and time, at the T or the blank; -1 if it has none. */
internal fun timeStart(text: String): Int = text.indexOfAny(charArrayOf('T', 't', ' '))

/** The [text] as an instant if it has an offset, as 2027-01-01T05:00:00Z or 2027-01-01 05:00+01:00, null if not. */
internal fun zonedInstant(text: String): Instant? {
    val time = timeStart(text)
    val offset = if (time < 0) -1 else text.indexOfAny(charArrayOf('Z', 'z', '+', '-'), time + 1)
    if (offset < 0) return null
    // without seconds
    return Instant.parse(text.substring(0, time) + "T" + text.substring(time + 1, offset) + (if (offset - time == 6) ":00" else "") + text.substring(offset))
}

/** A date or time (LocalDate, LocalDateTime, Instant in UTC, or ISO text) as a LocalDateTime. */
internal fun dateTime(value: Any): LocalDateTime = when (value) {
    is LocalDateTime -> value
    is LocalDate -> LocalDateTime(value, LocalTime(0, 0))
    is Instant -> value.toLocalDateTime(TimeZone.UTC)
    is String -> when {
        timeStart(value) < 0 -> LocalDateTime(LocalDate.parse(value), LocalTime(0, 0))
        else -> zonedInstant(value)?.toLocalDateTime(TimeZone.UTC) ?: LocalDateTime.parse(value.replace(' ', 'T'))
    }
    else -> throw IllegalArgumentException("Not a date or time: $value")
}

private fun isoWeek(date: LocalDate): Int {
    // the week of the Thursday of the date's week, counted from the year's first Thursday
    val thursday = date.plus(DayOfWeek.THURSDAY.isoDayNumber - date.dayOfWeek.isoDayNumber, DateTimeUnit.DAY)
    return (thursday.dayOfYear - 1) / 7 + 1
}

private fun truncate(unit: String, value: Any): Any {
    val t = dateTime(value)
    val truncated = when (unit) {
        "year" -> LocalDateTime(t.year, 1, 1, 0, 0)
        "quarter" -> LocalDateTime(t.year, (t.month.number - 1) / 3 * 3 + 1, 1, 0, 0)
        "month" -> LocalDateTime(t.year, t.month.number, 1, 0, 0)
        "week" -> LocalDateTime(t.date.minus(t.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY), LocalTime(0, 0))
        "day" -> LocalDateTime(t.date, LocalTime(0, 0))
        "hour" -> LocalDateTime(t.date, LocalTime(t.hour, 0))
        "minute" -> LocalDateTime(t.date, LocalTime(t.hour, t.minute))
        "second" -> LocalDateTime(t.date, LocalTime(t.hour, t.minute, t.second))
        else -> throw IllegalArgumentException("Unknown unit of DATE_TRUNC: $unit (year, quarter, month, week, day, hour, minute, second)")
    }
    return when (value) {
        is LocalDate -> truncated.date
        is Instant -> truncated.toInstant(TimeZone.UTC)
        is String -> if (value.length <= 10) truncated.date.toString() else truncated.toString()
        else -> truncated
    }
}

private fun difference(unit: String, from: LocalDateTime, to: LocalDateTime): Long {
    val a = from.toInstant(TimeZone.UTC)
    val b = to.toInstant(TimeZone.UTC)
    return when (unit) {
        "day" -> from.date.daysUntil(to.date).toLong()
        "week" -> from.date.daysUntil(to.date).toLong() / 7
        "month" -> ((to.year - from.year) * 12 + to.month.number - from.month.number).toLong()
        "year" -> (to.year - from.year).toLong()
        "hour" -> (b - a).inWholeHours
        "minute" -> (b - a).inWholeMinutes
        "second" -> (b - a).inWholeSeconds
        else -> throw IllegalArgumentException("Unknown unit of DATE_DIFF: $unit (day, week, month, year, hour, minute, second)")
    }
}
