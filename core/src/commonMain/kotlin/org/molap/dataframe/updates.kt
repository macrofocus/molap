/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.molap.convert.AutoConverter
import org.molap.convert.BasicAutoConverter
import org.molap.convert.NumberText
import org.molap.convert.TypeConverter
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/*
 * Values replaced, missing values filled or dropped, columns converted, after Kotlin DataFrame's update, fillNulls,
 * fillNaNs, fillNA, dropNulls, dropNaNs, dropNA, convert and parse. Each is a view: the values computed from those of
 * the data frame when read (a whole column at once when read so, then kept until the data frame changes).
 */

/**
 * The cells of some columns to replace: [with] says by what (see [update], [fillNulls]…).
 *
 * @author Luc Girardin
 */
class Update<R, C, V> internal constructor(
    internal val dataFrame: DataFrame<R, C, V>,
    internal val columns: List<C>,
    /**
     * The cells chosen by [predicate]: also said as all of them ([all]), or those of the numbers for which [numbers]
     * holds, when it is so (for kernels that do not box).
     */
    private val all: Boolean = false,
    private val numbers: DoublePredicate? = null,
    /** Which cells the [predicate] chooses when it reads their value only (fillNulls, fillNaNs, fillNA): tested unboxed. */
    internal val missing: Missing? = null,
    internal val predicate: (DataRow<R, C>, Any?) -> Boolean,
) {
    init {
        for (column in columns) require(dataFrame.columnIndex.contains(column)) { "No column $column" }
    }

    /** Only the cells for which [condition] is true (and those chosen already). */
    fun where(condition: (row: DataRow<R, C>, value: Any?) -> Boolean): Update<R, C, V> =
        Update(dataFrame, columns) { row, value -> predicate(row, value) && condition(row, value) }

    /**
     * Only the cells holding a number for which [condition] is true, given as a double (and those chosen already):
     * `df.update("price").whereDouble { it > 100.0 }.withValue(100.0)`. Tested on the doubles of the column without
     * boxing them when the cells are replaced by [withValue] a number (or null) in a column held as doubles.
     */
    fun whereDouble(condition: DoublePredicate): Update<R, C, V> {
        val chosen: (DataRow<R, C>, Any?) -> Boolean = { row, value -> predicate(row, value) && value is Number && condition.test(value.toDouble()) }
        val before = numbers
        return when {
            all -> Update(dataFrame, columns, numbers = condition, predicate = chosen)
            before != null -> Update(dataFrame, columns, numbers = { before.test(it) && condition.test(it) }, predicate = chosen)
            else -> Update(dataFrame, columns, predicate = chosen)
        }
    }

    /** The cells replaced by what [expression] gives for their row and value; the class of the columns kept. */
    fun with(expression: (row: DataRow<R, C>, value: Any?) -> Any?): DataFrame<R, C, Any?> =
        UpdatedDataFrame(dataFrame, columns.associateWith { dataFrame.getColumnClass(it) }) { row, _, value ->
            if (predicate(row, value)) expression(row, value) else value
        }

    /** The cells replaced by [value]. */
    fun withValue(value: Any?): DataFrame<R, C, Any?> {
        val condition = numbers
        if (condition == null || (value != null && value !is Double)) return with { _, _ -> value }
        // the numbers of a column of doubles tested and replaced without boxing; the others a cell at a time
        val replacement: Double? = value
        return UpdatedDataFrame(dataFrame, columns.associateWith { dataFrame.getColumnClass(it) }, { df, column ->
            (df.columnSlice(column)?.takeIf { it.column is DoubleColumn })?.let { replaceDoubles(it, condition, replacement) }
        }) { row, _, v -> if (predicate(row, v)) value else v }
    }

    /** The cells replaced by null. */
    fun withNull(): DataFrame<R, C, Any?> = withValue(null)

    /** The cells replaced by 0 of the class of their column (0.0 in a column of Double, 0L of Long…; see [zeroOf]). */
    fun withZero(): DataFrame<R, C, Any?> =
        UpdatedDataFrame(dataFrame, columns.associateWith { dataFrame.getColumnClass(it) }) { row, column, value ->
            if (predicate(row, value)) zeroOf(dataFrame.getColumnClass(column), value) else value
        }
}

/** The cells of the [columns] (all if none) to replace: `df.update("price").where { _, v -> v == 0.0 }.withNull()`. */
fun <R, C, V> DataFrame<R, C, V>.update(vararg columns: C): Update<R, C, V> =
    Update(this, columnsOrAll(columns), all = true) { _, _ -> true }

/** The doubles of the [slice] (of a [DoubleColumn]) where [condition] holds replaced by [value] (null: made null). */
private fun replaceDoubles(slice: ColumnSlice, condition: DoublePredicate, value: Double?): DoubleColumn {
    val c = slice.column as DoubleColumn
    val n = slice.size
    val a = slice.addresses
    val source = c.values
    val nulls = c.nulls
    if (a == null && nulls == null && value != null) {
        // a value for each, chosen rather than branched to (a condition true of values at random mispredicted half the time)
        val out = DoubleArray(n)
        for (i in 0 until n) { val v = source[i]; out[i] = if (condition.test(v)) value else v }
        return DoubleColumn(out)
    }
    val out = if (a == null) source.copyOf() else DoubleArray(n) { val r = a[it]; if (r < 0) 0.0 else source[r] }
    var replaced: BooleanArray? = null
    for (i in 0 until n) {
        val r = if (a == null) i else a[i]
        if (r < 0 || (nulls != null && nulls[r])) continue
        if (condition.test(out[i])) {
            if (value != null) out[i] = value else (replaced ?: BooleanArray(n).also { replaced = it })[i] = true
        }
    }
    val mask = if (nulls == null && a == null && replaced == null) null
    else NullMask.of(n) { i -> replaced?.get(i) == true || (if (a == null) nulls != null && nulls[i] else a[i] < 0 || (nulls != null && nulls[a[i]])) }
    return DoubleColumn(out, mask)
}

/**
 * The null cells of the [columns] (all if none) to fill: `df.fillNulls("price").withValue(0.0)`, or by a strategy:
 * `.forward()`, `.backward()`, `.withMean()`, `.withMin()`, `.withMax()` (see fills.kt).
 */
fun <R, C, V> DataFrame<R, C, V>.fillNulls(vararg columns: C): Update<R, C, V> =
    Update(this, columnsOrAll(columns), missing = Missing.NULL) { _, v -> v == null }

/** The cells of the [columns] (all if none) that are not a number (NaN) to fill. */
fun <R, C, V> DataFrame<R, C, V>.fillNaNs(vararg columns: C): Update<R, C, V> =
    Update(this, columnsOrAll(columns), missing = Missing.NAN) { _, v -> isNaN(v) }

/** The cells of the [columns] (all if none) that are null or NaN to fill. */
fun <R, C, V> DataFrame<R, C, V>.fillNA(vararg columns: C): Update<R, C, V> =
    Update(this, columnsOrAll(columns), missing = Missing.NA) { _, v -> v == null || isNaN(v) }

/** The rows with no null in the [columns] (all if none). */
fun <R, C, V> DataFrame<R, C, V>.dropNulls(vararg columns: C): DataFrame<R, C, V> = dropRows(columnsOrAll(columns)) { it == null }

/** The rows with no NaN in the [columns] (all if none). */
fun <R, C, V> DataFrame<R, C, V>.dropNaNs(vararg columns: C): DataFrame<R, C, V> = dropRows(columnsOrAll(columns)) { isNaN(it) }

/** The rows with no null nor NaN in the [columns] (all if none). */
fun <R, C, V> DataFrame<R, C, V>.dropNA(vararg columns: C): DataFrame<R, C, V> = dropRows(columnsOrAll(columns)) { it == null || isNaN(it) }

private fun isNaN(value: Any?): Boolean = (value is Double && value.isNaN()) || (value is Float && value.isNaN())

private fun <C> DataFrame<*, C, *>.columnsOrAll(columns: Array<out C>): List<C> = if (columns.isEmpty()) columns().toList() else columns.asList()

private fun <R, C, V> DataFrame<R, C, V>.dropRows(columns: List<C>, missing: (Any?) -> Boolean): DataFrame<R, C, V> {
    for (column in columns) require(columnIndex.contains(column)) { "No column $column" }
    return filterRows { df ->
        val n = df.rowCount
        val drop = BooleanArray(n)
        for (column in columns) {
            val values = df.readValues(column)
            for (i in 0 until n) if (!drop[i] && missing(values[i])) drop[i] = true
        }
        val kept = IntArrayList(n)
        for (i in 0 until n) if (!drop[i]) kept.add(i)
        kept.toIntArray()
    }
}

/**
 * The columns to convert: [to] says to which class (see [convert]).
 *
 * @author Luc Girardin
 */
class Convert<R, C, V> internal constructor(private val dataFrame: DataFrame<R, C, V>, private val columns: List<C>) {
    init {
        for (column in columns) require(dataFrame.columnIndex.contains(column)) { "No column $column" }
    }

    /**
     * The values converted to the class [type]: numbers to another class of numbers, strings parsed (numbers, booleans,
     * dates and times in ISO 8601), anything to a string, dates and times to one another in UTC (see [toInstant]); a
     * value that cannot be converted fails ([IllegalArgumentException]) when read.
     */
    fun to(type: KClass<*>): DataFrame<R, C, Any?> =
        UpdatedDataFrame(dataFrame, columns.associateWith { type }, { df, column -> df.convertedNumbers(column, type) }) { _, column, value ->
            convertValue(value, type, column)
        }

    /** The columns converted to the class [T]. */
    inline fun <reified T> to(): DataFrame<R, C, Any?> = to(T::class)

    /**
     * The values converted to [Instant]s, a date and time without a time zone taken as one in the time zone [zone]
     * (a date at its midnight there): [LocalDateTime], [LocalDate], numbers (milliseconds since the epoch) and strings
     * in ISO 8601 (with an offset, or without one, then in [zone]). As Kotlin DataFrame's `toInstant(zone)`; UTC by
     * default, molap's time zone for dates and times without one ([TemporalColumns]).
     */
    fun toInstant(zone: TimeZone = TimeZone.UTC): DataFrame<R, C, Any?> = toTemporal(Instant::class, zone)

    /**
     * The values converted to [LocalDateTime]s, an instant (an [Instant], a number of milliseconds since the epoch, a
     * string with an offset) as the date and time it is in the time zone [zone], a [LocalDate] at its midnight.
     */
    fun toLocalDateTime(zone: TimeZone = TimeZone.UTC): DataFrame<R, C, Any?> = toTemporal(LocalDateTime::class, zone)

    /** The values converted to [LocalDate]s, an instant as the date it is in the time zone [zone] (see [toLocalDateTime]). */
    fun toLocalDate(zone: TimeZone = TimeZone.UTC): DataFrame<R, C, Any?> = toTemporal(LocalDate::class, zone)

    /** The values converted to [LocalTime]s, an instant as the time it is in the time zone [zone] (see [toLocalDateTime]). */
    fun toLocalTime(zone: TimeZone = TimeZone.UTC): DataFrame<R, C, Any?> = toTemporal(LocalTime::class, zone)

    private fun toTemporal(type: KClass<*>, zone: TimeZone): DataFrame<R, C, Any?> =
        UpdatedDataFrame(dataFrame, columns.associateWith { type }) { _, column, value -> convertTemporal(value, type, zone, column) }

    /** The values converted by [transform] (nulls kept null), the columns then of the class [type]. */
    fun with(type: KClass<*>, transform: (Any) -> Any?): DataFrame<R, C, Any?> =
        UpdatedDataFrame(dataFrame, columns.associateWith { type }) { _, _, value -> value?.let(transform) }
}

/** The [columns] to convert to another class: `df.convert("year").to<Int>()`. */
fun <R, C, V> DataFrame<R, C, V>.convert(vararg columns: C): Convert<R, C, V> = Convert(this, columns.asList())

/**
 * The numbers of the [column] converted at once to the class [type] (Double, Int or Long) as [convertValue] converts
 * them one by one, read from the column held unboxed; null if it is not.
 */
private fun <C> DataFrame<*, C, *>.convertedNumbers(column: C, type: KClass<*>): DataColumn<*>? {
    val slice = columnSlice(column) ?: return null
    val c = slice.column
    if (c !is DoubleColumn && c !is IntColumn && c !is LongColumn) return null
    if (c.type == type) return slice.toDataColumn()
    val n = slice.size
    // the mask of the column as it is (or remapped), not built a row at a time
    val mask = when (c) {
        is DoubleColumn -> c.nulls
        is IntColumn -> c.nulls
        else -> (c as LongColumn).nulls
    }
    val a = slice.addresses
    val nulls = if (a == null) mask else NullMask.slice(mask, a)
    return when (type) {
        Double::class -> DoubleColumn(DoubleArray(n).also { slice.readDoubles(it) }, nulls)
        Int::class -> IntColumn(IntArray(n) { i ->
            val r = slice.address(i)
            if (r < 0 || c.isNull(r)) 0 else when (c) {
                is DoubleColumn -> c.values[r].toInt()
                is LongColumn -> c.values[r].toInt()
                else -> (c as IntColumn).values[r]
            }
        }, nulls)
        Long::class -> LongColumn(LongArray(n) { i ->
            val r = slice.address(i)
            if (r < 0 || c.isNull(r)) 0L else when (c) {
                is DoubleColumn -> c.values[r].toLong()
                is IntColumn -> c.values[r].toLong()
                else -> (c as LongColumn).values[r]
            }
        }, nulls)
        else -> null
    }
}

/** The [value] as a value of the class [type] (see [Convert.to]). */
internal fun convertValue(value: Any?, type: KClass<*>, column: Any?): Any? {
    if (value == null || isOfType(value, type, typeCode(type))) return value
    fun fail(): Nothing = throw IllegalArgumentException("Cannot convert ${value::class.simpleName} ($value) of column $column to ${type.simpleName}")
    return when (type) {
        String::class -> value.toString()
        Double::class -> (value as? Number)?.toDouble() ?: (value as? String)?.trim()?.toDoubleOrNull() ?: fail()
        Float::class -> (value as? Number)?.toFloat() ?: (value as? String)?.trim()?.toFloatOrNull() ?: fail()
        Int::class -> (value as? Number)?.toInt() ?: (value as? String)?.trim()?.toIntOrNull() ?: fail()
        Long::class -> (value as? Number)?.toLong() ?: (value as? String)?.trim()?.toLongOrNull() ?: fail()
        Short::class -> (value as? Number)?.toShort() ?: (value as? String)?.trim()?.toShortOrNull() ?: fail()
        Byte::class -> (value as? Number)?.toByte() ?: (value as? String)?.trim()?.toByteOrNull() ?: fail()
        Boolean::class -> when (value) {
            is Number -> value.toDouble() != 0.0
            is String -> value.trim().lowercase().let { if (it == "true") true else if (it == "false") false else fail() }
            else -> fail()
        }
        Instant::class, LocalDateTime::class, LocalDate::class, LocalTime::class -> convertTemporal(value, type, TimeZone.UTC, column)
        else -> fail()
    }
}

/**
 * The string columns [columns] (all those of strings if none) parsed: their class inferred from their values and the
 * values converted, as [readCsv][org.molap.dataframe.DataFrame] does with the [autoConverter] (numbers, booleans,
 * dates, geometries). Computed again when the data frame changes.
 */
fun <R, C, V> DataFrame<R, C, V>.parse(vararg columns: C, autoConverter: AutoConverter = BasicAutoConverter()): DataFrame<R, C, Any?> {
    for (column in columns) require(columnIndex.contains(column)) { "No column $column" }
    val chosen = columns.asList()
    // the numbers parsed at once where the converter is the basic one: what it would make of them, in one pass
    val basic = autoConverter::class == BasicAutoConverter::class
    return ParsedDataFrame(this, { df -> chosen.ifEmpty { df.columns().filter { df.getColumnClass(it) == String::class } } }) { type, values ->
        if (basic) numbersOfTexts(values)?.let { return@ParsedDataFrame it }
        val converted = values.copyOf()
        var parsed: KClass<*> = type
        autoConverter.convert(object : TypeConverter.Input {
            override fun getType(): KClass<*> = type
            override fun get(index: Int): Any? = values[index]
            override fun size(): Int = values.size
        }, object : TypeConverter.Output {
            override fun setType(type: KClass<*>?) {
                if (type != null) parsed = type
            }
            override fun set(index: Int, value: Any?) { converted[index] = value }
        })
        DataColumnBuilder(parsed, values.size, lenient = true).addAll(converted.asList()).build()
    }
}

/**
 * The [columns] (all those of the class Any if none) given the class of their values: theirs if they share one, Double
 * for integers and decimals (converted), else Any; a column of nulls only kept as it is. As Kotlin DataFrame's
 * inferType; computed again when the data frame changes.
 */
fun <R, C, V> DataFrame<R, C, V>.inferType(vararg columns: C): DataFrame<R, C, Any?> {
    for (column in columns) require(columnIndex.contains(column)) { "No column $column" }
    val chosen = columns.asList()
    return ParsedDataFrame(this, { df -> chosen.ifEmpty { df.columns().filter { df.getColumnClass(it) == Any::class } } }) { type, values ->
        val list = values.asList()
        val inferred = if (list.all { it == null }) type else commonClass(list)
        val converted = if (inferred == Double::class) list.map { (it as? Number)?.toDouble() ?: it } else list
        DataColumnBuilder(inferred, values.size, lenient = true).addAll(converted).build()
    }
}

/** The cells of the [columns] computed by [transform] from their row and value, the columns of the [classes]. */
private class UpdatedDataFrame<R, C>(
    private val source: DataFrame<R, C, *>,
    private val classes: Map<C, KClass<*>>,
    /** The values of a whole column computed at once, null where it cannot (then a cell at a time). */
    private val whole: ((DataFrame<R, C, *>, C) -> DataColumn<*>?)? = null,
    private val transform: (DataRow<R, C>, C, Any?) -> Any?,
) : DerivedDataFrame<R, C, Unit>(listOf(source)), SlicedDataFrame<C> {
    // the columns computed for every row when read at once, until the source changes
    private val computed = HashMap<C, DataColumn<*>>()

    override val sameRows: Boolean get() = true

    override fun sourceChanged() {
        computed.clear()
    }

    override fun computeLayout() {}

    override val rowIndex: UniqueIndex<R> get() = source.rowIndex
    override val columnIndex: UniqueIndex<C> get() = source.columnIndex
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = classes[column] ?: source.getColumnClass(column)
    override fun getColumnName(column: C): String? = source.getColumnName(column)

    override fun getValueAt(row: R, column: C): Any? {
        val value = source.getValueAt(row, column)
        return if (column in classes) transform(DataRow(source, row), column, value) else value
    }

    override fun columnSlice(column: C): ColumnSlice? {
        if (column !in classes) return source.columnSlice(column)
        computed[column]?.let { return ColumnSlice(it, null) }
        whole?.invoke(source, column)?.let { return ColumnSlice(it.also { computed[column] = it }, null) }
        val values = source.readValues(column)
        val builder = DataColumnBuilder(getColumnClass(column), values.size, lenient = true)
        // the rows by position, their cells read by address (their keys looked up only if asked for)
        val reader = RowReader(source)
        for (i in values.indices) builder.add(transform(DataRow(source, DataRow.NO_KEY, i, reader), column, values[i]))
        return ColumnSlice(builder.build().also { computed[column] = it }, null)
    }
}

/**
 * The columns [choose] picks given new values, a whole column at a time by [convert] (from the class and the values of
 * the column), computed again on any change.
 */
private class ParsedDataFrame<R, C>(
    private val source: DataFrame<R, C, *>,
    private val choose: (DataFrame<R, C, *>) -> List<C>,
    private val convert: (KClass<*>, Array<Any?>) -> DataColumn<*>,
) : DerivedDataFrame<R, C, Map<C, DataColumn<*>>>(listOf(source)), SlicedDataFrame<C> {
    override val holdsValues: Boolean get() = true
    override val sameRows: Boolean get() = true

    override fun computeLayout(): Map<C, DataColumn<*>> =
        choose(source).associateWith { column -> convert(source.getColumnClass(column), source.readValues(column)) }

    override val rowIndex: UniqueIndex<R> get() = source.rowIndex
    override val columnIndex: UniqueIndex<C> get() = source.columnIndex
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = layout[column]?.type ?: source.getColumnClass(column)
    override fun getColumnName(column: C): String? = source.getColumnName(column)

    override fun getValueAt(row: R, column: C): Any? {
        val parsed = layout[column] ?: return source.getValueAt(row, column)
        val address = source.getRowAddress(row)
        return if (address < 0) null else parsed[address]
    }

    override fun columnSlice(column: C): ColumnSlice? = layout[column]?.let { ColumnSlice(it, null) } ?: source.columnSlice(column)
}

/**
 * The strings as integers if they all are (Int, Long if one does not fit), else as decimals if they all are (blank ones
 * and nulls null), as [BasicAutoConverter] makes them (String.toInt, String.toLong, String.toDouble, but correctly
 * rounded on every platform); null if a value is not a string, a string not a number, or none is a number.
 */
internal fun numbersOfTexts(values: Array<Any?>): DataColumn<*>? {
    val n = values.size
    // in chunks of the rows (in parallel where [overChunks] is): each parsed as integers until one is not
    val chunks = when {
        n == 0 -> 1
        // in tests, chunks of a few rows
        ParallelGroups.forced -> minOf(n, 7)
        n >= TEXT_CHUNK * 2 && parallelProcessors > 1 -> (n / TEXT_CHUNK).coerceIn(1, ParallelGroups.MAXIMUM_CHUNKS)
        else -> 1
    }
    val parts = overChunks(n, chunks) { _, from, to -> numbersOfTexts(values, from, to) }
    return combineNumbers(parts, n)
}

/** The rows of a chunk of texts parsed per chunk ([numbersOfTexts]). */
private const val TEXT_CHUNK = 8192

/**
 * The numbers of the texts of a chunk of rows: as integers ([ints], [longs] if one does not fit an Int) if they all are,
 * else as decimals ([doubles]): one of the three; [failed] if a value is not a string or not a number.
 *
 * @author Luc Girardin
 */
internal class ParsedChunk(val ints: IntArray?, val longs: LongArray?, val doubles: DoubleArray?, val nulls: BooleanArray?, val hasValue: Boolean, val failed: Boolean) {
    val size: Int get() = ints?.size ?: longs?.size ?: doubles?.size ?: 0
}

private val FAILED_CHUNK = ParsedChunk(null, null, null, null, false, true)

/** [numbersOfTexts] of values[from until to]. */
private fun numbersOfTexts(values: Array<Any?>, from: Int, to: Int): ParsedChunk {
    val n = to - from
    var chars = CharArray(32)
    var ints: IntArray? = IntArray(n)
    var longs: LongArray? = null
    var doubles: DoubleArray? = null
    var nulls: BooleanArray? = null
    var hasValue = false
    for (r in 0 until n) {
        val value = values[from + r]
        if (value != null && value !is String) return FAILED_CHUNK
        val text: String? = value
        var start = 0
        var end = text?.length ?: 0
        if (text != null) {
            if (end > chars.size) chars = CharArray(end * 2)
            text.toCharArray(chars, 0, 0, end)
            // trimmed as String.trim { it <= ' ' }
            while (start < end && chars[start] <= ' ') start++
            while (end > start && chars[end - 1] <= ' ') end--
        }
        if (start == end) {
            (nulls ?: BooleanArray(n).also { nulls = it })[r] = true
            continue
        }
        hasValue = true
        if (ints != null) {
            val v = NumberText.parseInt(chars, start, end)
            if (v != NumberText.NOT_AN_INT) {
                ints[r] = v.toInt()
                continue
            }
            val long = NumberText.parseLong(chars, start, end)
            if (NumberText.isLong(long, chars, start, end)) {
                val l = LongArray(n)
                for (q in 0 until r) l[q] = ints[q].toLong()
                l[r] = long
                longs = l
                ints = null
                continue
            }
            val d = DoubleArray(n)
            for (q in 0 until r) d[q] = ints[q].toDouble()
            doubles = d
            ints = null
        } else if (longs != null) {
            val long = NumberText.parseLong(chars, start, end)
            if (NumberText.isLong(long, chars, start, end)) {
                longs[r] = long
                continue
            }
            val d = DoubleArray(n)
            for (q in 0 until r) d[q] = longs[q].toDouble()
            doubles = d
            longs = null
        }
        val d = NumberText.parseDouble(chars, start, end)
        if (d.isNaN() && !text!!.contains("NaN")) return FAILED_CHUNK
        doubles!![r] = d
    }
    return ParsedChunk(ints, longs, doubles, nulls, hasValue, false)
}

/**
 * The chunks of numbers of [n] rows put end to end: integers if all are (Long if a chunk is), else decimals (the integers
 * of the chunks of integers as decimals), nulls where a chunk has them; null if a chunk failed or none has a value.
 */
internal fun combineNumbers(parts: List<ParsedChunk>, n: Int): DataColumn<*>? {
    if (parts.any { it.failed } || parts.none { it.hasValue }) return null
    val anyNulls = parts.any { it.nulls != null }
    val nulls = if (!anyNulls) null else if (parts.size == 1) parts[0].nulls else BooleanArray(n).also { all ->
        var at = 0
        for (part in parts) {
            part.nulls?.copyInto(all, at)
            at += part.size
        }
    }
    val mask = nulls?.let { flags -> flagMask(flags) }
    if (parts.all { it.ints != null }) {
        if (parts.size == 1) return IntColumn(parts[0].ints!!, mask)
        val ints = IntArray(n)
        var at = 0
        for (part in parts) { part.ints!!.copyInto(ints, at); at += part.ints.size }
        return IntColumn(ints, mask)
    }
    if (parts.all { it.doubles == null }) {
        if (parts.size == 1) return LongColumn(parts[0].longs!!, mask)
        val longs = LongArray(n)
        var at = 0
        for (part in parts) {
            val ints = part.ints
            if (ints != null) for (k in ints.indices) longs[at + k] = ints[k].toLong() else part.longs!!.copyInto(longs, at)
            at += part.size
        }
        return LongColumn(longs, mask)
    }
    if (parts.size == 1) return DoubleColumn(parts[0].doubles!!, mask)
    val doubles = DoubleArray(n)
    var at = 0
    for (part in parts) {
        val ints = part.ints
        val longs = part.longs
        if (ints != null) for (k in ints.indices) doubles[at + k] = ints[k].toDouble()
        else if (longs != null) for (k in longs.indices) doubles[at + k] = longs[k].toDouble()
        else part.doubles!!.copyInto(doubles, at)
        at += part.size
    }
    return DoubleColumn(doubles, mask)
}
