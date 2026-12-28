/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KClass
import org.molap.platform.sharedLazy

/**
 * A column [key] together with the type [T] of its values, so that reading a cell needs no cast (after Kotlin
 * DataFrame's column accessors):
 * ```
 * val price by column<Double?>()          // the key "price", from the name of the property
 * val name = ColumnKey.of<String?>("name")
 * df[row, price]                          // Double?
 * df[price].toList()                      // List<Double?>
 * ```
 * A value of another class than [type] is converted when it is a number and [type] another number class (the readers
 * may infer Long where Int is wanted); any other mismatch fails with an [IllegalStateException] naming the column.
 *
 * @param C the type of the column keys of the data frames read
 * @param T the type of the values, nullable if the column may hold nulls
 * @author Luc Girardin
 */
class ColumnKey<C, out T>(val key: C, val type: KClass<*>) {
    private val code = typeCode(type)

    override fun equals(other: Any?): Boolean = other is ColumnKey<*, *> && other.key == key && other.type == type
    override fun hashCode(): Int = key.hashCode() * 31 + type.hashCode()
    override fun toString(): String = "$key: ${type.simpleName}"

    /** The value of the cell, converted to [T]. */
    @Suppress("UNCHECKED_CAST")
    fun cast(value: Any?): T =
        // small, so that it is inlined where a cell is read (and its box then often dropped); converting apart
        if (value == null || isOfType(value, type, code)) value as T else converted(value)

    @Suppress("UNCHECKED_CAST")
    private fun converted(value: Any): T {
        if (value is Number) {
            val converted: Any? = when (type) {
                Double::class -> value.toDouble()
                Float::class -> value.toFloat()
                Long::class -> value.toLong()
                Int::class -> value.toInt()
                Short::class -> value.toShort()
                Byte::class -> value.toByte()
                else -> null
            }
            if (converted != null) return converted as T
        }
        throw IllegalStateException("Column $key holds ${value::class.simpleName} ($value), not ${type.simpleName}")
    }

    companion object {
        /** The key of the column [key], of values of the class [T]. */
        inline fun <C, reified T> of(key: C): ColumnKey<C, T> = ColumnKey(key, T::class)
    }
}

/** A [ColumnKey] for the column named as the property: `val price by column<Double?>()`. */
inline fun <reified T> column(): ReadOnlyProperty<Any?, ColumnKey<String, T>> {
    var cached: ColumnKey<String, T>? = null
    return ReadOnlyProperty { _, property -> cached ?: ColumnKey<String, T>(property.name, T::class).also { cached = it } }
}

/** The value of the cell, as [DataFrame.getValueAt]. */
operator fun <R, C, V> DataFrame<R, C, V>.get(row: R, column: C): V = getValueAt(row, column)

/** The value of the cell, of the type of the [column]. */
operator fun <R, C, T> DataFrame<R, C, *>.get(row: R, column: ColumnKey<C, T>): T = column.cast(getValueAt(row, column.key))

/** The values of the [column], by row (a view: the values are read when asked). */
operator fun <R, C, T> DataFrame<R, C, *>.get(column: ColumnKey<C, T>): TypedColumn<R, T> = TypedColumn(this, column)

/** Whether the data frame has the column (its key, whatever the type). */
operator fun <C> DataFrame<*, C, *>.contains(column: ColumnKey<C, *>): Boolean = columnIndex.contains(column.key)

/** The [ColumnKey] of a column of the data frame, with the type that it declares. */
fun <C> DataFrame<*, C, *>.columnKey(column: C): ColumnKey<C, Any?> = ColumnKey(column, getColumnClass(column))

/**
 * The values of a column of a data frame, read with their type [T].
 *
 * @author Luc Girardin
 */
class TypedColumn<R, out T>(val dataFrame: DataFrame<R, *, *>, val column: ColumnKey<*, T>) : Iterable<T> {
    @Suppress("UNCHECKED_CAST")
    private val frame get() = dataFrame as DataFrame<R, Any?, Any?>

    /** The number of rows. */
    val size: Int get() = dataFrame.rowCount

    /** The value at the [row] key. */
    operator fun get(row: R): T = column.cast(frame.getValueAt(row, column.key))

    // the values of an immutable column store, resolved once
    @Suppress("UNCHECKED_CAST")
    private val slice: ColumnSlice? by sharedLazy {
        if (dataFrame is ColumnStoreDataFrame<*, *>) (dataFrame as ColumnStoreDataFrame<*, Any?>).columnSlice(column.key) else null
    }

    /** The value at the row at the [address] (from 0 until [size]). */
    fun at(address: Int): T {
        val s = slice
        return if (s != null) column.cast(s[address]) else get(dataFrame.getRowKey(address))
    }

    /** The number at the row at the [address] as a double, NaN if null or not a number: unboxed from a column store. */
    fun getDouble(address: Int): Double {
        val s = slice
        if (s != null) {
            val c = s.column
            if (c is DoubleColumn) return if (c.isNull(address)) Double.NaN else c.values[address]
            if (c is IntColumn) return if (c.isNull(address)) Double.NaN else c.values[address].toDouble()
        }
        return (at(address) as? Number)?.toDouble() ?: Double.NaN
    }

    /** The integer at the row at the [address], [nullValue] if null: unboxed from a column store. */
    fun getInt(address: Int, nullValue: Int = 0): Int {
        val c = slice?.column
        if (c is IntColumn) return if (c.isNull(address)) nullValue else c.values[address]
        return (at(address) as? Number)?.toInt() ?: nullValue
    }

    override fun iterator(): Iterator<T> = dataFrame.rows().asSequence().map { get(it) }.iterator()

    override fun toString(): String = "TypedColumn(${column.key}, $size rows)"
}

/** The values of a numeric column as doubles, null as NaN (for drawing and statistics). */
fun TypedColumn<*, Number?>.toDoubleArray(): DoubleArray {
    @Suppress("UNCHECKED_CAST")
    val df = dataFrame as DataFrame<*, Any?, *>
    val into = DoubleArray(size)
    df.readColumnAsDoubles(column.key, 0, size, into)
    return into
}

/**
 * A row of a data frame, to read its cells by column (after Kotlin DataFrame's `DataRow`): `df.filter { it[price]!! > 3 }`.
 *
 * The operations that go through every row (`add`, `filter`) give each its [position] and a [RowReader] they share:
 * the row then reads its cells from the columns of the data frame found once for all the rows, by address, rather than
 * through their keys.
 *
 * @author Luc Girardin
 */
class DataRow<R, C> internal constructor(
    val dataFrame: DataFrame<R, C, *>,
    private val rowKey: Any?,
    private val position: Int,
    private val reader: RowReader<C>?,
) {
    constructor(dataFrame: DataFrame<R, C, *>, key: R) : this(dataFrame, key, -1, null)

    /** The key of the row (looked up from its [position] when the operation gave none: rows are numbered most often). */
    @Suppress("UNCHECKED_CAST")
    val key: R get() = if (rowKey === NO_KEY) dataFrame.getRowKey(position) else rowKey as R

    /** The position of the row in the data frame (from 0). */
    val index: Int get() = if (reader != null) position else dataFrame.getRowAddress(key)

    /** The value of the row in the [column]. */
    operator fun get(column: C): Any? {
        val slot = reader?.slot(column) ?: -1
        return if (slot < 0) dataFrame.getValueAt(key, column) else reader!!.value(slot, position)
    }

    /** The number of the [column] as a double, NaN if null or not a number, without boxing from a column store. */
    fun double(column: C): Double {
        val slot = reader?.slot(column) ?: -1
        return if (slot < 0) dataFrame.getDouble(key, column) else reader!!.double(slot, position)
    }

    /** The integer of the [column], [nullValue] if null, without boxing from a column store. */
    fun int(column: C, nullValue: Int = 0): Int {
        val slot = reader?.slot(column) ?: -1
        return if (slot < 0) dataFrame.getInt(key, column, nullValue) else reader!!.int(slot, position, nullValue)
    }

    /** The value of the row in the [column], of its type. */
    @Suppress("UNCHECKED_CAST")
    operator fun <T> get(column: ColumnKey<C, T>): T {
        val slot = reader?.slot(column.key) ?: -1
        if (slot < 0) return column.cast(dataFrame.getValueAt(key, column.key))
        val value = reader!!.value(slot, position)
        // a column held unboxed holds values of its class only: no need to look at them
        return if (reader.isExactly(slot, column.type)) value as T else column.cast(value)
    }

    override fun toString(): String = dataFrame.columns().joinToString(", ", "[", "]") { "$it=${get(it)}" }

    internal companion object {
        /** The key of a row not given, to look up from its position. */
        val NO_KEY = Any()
    }
}

/**
 * The columns of a data frame that its rows read while an operation goes through all of them ([DataRow]): each column
 * found the first time a row reads it, as a [ColumnSlice] (if the data frame gives one), then read by address. For one
 * operation, on one thread; the columns read as they were then.
 *
 * @author Luc Girardin
 */
internal class RowReader<C>(private val dataFrame: DataFrame<*, C, *>) {
    private var keys = arrayOfNulls<Any?>(4)
    private var slices = arrayOfNulls<ColumnSlice?>(4)
    private var size = 0
    // the slot looked for next: the rows read their columns in the same order, one row after the other
    private var next = 0

    /** The slot of the [column], -1 if the data frame gives no slice of it (then read through its key). */
    fun slot(column: C): Int {
        val guess = next
        if (guess < size && keys[guess] === column) return found(guess)
        // the same few keys, the same instances most of the time
        for (i in 0 until size) if (keys[i] === column) return found(i)
        for (i in 0 until size) if (keys[i] == column) return found(i)
        if (size == keys.size) {
            keys = keys.copyOf(size * 2)
            slices = slices.copyOf(size * 2)
        }
        keys[size] = column
        slices[size] = if (dataFrame.columnIndex.contains(column)) dataFrame.columnSlice(column) else null
        return found(size++)
    }

    private fun found(slot: Int): Int {
        next = if (slot + 1 == size) 0 else slot + 1
        return if (slices[slot] == null) -1 else slot
    }

    fun value(slot: Int, position: Int): Any? = slices[slot]!![position]

    fun double(slot: Int, position: Int): Double {
        val slice = slices[slot]!!
        val a = slice.address(position)
        if (a < 0) return Double.NaN
        return when (val c = slice.column) {
            is DoubleColumn -> if (c.isNull(a)) Double.NaN else c.values[a]
            is IntColumn -> if (c.isNull(a)) Double.NaN else c.values[a].toDouble()
            is LongColumn -> if (c.isNull(a)) Double.NaN else c.values[a].toDouble()
            else -> (c[a] as? Number)?.toDouble() ?: Double.NaN
        }
    }

    fun int(slot: Int, position: Int, nullValue: Int): Int {
        val slice = slices[slot]!!
        val a = slice.address(position)
        if (a < 0) return nullValue
        return when (val c = slice.column) {
            is IntColumn -> if (c.isNull(a)) nullValue else c.values[a]
            else -> (c[a] as? Number)?.toInt() ?: nullValue
        }
    }

    // for each slot, the class (the instance a ColumnKey holds) found to be that of all its values, and one found not
    private var exact = arrayOfNulls<KClass<*>?>(4)
    private var notExact = arrayOfNulls<KClass<*>?>(4)

    /** Whether the column of the [slot] holds unboxed values of the class [type] only. */
    fun isExactly(slot: Int, type: KClass<*>): Boolean {
        if (exact.size <= slot) {
            exact = exact.copyOf(keys.size)
            notExact = notExact.copyOf(keys.size)
        }
        if (exact[slot] === type) return true
        if (notExact[slot] === type) return false
        val c = slices[slot]!!.column
        val result = (c is DoubleColumn || c is IntColumn || c is LongColumn || c is BooleanColumn || c is DictionaryColumn<*>) &&
            c.type == type && !numbersAlike
        if (result) exact[slot] = type else notExact[slot] = type
        return result
    }
}

/** The rows of the data frame as [DataRow]s, in order. */
fun <R, C> DataFrame<R, C, *>.dataRows(): Sequence<DataRow<R, C>> = rows().asSequence().map { DataRow(this, it) }

/** Calls [action] for every row, in order. */
inline fun <R, C> DataFrame<R, C, *>.forEachRow(action: (DataRow<R, C>) -> Unit) {
    for (row in rows()) action(DataRow(this, row))
}

/**
 * The number of the cell as a double, NaN if null or not a number: read without boxing from a column store (its
 * [DoubleColumn] or [IntColumn]), else from [DataFrame.getValueAt]. The way to read many numbers one by one.
 */
fun <R, C> DataFrame<R, C, *>.getDouble(row: R, column: C): Double {
    val store = when (this) {
        is ColumnStoreDataFrame<*, *> -> this
        is MutableColumnStoreDataFrame<*, *> -> store
        else -> null
    }
    if (store != null) {
        @Suppress("UNCHECKED_CAST")
        val s = store as ColumnStoreDataFrame<R, C>
        val address = s.rowIndex.getAddress(row)
        val c = s.dataColumn(column)
        if (address >= 0) {
            if (c is DoubleColumn) return if (c.isNull(address)) Double.NaN else c.values[address]
            if (c is IntColumn) return if (c.isNull(address)) Double.NaN else c.values[address].toDouble()
            if (c is LongColumn) return if (c.isNull(address)) Double.NaN else c.values[address].toDouble()
        }
    }
    return (getValueAt(row, column) as? Number)?.toDouble() ?: Double.NaN
}

/** The integer of the cell, [nullValue] if null or not a number: read without boxing from a column store. */
fun <R, C> DataFrame<R, C, *>.getInt(row: R, column: C, nullValue: Int = 0): Int {
    val store = when (this) {
        is ColumnStoreDataFrame<*, *> -> this
        is MutableColumnStoreDataFrame<*, *> -> store
        else -> null
    }
    if (store != null) {
        @Suppress("UNCHECKED_CAST")
        val s = store as ColumnStoreDataFrame<R, C>
        val address = s.rowIndex.getAddress(row)
        val c = s.dataColumn(column)
        if (address >= 0 && c is IntColumn) return if (c.isNull(address)) nullValue else c.values[address]
    }
    return (getValueAt(row, column) as? Number)?.toInt() ?: nullValue
}
