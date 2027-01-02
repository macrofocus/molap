/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.api

import org.molap.io.ByteArraySink
import org.molap.csv.readCsv
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataFrame
import org.molap.dataframe.GroupAggregations
import org.molap.dataframe.JoinType
import org.molap.dataframe.add
import org.molap.dataframe.columnSlice
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.columnTypeName
import org.molap.dataframe.concat
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.describe
import org.molap.dataframe.distinct
import org.molap.dataframe.dropNulls
import org.molap.dataframe.excludeJoin
import org.molap.dataframe.fillNulls
import org.molap.dataframe.filter
import org.molap.dataframe.filterJoin
import org.molap.dataframe.gather
import org.molap.dataframe.pivot
import org.molap.dataframe.groupBy
import org.molap.dataframe.join
import org.molap.dataframe.readValues
import org.molap.dataframe.remove
import org.molap.dataframe.rename
import org.molap.dataframe.select
import org.molap.dataframe.sortBy
import org.molap.dataframe.take
import org.molap.dataframe.takeLast
import org.molap.dataframe.drop
import org.molap.dataframe.toColumnStore
import org.molap.dataframe.toText
import org.molap.dataframe.valueCounts
import org.molap.sql.sql
import org.molap.json.readJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.reflect.KClass
import kotlin.time.Instant
import org.molap.json.toJson
import org.molap.csv.toCsv
import org.molap.parquet.writeParquet

/**
 * A data frame with columns named by strings and rows by their position: the API of MOLAP for the languages outside
 * Kotlin (JavaScript and TypeScript, and the C library under Python, R, C#, Dart, Elixir, Rust and Swift), in the
 * shape of their data frame libraries. Every operation returns a new frame, a view of this one where MOLAP has one
 * (filters, sorts, computed columns are not copied). Expressions are in MOLAP's language (`price > 100 AND city =
 * 'Zurich'`, `IF quantity > 10 THEN 'bulk' ELSE 'retail'`).
 *
 * @author Luc Girardin
 */
class Frame internal constructor(frame: DataFrame<*, String, *>) {
    /** The data frame that the frame is made of. */
    @Suppress("UNCHECKED_CAST")
    val dataFrame: DataFrame<Any?, String, Any?> = frame as DataFrame<Any?, String, Any?>

    /** The number of rows. */
    val rowCount: Int get() = dataFrame.rowCount
    /** The number of columns. */
    val columnCount: Int get() = dataFrame.columnCount

    /** The names of the columns, in order. */
    fun columnNames(): Array<String> = dataFrame.columns().toList().toTypedArray()

    /** The type of the [column]: `f64`, `i32`, `i64`, `bool`, `str`, `date`, `datetime`, `instant`, `object`… */
    fun columnType(column: String): String = columnTypeName(dataFrame.getColumnClass(check(column)))

    /** Whether the frame has the [column]. */
    fun hasColumn(column: String): Boolean = dataFrame.columns().any { it == column }

    // ---- values ----------------------------------------------------------------------------------------------------

    /** The value at the [row] (its position) of the [column], null if missing. */
    fun value(row: Int, column: String): Any? = dataFrame.getValueAt(dataFrame.getRowKey(row), check(column))

    /** The values of the [column] as doubles, NaN where null or not a number. */
    fun doubles(column: String): DoubleArray {
        val slice = dataFrame.columnSlice(check(column))
        val out = DoubleArray(rowCount)
        if (slice != null && slice.readDoubles(out)) return out
        val values = dataFrame.readValues(column)
        for (i in out.indices) out[i] = (values[i] as? Number)?.toDouble() ?: Double.NaN
        return out
    }

    /** The values of the [column] as integers (32 bits), 0 where null. */
    fun ints(column: String): IntArray {
        val values = dataFrame.readValues(check(column))
        return IntArray(rowCount) { (values[it] as? Number)?.toInt() ?: 0 }
    }

    /** The values of the [column] as integers (64 bits), 0 where null. */
    fun longs(column: String): LongArray {
        val values = dataFrame.readValues(check(column))
        return LongArray(rowCount) { (values[it] as? Number)?.toLong() ?: 0L }
    }

    /** The values of a column of dates as days since 1970-01-01, 0 where null. */
    fun epochDays(column: String): IntArray {
        val values = dataFrame.readValues(check(column))
        return IntArray(rowCount) { i ->
            when (val v = values[i]) {
                null -> 0
                is LocalDate -> v.toEpochDays().toInt()
                else -> throw IllegalArgumentException("Column '$column' holds ${columnType(column)}, not dates")
            }
        }
    }

    /**
     * The values of a column of date-times, instants or dates as microseconds since 1970-01-01T00:00 (a date-time and a
     * date read in UTC), 0 where null.
     */
    fun epochMicros(column: String): LongArray {
        val values = dataFrame.readValues(check(column))
        return LongArray(rowCount) { i ->
            val instant = when (val v = values[i]) {
                null -> return@LongArray 0L
                is Instant -> v
                is LocalDateTime -> v.toInstant(TimeZone.UTC)
                is LocalDate -> v.atStartOfDayIn(TimeZone.UTC)
                else -> throw IllegalArgumentException("Column '$column' holds ${columnType(column)}, not date-times")
            }
            val seconds = instant.epochSeconds
            require(seconds in -MICROS_SECONDS until MICROS_SECONDS) { "Column '$column': ${values[i]} is too far from 1970 for microseconds of 64 bits" }
            seconds * 1_000_000 + instant.nanosecondsOfSecond / 1_000
        }
    }

    /** The values of the [column] as booleans, false where null. */
    fun booleans(column: String): BooleanArray {
        val values = dataFrame.readValues(check(column))
        return BooleanArray(rowCount) { values[it] == true }
    }

    // for the C library, whose callers see no other trace of a value of another type than the number made of it

    /** As [doubles], an error for a value that is not a number. */
    internal fun exactDoubles(column: String): DoubleArray {
        if (dataFrame.getColumnClass(check(column)) in numberClasses) return doubles(column)
        val values = dataFrame.readValues(column)
        return DoubleArray(rowCount) { i ->
            when (val v = values[i]) {
                null -> Double.NaN
                is Number -> v.toDouble()
                else -> notA(column, v, "a number")
            }
        }
    }

    /** As [ints], an error for a value that is not a whole number of 32 bits. */
    internal fun exactInts(column: String): IntArray {
        val values = dataFrame.readValues(check(column))
        return IntArray(rowCount) { i ->
            when (val v = values[i]) {
                null -> 0
                is Int -> v
                else -> whole(v)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: notA(column, v, "a whole number of 32 bits")
            }
        }
    }

    /** As [longs], an error for a value that is not a whole number of 64 bits. */
    internal fun exactLongs(column: String): LongArray {
        val values = dataFrame.readValues(check(column))
        return LongArray(rowCount) { i ->
            when (val v = values[i]) {
                null -> 0L
                is Long -> v
                is Int -> v.toLong()
                else -> whole(v) ?: notA(column, v, "a whole number of 64 bits")
            }
        }
    }

    /** As [booleans], an error for a value that is not a boolean. */
    internal fun exactBooleans(column: String): BooleanArray {
        val values = dataFrame.readValues(check(column))
        return BooleanArray(rowCount) { i ->
            when (val v = values[i]) {
                null -> false
                is Boolean -> v
                else -> notA(column, v, "a boolean")
            }
        }
    }

    private fun notA(column: String, value: Any, wanted: String): Nothing =
        throw IllegalArgumentException("Column '$column' holds ${columnType(column)}: ${textOf(value)} is not $wanted")

    /** The [value] as text, bytes in hexadecimal as [toCsv] and [toJson] write them. */
    private fun textOf(value: Any): String = if (value is ByteArray) value.toHexString() else value.toString()

    /** The values of the [column] as text, null where null. */
    fun strings(column: String): Array<String?> {
        val values = dataFrame.readValues(check(column))
        return Array(rowCount) { values[it]?.let { v -> textOf(v) } }
    }

    /** Where the values of the [column] are null. */
    fun nulls(column: String): BooleanArray {
        val values = dataFrame.readValues(check(column))
        return BooleanArray(rowCount) { values[it] == null }
    }

    /** The values of the [column], boxed. */
    fun values(column: String): Array<Any?> = dataFrame.readValues(check(column))

    // ---- rows ------------------------------------------------------------------------------------------------------

    /** The first [n] rows. */
    fun head(n: Int = 5): Frame = Frame(dataFrame.take(notNegative(n)))
    /** The last [n] rows. */
    fun tail(n: Int = 5): Frame = Frame(dataFrame.takeLast(notNegative(n)))
    /** The rows from [offset], from 0, [length] of them. */
    fun slice(offset: Int, length: Int): Frame = Frame(dataFrame.drop(notNegative(offset)).take(notNegative(length)))

    private fun notNegative(n: Int): Int = n.also { require(it >= 0) { "A negative number of rows: $it" } }

    /** The rows for which the [expression] is true (`price > 100 AND city = 'Zurich'`). */
    fun filter(expression: String): Frame = Frame(dataFrame.filter(expression))

    /**
     * The result of the SQL [query] over this frame, the table [tableName] (`self` by default): `frame.sql("SELECT city,
     * SUM(price) FROM self GROUP BY city")`. Several frames: [SqlContext].
     */
    fun sql(query: String, tableName: String = "self"): Frame = Frame(dataFrame.sql(query, tableName))

    /** The rows sorted by the [columns], each in descending order where [descending] says so (ascending if null). */
    fun sort(columns: Array<String>, descending: BooleanArray? = null): Frame {
        columns.forEach { check(it) }
        require(descending == null || descending.size == columns.size) { "descending must have one value per column" }
        if (columns.isEmpty()) return this
        return Frame(dataFrame.sortBy {
            columns.indices.map { i -> if (descending?.get(i) == true) columns[i].desc() else columns[i].asc() }.reduce { a, b -> a and b }
        })
    }

    /** The rows with distinct values of the [columns] (of all if none), the first of each. */
    fun distinct(vararg columns: String): Frame {
        columns.forEach { check(it) }
        return Frame(dataFrame.distinct(*columns))
    }

    /** The rows with no null in the [columns] (in any if none). */
    fun dropNulls(vararg columns: String): Frame {
        columns.forEach { check(it) }
        return Frame(dataFrame.dropNulls(*columns))
    }

    /**
     * The nulls of the [column] replaced by the [value]; a number of the class of the column (2 in a column of i32,
     * 2.0 in one of f64), and only a whole number in a column of integers. A column without any value takes the class of
     * a [value] of another kind.
     */
    fun fillNull(column: String, value: Any?): Frame {
        val type = dataFrame.getColumnClass(check(column))
        val filled = when {
            value == null || type == Any::class -> value
            value is Number && type in numberClasses -> numberOf(value, type, column)
            type.isInstance(value) -> value
            // a list of nulls has the class that its language gives it, not one that its user chose
            dataFrame.readValues(column).all { it == null } -> {
                val names = columnNames()
                val others = dataFrame.remove(column)
                return Frame(others.add(column, value::class) { _ -> value }.select(*names))
            }
            // a boolean in a column of numbers, a number in one of text...: a value of another kind refused
            else -> throw IllegalArgumentException("Column '$column' holds ${columnTypeName(type)}: cannot fill it with ${value::class.simpleName} $value")
        }
        return Frame(dataFrame.fillNulls(column).withValue(filled))
    }

    private val numberClasses = setOf(Double::class, Float::class, Long::class, Int::class, Short::class, Byte::class)

    private fun numberOf(value: Number, type: KClass<*>, column: String): Number {
        fun whole(bits: Int): Long {
            val most = Long.MAX_VALUE shr (64 - bits)
            return whole(value)?.takeIf { it in -most - 1..most } ?: notA(column, value, "a whole number of $bits bits")
        }
        return when (type) {
            Double::class -> value.toDouble()
            Float::class -> {
                val size = kotlin.math.abs(value.toDouble())
                if (size > Float.MAX_VALUE && size.isFinite()) notA(column, value, "a number of 32 bits")
                value.toFloat()
            }
            Long::class -> whole(64)
            Int::class -> whole(32).toInt()
            Short::class -> whole(16).toShort()
            Byte::class -> whole(8).toByte()
            else -> value
        }
    }

    /** The [value] as a whole number, null if it is not one, or beyond 64 bits. */
    private fun whole(value: Any): Long? = when (value) {
        is Long -> value
        // all by their value: 2.5 is an Int too in JavaScript. 2^63 is the first double that is no Long
        is Number -> value.toDouble().takeIf { it == kotlin.math.floor(it) && it >= -TWO_63 && it < TWO_63 }?.toLong()
        else -> null
    }

    // ---- columns ---------------------------------------------------------------------------------------------------

    /** The frame with these [columns] only, in this order. */
    fun select(vararg columns: String): Frame {
        columns.forEach { check(it) }
        return Frame(dataFrame.select(*columns))
    }

    /** The frame without these [columns]. */
    fun drop(vararg columns: String): Frame {
        columns.forEach { check(it) }
        return Frame(dataFrame.remove(*columns))
    }

    /** The frame with the column [from] named [to]. */
    fun rename(from: String, to: String): Frame = Frame(dataFrame.rename(check(from) to to))

    /** The frame with the [column] computed by the [expression] (`price * quantity`), replacing one of that name. */
    fun withColumn(column: String, expression: String): Frame {
        if (!hasColumn(column)) return Frame(dataFrame.add(column, expression))
        // computed on the frame as it is, then put in place of the former column
        val names = columnNames()
        val computed = dataFrame.add(TEMPORARY, expression)
        return Frame(computed.remove(column).rename(TEMPORARY to column).select(*names))
    }

    // ---- groups ----------------------------------------------------------------------------------------------------

    /** The rows grouped by the values of the [keys]. */
    fun groupBy(vararg keys: String): Grouped {
        keys.forEach { check(it) }
        return Grouped(this, keys)
    }

    /** Each distinct value of the [column] with the number of rows having it, the most frequent first. */
    fun valueCounts(column: String): Frame {
        val counts = dataFrame.valueCounts(check(column))
        @Suppress("UNCHECKED_CAST")
        return Frame(counts as DataFrame<*, String, *>)
    }

    /** The count, mean, standard deviation, minimum, quartiles and maximum of the numeric columns. */
    fun describe(): Frame {
        val d = dataFrame.describe()
        val types = dataFrame.columns().map { columnTypeName(dataFrame.getColumnClass(it)) }
        val rows = 0 until d.rowCount
        // the type named as columnType does (f64, str…) and the most frequent value as text, a column of str
        return of(*d.columns().map { name ->
            name to when (name) {
                "type" -> dataColumnOf(String::class, types)
                "top" -> dataColumnOf(String::class, rows.map { r -> d.getValueAt(r, name)?.toString() })
                else -> dataColumnOf(d.getColumnClass(name), rows.map { r -> d.getValueAt(r, name) })
            }
        }.toTypedArray())
    }

    /**
     * A row per distinct value of the [index] columns and a column per distinct value of the [columns] column, the
     * values of the [values] column aggregated by [aggregate] (`sum`, `mean`, `min`, `max`, `first`, `count`).
     */
    fun pivot(index: Array<String>, columns: String, values: String, aggregate: String = "sum"): Frame {
        index.forEach { check(it) }
        val pivot = dataFrame.groupBy(*index).pivot(check(columns)) { it.toString() }
        return Frame(
            when (aggregate.lowercase()) {
                "sum" -> pivot.sum(check(values))
                "mean", "avg" -> pivot.mean(check(values))
                "min" -> pivot.min(check(values))
                "max" -> pivot.max(check(values))
                "first" -> pivot.first(check(values))
                "count", "len" -> pivot.count()
                else -> throw IllegalArgumentException("Unknown aggregate for a pivot: $aggregate (sum, mean, min, max, first, count)")
            }
        )
    }

    /**
     * The [valueColumns] (all those not in [idColumns] if empty) gathered into two columns, [variableName] (the name of
     * the column) and [valueName] (its value): a row per row and column.
     */
    fun melt(idColumns: Array<String>, valueColumns: Array<String> = emptyArray(), variableName: String = "variable", valueName: String = "value"): Frame {
        idColumns.forEach { check(it) }
        val gathered = valueColumns.ifEmpty { columnNames().filter { it !in idColumns }.toTypedArray() }
        gathered.forEach { check(it) }
        return Frame(dataFrame.select(*(idColumns + gathered)).gather(*gathered, key = variableName, value = valueName))
    }

    // ---- joins and concatenation -----------------------------------------------------------------------------------

    /**
     * The rows of this frame joined with those of [other] whose values of the [on] columns are equal: [how] is
     * `inner`, `left`, `right`, `full` (`outer`), `semi` (the rows of this frame that have a match) or `anti` (those
     * that have none). A column of [other] with the name of one of this frame gets the [suffix].
     */
    fun join(other: Frame, on: Array<String>, how: String = "inner", suffix: String = "_right"): Frame =
        join(other, on, on, how, suffix)

    /** As [join], the [leftOn] columns of this frame matched with the [rightOn] columns of [other]. */
    fun join(other: Frame, leftOn: Array<String>, rightOn: Array<String>, how: String, suffix: String = "_right"): Frame {
        require(leftOn.size == rightOn.size && leftOn.isNotEmpty()) { "leftOn and rightOn must name as many columns, at least one" }
        leftOn.forEach { check(it) }
        rightOn.forEach { other.check(it) }
        val right = other.dataFrame
        return when (how.lowercase()) {
            "semi" -> {
                require(leftOn.contentEquals(rightOn)) { "A semi join matches columns of the same names" }
                Frame(dataFrame.filterJoin(right, *leftOn))
            }
            "anti" -> {
                require(leftOn.contentEquals(rightOn)) { "An anti join matches columns of the same names" }
                Frame(dataFrame.excludeJoin(right, *leftOn))
            }
            else -> {
                val type = when (how.lowercase()) {
                    "inner" -> JoinType.INNER
                    "left" -> JoinType.LEFT
                    "right" -> JoinType.RIGHT
                    "full", "outer" -> JoinType.FULL
                    else -> throw IllegalArgumentException("Unknown join: $how (inner, left, right, full, semi, anti)")
                }
                Frame(dataFrame.join(right, type, onCollision = { it + suffix }) {
                    for (i in leftOn.indices) leftOn[i] match rightOn[i]
                })
            }
        }
    }

    /** The rows of this frame then those of the [others] (the columns of all of them, null where a frame lacks one). */
    fun concat(vararg others: Frame): Frame = Frame(dataFrame.concat(*others.map { it.dataFrame }.toTypedArray()))

    // ---- output ----------------------------------------------------------------------------------------------------

    /** A copy held in a column store (the view computed once, independent of its source). */
    fun collect(): Frame = Frame(dataFrame.toColumnStore())

    /** The frame as CSV, its column names first. */
    fun toCsv(delimiter: Char = ','): String = dataFrame.toCsv(delimiter)
    /** The frame as a JSON array, an object per row. */
    fun toJson(): String = dataFrame.toJson()

    /** The frame as a Parquet file. */
    fun toParquet(): ByteArray {
        val sink = ByteArraySink()
        dataFrame.writeParquet(sink)
        return sink.toByteArray()
    }

    /** The frame as a table of text, at most [maxRows] rows. */
    fun toText(maxRows: Int = 10): String = dataFrame.toText(maxRows)

    override fun toString(): String = toText()

    internal fun check(column: String): String {
        require(hasColumn(column)) { "Unknown column '$column'; the columns are ${columnNames().joinToString { "'$it'" }}" }
        return column
    }

    companion object {
        private const val TEMPORARY = "\u0000computed"
        private const val TWO_63 = 9223372036854775808.0
        /** The seconds whose microseconds fit 64 bits, before and after 1970. */
        private const val MICROS_SECONDS = Long.MAX_VALUE / 1_000_000

        /** A frame of comma-separated (or [delimiter]-separated) text, its first line the names of the columns. */
        fun readCsv(text: String, delimiter: Char = ','): Frame = Frame(ColumnStoreDataFrame.readCsv(text, delimiter))

        /** A frame of a JSON array of objects (nested objects as `a.b` columns). */
        fun readJson(text: String): Frame = Frame(ColumnStoreDataFrame.readJson(text))

        /** A frame of the [columns], each a name and its values (all of the same length). */
        fun of(vararg columns: Pair<String, DataColumn<*>>): Frame = Frame(columnStoreOf(*columns))

        /** A frame of the [names] and their [values] (arrays of numbers, booleans, strings or any values). */
        fun of(names: Array<String>, values: Array<Any>): Frame {
            require(names.size == values.size) { "As many names as columns" }
            return Frame(columnStoreOf(*names.indices.map { i -> names[i] to columnOf(values[i]) }.toTypedArray()))
        }

        /** A column of the [values]: an array of doubles, ints, longs, booleans, or of any values (their class inferred); a column as it is. */
        fun columnOf(values: Any): DataColumn<*> = when (values) {
            is DataColumn<*> -> values
            is DoubleArray -> org.molap.dataframe.DoubleColumn(values)
            is IntArray -> org.molap.dataframe.IntColumn(values)
            is LongArray -> org.molap.dataframe.LongColumn(values)
            is BooleanArray -> org.molap.dataframe.BooleanColumn(values)
            is Array<*> -> anyColumn(values.asList())
            is List<*> -> anyColumn(values)
            else -> throw IllegalArgumentException("Not an array of values: ${values::class.simpleName}")
        }

        private fun anyColumn(values: List<Any?>): DataColumn<*> {
            val classes = values.mapNotNullTo(HashSet()) { it?.let { v -> v::class } }
            val type = when {
                classes.isEmpty() -> Any::class
                classes.size == 1 -> classes.first()
                classes.all { it == Int::class || it == Double::class || it == Long::class } -> Double::class
                else -> Any::class
            }
            return dataColumnOf(type, values)
        }

        /** A date from days since 1970-01-01. */
        fun dateOf(epochDays: Int): LocalDate = LocalDate.fromEpochDays(epochDays)

        /** A date-time (of no time zone) from microseconds since 1970-01-01T00:00. */
        fun dateTimeOf(epochMicros: Long): LocalDateTime =
            Instant.fromEpochSeconds(epochMicros.floorDiv(1_000_000L), epochMicros.mod(1_000_000L) * 1_000L).toLocalDateTime(TimeZone.UTC)

        /** The frame of the data frame [frame] of MOLAP. */
        fun of(frame: DataFrame<*, String, *>): Frame = Frame(frame)
    }
}

/**
 * The rows of a frame grouped by the values of [keys].
 *
 * @author Luc Girardin
 */
class Grouped internal constructor(private val frame: Frame, private val keys: Array<out String>) {
    /**
     * A row per group, with the [aggregations]: each `function(column)` or `function(column) as name`, the function
     * one of `sum`, `mean`, `min`, `max`, `median`, `std`, `var`, `first`, `count` (`count()`), `n_unique`,
     * `quantile(column, q)` (q from 0 to 1) and `percentile(column, p)` (p from 0 to 100). Named after the column (the
     * function for `count`) unless given a name. The column is written as it is named (`sum(Price (CHF))`), or in brackets
     * or double quotes.
     */
    fun agg(vararg aggregations: String): Frame {
        val specs = aggregations.map { parseAggregation(it) }
        val grouped = frame.dataFrame.groupBy(*keys)
        @Suppress("UNCHECKED_CAST")
        return Frame(grouped.aggregate {
            for (s in specs) apply(s)
        } as DataFrame<*, String, *>)
    }

    /** A row per group with its number of rows, in a column named `count`. */
    fun count(): Frame = agg("count()")

    private fun GroupAggregations<String>.apply(s: Aggregation) {
        val column = s.column?.let { frame.check(it) }
        val into = s.alias ?: column ?: s.function
        when (s.function) {
            "sum" -> sum(column!!, into)
            "mean", "avg" -> mean(column!!, into)
            "min" -> min(column!!, into)
            "max" -> max(column!!, into)
            "median" -> median(column!!, into)
            "std" -> std(column!!, into)
            "var" -> variance(column!!, into)
            "first" -> first(column!!, into)
            "count", "len" -> count(into)
            "n_unique", "count_distinct" -> countDistinct(column!!, into)
            // quantile from 0 to 1 (as Polars and pandas), percentile from 0 to 100 (as MOLAP)
            "quantile" -> percentile(column!!, s.argument!! * 100.0, into)
            "percentile" -> percentile(column!!, s.argument!!, into)
            else -> throw IllegalArgumentException("Unknown aggregation: ${s.function}")
        }
    }

    private class Aggregation(val function: String, val column: String?, val argument: Double?, val alias: String?)

    private fun parseAggregation(spec: String): Aggregation {
        val call = CALL.matchEntire(spec.trim()) ?: notAnAggregation(spec)
        val function = call.groupValues[1].lowercase()
        val rest = call.groupValues[2]
        // the columns of the frame first, the longest ones before those they start with: their names may have commas and
        // parentheses. Then what is between the parentheses, for a column that the frame does not have
        val named = frame.columnNames().sortedByDescending { it.length }.firstNotNullOfOrNull { name ->
            listOf(name, "[$name]", "\"$name\"").firstNotNullOfOrNull { written ->
                if (rest.startsWith(written)) END.matchEntire(rest.substring(written.length))?.let { Triple(name, it.groupValues[1], it.groupValues[2]) } else null
            }
        }
        val (name, number, given) = named ?: (OTHER.matchEntire(rest) ?: notAnAggregation(spec)).groupValues.let {
            Triple(it[1].trim().removeSurrounding("[", "]").removeSurrounding("\""), it[2], it[3])
        }
        val column = name.takeIf { it.isNotEmpty() }
        val argument = number.takeIf { it.isNotEmpty() }?.toDouble()
        val alias = given.trim().removeSurrounding("\"").takeIf { it.isNotEmpty() }
        if (function != "count" && function != "len") require(column != null) { "The aggregation $function needs a column: \"$spec\"" }
        if (function == "quantile" || function == "percentile") require(argument != null) { "quantile needs a fraction: \"$spec\"" }
        return Aggregation(function, column, argument, alias)
    }

    private fun notAnAggregation(spec: String): Nothing = throw IllegalArgumentException(
        "Not an aggregation: \"$spec\" (as \"sum(price)\", \"mean(price) as average\", \"count()\", \"quantile(price, 0.9)\")"
    )

    private companion object {
        /** The function of an aggregation, and what follows its opening parenthesis. */
        val CALL = Regex("""([a-z_]+)\s*\(\s*(.*)""", RegexOption.IGNORE_CASE)
        /** What follows the column: a number, the closing parenthesis, a name. */
        const val AFTER = """\s*(?:,\s*([0-9.eE+-]+)\s*)?\)\s*(?:as\s+(.+))?"""
        val END = Regex(AFTER, RegexOption.IGNORE_CASE)
        val OTHER = Regex("([^,)]*?)$AFTER", RegexOption.IGNORE_CASE)
    }
}
