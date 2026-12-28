/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalJsExport::class)

package org.molap.api.js

import org.molap.io.ByteArraySource
import org.molap.io.runNow
import org.molap.parquet.ParquetDataFrame
import org.molap.api.Frame
import org.molap.api.Grouped
import org.molap.dataframe.toColumnStore
import kotlin.js.Promise
import org.khronos.webgl.Int8Array
import org.khronos.webgl.Uint8Array

/**
 * A MOLAP data frame for JavaScript and TypeScript: columns named by strings, rows by their position. Every operation
 * returns a new frame (a view where MOLAP has one: filters, sorts and computed columns are not copied). Expressions are
 * in MOLAP's language: `"price > 100 AND city = 'Zurich'"`, `"IF quantity > 10 THEN 'bulk' ELSE 'retail'"`.
 *
 * @author Luc Girardin
 */
@JsExport
class DataFrame internal constructor(internal val frame: Frame) {
    /** The number of rows. */
    val height: Int get() = frame.rowCount

    /** The number of columns. */
    val width: Int get() = frame.columnCount

    /** The names of the columns, in their order. */
    val columns: Array<String> get() = frame.columnNames()

    /** The type of each column, in their order: `f64`, `i32`, `i64`, `bool`, `str`, `date`, `datetime`, `object`… */
    val dtypes: Array<String> get() = frame.columnNames().map { frame.columnType(it) }.toTypedArray()

    /** The type of the [column]. */
    fun dtype(column: String): String = frame.columnType(column)

    // ---- values ----------------------------------------------------------------------------------------------------

    /** The values of the [column]: numbers, strings, booleans, `Date`s (dates and times) or null. */
    fun getColumn(column: String): Array<Any?> = frame.values(column).map { toJs(it) }.toTypedArray()

    /** The values of the [column] as a Float64Array, NaN where null. */
    fun toFloat64Array(column: String): DoubleArray = frame.doubles(column)

    /** The value at the [row] (its position) of the [column]. */
    fun get(row: Int, column: String): Any? = toJs(frame.value(row, column))

    /** The rows as objects (`[{city: "Zurich", price: 1.5}, …]`). */
    fun toRecords(): Array<dynamic> {
        val names = frame.columnNames()
        val columns = names.map { frame.values(it) }
        val records = arrayOfNulls<Any?>(frame.rowCount)
        for (r in records.indices) {
            val o: dynamic = js("({})")
            for (c in names.indices) o[names[c]] = toJs(columns[c][r])
            records[r] = o
        }
        return records.unsafeCast<Array<dynamic>>()
    }

    /** The columns as an object of arrays (`{city: ["Zurich", …], price: [1.5, …]}`). */
    fun toColumns(): dynamic {
        val o: dynamic = js("({})")
        for (name in frame.columnNames()) o[name] = getColumn(name)
        return o
    }

    // ---- rows ------------------------------------------------------------------------------------------------------

    /** The first [n] rows. */
    fun head(n: Int): DataFrame = DataFrame(frame.head(n))
    /** The last [n] rows. */
    fun tail(n: Int): DataFrame = DataFrame(frame.tail(n))
    /** The rows from [offset], from 0, [length] of them. */
    fun slice(offset: Int, length: Int): DataFrame = DataFrame(frame.slice(offset, length))

    /** The rows for which the [expression] is true: `df.filter("price > 1 AND city = 'Zurich'")`. */
    fun filter(expression: String): DataFrame = DataFrame(frame.filter(expression))

    /** The result of the SQL [query] over this frame, the table `self` (or [tableName]): `df.sql("SELECT city, SUM(price) AS total FROM self GROUP BY city")`. */
    fun sql(query: String, tableName: String = "self"): DataFrame = DataFrame(frame.sql(query, tableName))

    /** The rows sorted by the [columns], each descending where [descending] says so: `df.sort(["city", "price"], [false, true])`. */
    fun sort(columns: Array<String>, descending: Array<Boolean>? = null): DataFrame =
        DataFrame(frame.sort(columns, descending?.toBooleanArray()))

    /** The first row of each distinct combination of the values of the [columns] (all if empty). */
    fun unique(columns: Array<String>? = null): DataFrame = DataFrame(frame.distinct(*(columns ?: emptyArray())))

    /** The rows without a null in the [columns] (in any if empty). */
    fun dropNulls(columns: Array<String>? = null): DataFrame = DataFrame(frame.dropNulls(*(columns ?: emptyArray())))

    /** The nulls of the [column] replaced by the [value]. */
    fun fillNull(column: String, value: Any?): DataFrame = DataFrame(frame.fillNull(column, fromJs(value)))

    // ---- columns ---------------------------------------------------------------------------------------------------

    /** The frame with these [columns] only, in this order. */
    fun select(columns: Array<String>): DataFrame = DataFrame(frame.select(*columns))
    /** The frame without these [columns]. */
    fun drop(columns: Array<String>): DataFrame = DataFrame(frame.drop(*columns))
    /** The frame with the column [from] named [to]. */
    fun rename(from: String, to: String): DataFrame = DataFrame(frame.rename(from, to))

    /** The frame with the [column] computed by the [expression]: `df.withColumn("revenue", "price * quantity")`. */
    fun withColumn(column: String, expression: String): DataFrame = DataFrame(frame.withColumn(column, expression))

    // ---- groups, joins, reshaping ------------------------------------------------------------------------------------

    /** The rows grouped by the values of the [keys]: `df.groupBy(["city"]).agg(["sum(quantity) as units", "count()"])`. */
    fun groupBy(keys: Array<String>): GroupBy = GroupBy(frame.groupBy(*keys))

    /**
     * The rows joined with those of [other] with equal values of the [on] columns; [how] is `inner`, `left`, `right`,
     * `full`, `semi` or `anti`. The columns of [other] whose names this frame has get the [suffix].
     */
    fun join(other: DataFrame, on: Array<String>, how: String = "inner", suffix: String = "_right"): DataFrame =
        DataFrame(frame.join(other.frame, on, how, suffix))

    /** As [join], the [leftOn] columns of this frame matched with the [rightOn] columns of [other]. */
    fun joinOn(other: DataFrame, leftOn: Array<String>, rightOn: Array<String>, how: String = "inner", suffix: String = "_right"): DataFrame =
        DataFrame(frame.join(other.frame, leftOn, rightOn, how, suffix))

    /** The rows of this frame then those of the [others]. */
    fun concat(others: Array<DataFrame>): DataFrame = DataFrame(frame.concat(*others.map { it.frame }.toTypedArray()))

    /** A row per value of the [index] columns, a column per value of [columns], [values] aggregated (`sum`, `mean`, `min`, `max`, `first`, `count`). */
    fun pivot(index: Array<String>, columns: String, values: String, aggregate: String = "sum"): DataFrame =
        DataFrame(frame.pivot(index, columns, values, aggregate))

    /** The [valueColumns] (all others if empty) as rows of [variableName] and [valueName]. */
    fun melt(idColumns: Array<String>, valueColumns: Array<String>? = null, variableName: String = "variable", valueName: String = "value"): DataFrame =
        DataFrame(frame.melt(idColumns, valueColumns ?: emptyArray(), variableName, valueName))

    /** Each distinct value of the [column] with its number of rows, the most frequent first. */
    fun valueCounts(column: String): DataFrame = DataFrame(frame.valueCounts(column))

    /** The statistics of the numeric columns. */
    fun describe(): DataFrame = DataFrame(frame.describe())

    // ---- output ----------------------------------------------------------------------------------------------------

    /** A copy held in columns (the view computed once). */
    fun collect(): DataFrame = DataFrame(frame.collect())

    /** The frame as CSV text, its first line the names of the columns. */
    fun toCsv(delimiter: String = ","): String {
        require(delimiter.length == 1) { "The delimiter must be one character" }
        return frame.toCsv(delimiter[0])
    }

    /** The frame as a JSON array of objects. */
    fun toJson(): String = frame.toJson()

    /** The frame as the bytes of a Parquet file (a `Uint8Array`, to write with `fs.writeFileSync` or in a `Blob`). */
    fun toParquet(): Uint8Array {
        val bytes = frame.toParquet().unsafeCast<Int8Array>()
        return Uint8Array(bytes.buffer, bytes.byteOffset, bytes.length)
    }

    /** The frame as a table of text, at most [maxRows] rows. */
    fun toText(maxRows: Int = 10): String = frame.toText(maxRows)

    override fun toString(): String = frame.toText()
}

/**
 * The rows of a frame grouped by the values of some columns.
 *
 * @author Luc Girardin
 */
@JsExport
class GroupBy internal constructor(private val grouped: Grouped) {
    /**
     * A row per group with the [aggregations], each `"fn(column)"` or `"fn(column) as name"`: `sum`, `mean`, `min`,
     * `max`, `median`, `std`, `var`, `first`, `count()`, `n_unique`, `quantile(column, 0.9)`.
     */
    fun agg(aggregations: Array<String>): DataFrame = DataFrame(grouped.agg(*aggregations))

    /** A row per group with its number of rows (`count`). */
    fun count(): DataFrame = DataFrame(grouped.count())
}

/** A frame of CSV text, its first line the names of the columns; the types of the columns inferred. */
@JsExport
fun readCsv(text: String, delimiter: String = ","): DataFrame {
    require(delimiter.length == 1) { "The delimiter must be one character" }
    return DataFrame(Frame.readCsv(text, delimiter[0]))
}

/** A frame of a JSON array of objects (nested objects as `a.b` columns). */
@JsExport
fun readJson(text: String): DataFrame = DataFrame(Frame.readJson(text))

/** A frame of the bytes of a Parquet file (an `Uint8Array` or `ArrayBuffer`). */
@JsExport
fun readParquet(bytes: dynamic): Promise<DataFrame> = Promise { resolve, reject ->
    // Not in a scope of kotlinx.coroutines: its dispatcher is kept in window.coroutineDispatcher, which all the libraries
    // made with Kotlin/JS in a page share, though their methods have other names in each (two such libraries in one page failed)
    try { resolve(runNow { parquetOf(bytes) }) } catch (e: Throwable) { reject(e) }
}

private suspend fun parquetOf(bytes: dynamic): DataFrame {
    val view: dynamic = if (js("bytes instanceof ArrayBuffer") as Boolean) js("new Int8Array(bytes)") else js("new Int8Array(bytes.buffer, bytes.byteOffset, bytes.byteLength)")
    val array = view.unsafeCast<ByteArray>()
    val parquet = ParquetDataFrame.open(ByteArraySource(array))
    return DataFrame(Frame.of(parquet.toColumnStore()))
}

/**
 * A frame of columns: an object whose keys are the names of the columns and whose values are arrays (or typed arrays)
 * of their values, all of the same length: `fromColumns({city: ["Zurich", "Bern"], price: [1.5, 1.2]})`.
 */
@JsExport
fun fromColumns(columns: dynamic): DataFrame {
    val names = js("Object.keys(columns)").unsafeCast<Array<String>>()
    val values = names.map { name -> columnValues(columns[name]) }
    return DataFrame(Frame.of(names, values.toTypedArray()))
}

/** A frame of rows: an array of objects, the keys of the first naming the columns (`[{city: "Zurich", price: 1.5}, …]`). */
@JsExport
fun fromRecords(records: Array<dynamic>): DataFrame {
    if (records.isEmpty()) return DataFrame(Frame.of(emptyArray(), emptyArray()))
    val names = LinkedHashSet<String>()
    for (r in records) names.addAll(js("Object.keys(r)").unsafeCast<Array<String>>())
    val columns = names.map { name -> columnValues(records.map { r -> r[name] }.toTypedArray()) }
    return DataFrame(Frame.of(names.toTypedArray(), columns.toTypedArray()))
}

/** The values of a JavaScript array as those of a column: a Float64Array as doubles, Dates as instants. */
private fun columnValues(array: dynamic): Any {
    if (js("array instanceof Float64Array") as Boolean) return array.unsafeCast<DoubleArray>()
    if (js("ArrayBuffer.isView(array)") as Boolean) {
        val numbers = js("Array.from(array)").unsafeCast<Array<Double>>()
        return DoubleArray(numbers.size) { numbers[it] }
    }
    val values = js("Array.from(array)").unsafeCast<Array<Any?>>()
    // numbers alone: doubles, or ints if all are integers
    var allNumbers = true
    var allIntegers = true
    for (v in values) {
        if (v == null) continue
        if (jsTypeOf(v) != "number") { allNumbers = false; break }
        val d = v.unsafeCast<Double>()
        if (d != kotlin.math.floor(d) || d > Int.MAX_VALUE || d < Int.MIN_VALUE) allIntegers = false
    }
    val anyNull = values.any { it == null }
    return when {
        allNumbers && values.isNotEmpty() && allIntegers && !anyNull -> IntArray(values.size) { values[it].unsafeCast<Double>().toInt() }
        allNumbers && values.isNotEmpty() && allIntegers -> values.map { v -> if (v == null) null else v.unsafeCast<Double>().toInt() }
        allNumbers && values.isNotEmpty() && !anyNull -> DoubleArray(values.size) { values[it].unsafeCast<Double>() }
        allNumbers && values.isNotEmpty() -> values.map { v -> if (v == null) null else v.unsafeCast<Double>() }
        else -> values.map { fromJs(it) }
    }
}

/** A JavaScript value as a Kotlin one: undefined as null, a Date as an Instant. */
private fun fromJs(value: Any?): Any? = when {
    value == null -> null
    js("value instanceof Date") as Boolean -> kotlin.time.Instant.fromEpochMilliseconds(value.asDynamic().getTime().unsafeCast<Double>().toLong())
    else -> value
}

@Suppress("UNUSED_PARAMETER")
private fun newDate(milliseconds: Double): dynamic = js("new Date(milliseconds)")

/** A Kotlin value as a JavaScript one: numbers as numbers, dates and times as Dates or ISO strings. */
private fun toJs(value: Any?): Any? = when (value) {
    null -> null
    is Long -> value.toDouble()
    is Float -> value.toDouble()
    is Short -> value.toInt()
    is Byte -> value.toInt()
    is kotlin.time.Instant -> newDate(value.toEpochMilliseconds().toDouble())
    is Number, is String, is Boolean -> value
    else -> value.toString()
}
