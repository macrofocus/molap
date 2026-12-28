/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.reflect.KClass
import org.molap.platform.sharedLazy

/**
 * The values of a column held in memory, by position (from 0 until [size]), for a [ColumnStoreDataFrame] (after Kotlin
 * DataFrame's `DataColumn`). The numbers and booleans are held unboxed, their nulls in a [NullMask]; the strings in a
 * dictionary (each distinct value once, a code per row), as in the Parquet files.
 *
 * Immutable: built by a [DataColumnBuilder] or the `*ColumnOf` functions.
 *
 * @author Luc Girardin
 */
sealed class DataColumn<out T> {
    /** The class of the values (not null). */
    abstract val type: KClass<*>
    /** The number of values. */
    abstract val size: Int

    /** The value at the [index], null if missing. */
    abstract operator fun get(index: Int): T

    /** Whether the value at the [index] is null. */
    abstract fun isNull(index: Int): Boolean

    /** The values at the [addresses], in their order, null where an address is -1. */
    abstract fun slice(addresses: IntArray): DataColumn<T>

    /** Copies the values [from] until [to] into [into], from [offset]. */
    open fun copyInto(from: Int, to: Int, into: Array<Any?>, offset: Int = 0) {
        for (i in from until to) into[offset + i - from] = get(i)
    }

    /**
     * Copies the values [from] until [to] into [into] as doubles, from [offset], null as NaN. False if the values are
     * not numbers.
     */
    open fun copyDoubles(from: Int, to: Int, into: DoubleArray, offset: Int = 0): Boolean = false

    /** The values in a list. */
    fun toList(): List<T> = List(size) { get(it) }

    /**
     * The count, sum, smallest and largest of the numbers of the column, null if not numbers: computed when first
     * asked, then kept (the column is immutable), as Kotlin DataFrame keeps the statistics of its columns.
     */
    internal val statistics: NumberStatistics? get() = keptStatistics.value

    private val keptStatistics = sharedLazy { NumberStatistics.of(ColumnSlice(this, null)) }

    /**
     * The sum of the numbers of the column, null if not numbers: that of [statistics] once computed; else, for doubles
     * without nulls, the sum alone (the same bits, in the same chunks and lanes; a quarter of the time on the M1, the
     * comparisons of the smallest and largest left out), kept as [statistics].
     */
    internal val sum: Double?
        get() = if (keptStatistics.isInitialized() || this !is DoubleColumn || nulls != null) statistics?.sum else keptSum.value

    private val keptSum = sharedLazy { (this as DoubleColumn).values.let { v -> sumOfDoubles(v) } }

    /** Those of its finite numbers (NaN and infinities left out), null if not numbers: kept as [statistics]. */
    internal val finiteStatistics: NumberStatistics? by sharedLazy { NumberStatistics.finite(ColumnSlice(this, null)) }

    /** Whether a value of the column is null (computed when first asked, then kept: the column is immutable). */
    val hasNulls: Boolean by sharedLazy { (0 until size).any { isNull(it) } }

    override fun toString(): String = "${this::class.simpleName}<${type.simpleName}>(${(0 until minOf(size, 10)).joinToString { get(it).toString() }}${if (size > 10) ", …" else ""})"
}

/**
 * The positions of the nulls of a column: a bit per row.
 *
 * @author Luc Girardin
 */
class NullMask private constructor(private val bits: LongArray) {
    /** Whether the value at the [index] is null. */
    operator fun get(index: Int): Boolean = (bits[index ushr 6] ushr (index and 63)) and 1L != 0L

    /** The mask of the values at the [addresses], in their order, -1 for a null; null if none of them is null. */
    fun slice(addresses: IntArray): NullMask? = of(addresses.size) { val a = addresses[it]; a < 0 || get(a) }

    companion object {
        /** The mask of the rows for which [isNull] is true, or null if there are none. */
        inline fun of(size: Int, isNull: (Int) -> Boolean): NullMask? {
            var bits: LongArray? = null
            for (i in 0 until size) {
                if (isNull(i)) {
                    if (bits == null) bits = LongArray((size + 63) ushr 6)
                    bits[i ushr 6] = bits[i ushr 6] or (1L shl (i and 63))
                }
            }
            return bits?.let { create(it) }
        }

        @PublishedApi
        internal fun create(bits: LongArray) = NullMask(bits)

        /** The mask of the values at the [addresses] of a column of the mask [nulls] (-1: null). */
        internal fun slice(nulls: NullMask?, addresses: IntArray): NullMask? =
            nulls?.slice(addresses) ?: of(addresses.size) { addresses[it] < 0 }
    }
}

/**
 * Doubles held in a primitive array, with those that are null marked in [nulls] (null: none is).
 *
 * @author Luc Girardin
 */
class DoubleColumn(val values: DoubleArray, val nulls: NullMask? = null) : DataColumn<Double?>() {
    override val type: KClass<*> get() = Double::class
    override val size: Int get() = values.size
    override fun get(index: Int): Double? = if (isNull(index)) null else values[index]
    override fun isNull(index: Int): Boolean = nulls != null && nulls[index]
    override fun slice(addresses: IntArray): DoubleColumn {
        val out = DoubleArray(addresses.size)
        val outside = gather(addresses, out.size) { i, a -> out[i] = values[a] }
        return DoubleColumn(out, if (nulls == null && !outside) null else NullMask.slice(nulls, addresses))
    }

    override fun copyDoubles(from: Int, to: Int, into: DoubleArray, offset: Int): Boolean {
        values.copyInto(into, offset, from, to)
        if (nulls != null) for (i in from until to) if (nulls[i]) into[offset + i - from] = Double.NaN
        return true
    }
}

/**
 * Integers held in a primitive array, with those that are null marked in [nulls] (null: none is).
 *
 * @author Luc Girardin
 */
class IntColumn(val values: IntArray, val nulls: NullMask? = null) : DataColumn<Int?>() {
    override val type: KClass<*> get() = Int::class
    override val size: Int get() = values.size
    override fun get(index: Int): Int? = if (isNull(index)) null else values[index]
    override fun isNull(index: Int): Boolean = nulls != null && nulls[index]
    override fun slice(addresses: IntArray): IntColumn {
        val out = IntArray(addresses.size)
        val outside = gather(addresses, out.size) { i, a -> out[i] = values[a] }
        return IntColumn(out, if (nulls == null && !outside) null else NullMask.slice(nulls, addresses))
    }

    override fun copyDoubles(from: Int, to: Int, into: DoubleArray, offset: Int): Boolean {
        for (i in from until to) into[offset + i - from] = if (isNull(i)) Double.NaN else values[i].toDouble()
        return true
    }
}

/**
 * Longs held in a primitive array, with those that are null marked in [nulls] (null: none is).
 *
 * @author Luc Girardin
 */
class LongColumn(val values: LongArray, val nulls: NullMask? = null) : DataColumn<Long?>() {
    override val type: KClass<*> get() = Long::class
    override val size: Int get() = values.size
    override fun get(index: Int): Long? = if (isNull(index)) null else values[index]
    override fun isNull(index: Int): Boolean = nulls != null && nulls[index]
    override fun slice(addresses: IntArray): LongColumn {
        val out = LongArray(addresses.size)
        val outside = gather(addresses, out.size) { i, a -> out[i] = values[a] }
        return LongColumn(out, if (nulls == null && !outside) null else NullMask.slice(nulls, addresses))
    }

    override fun copyDoubles(from: Int, to: Int, into: DoubleArray, offset: Int): Boolean {
        for (i in from until to) into[offset + i - from] = if (isNull(i)) Double.NaN else values[i].toDouble()
        return true
    }
}

/**
 * Booleans held in a primitive array, with those that are null marked in [nulls] (null: none is).
 *
 * @author Luc Girardin
 */
class BooleanColumn(val values: BooleanArray, val nulls: NullMask? = null) : DataColumn<Boolean?>() {
    override val type: KClass<*> get() = Boolean::class
    override val size: Int get() = values.size
    override fun get(index: Int): Boolean? = if (isNull(index)) null else values[index]
    override fun isNull(index: Int): Boolean = nulls != null && nulls[index]
    override fun slice(addresses: IntArray): BooleanColumn {
        val out = BooleanArray(addresses.size)
        val outside = gather(addresses, out.size) { i, a -> out[i] = values[a] }
        return BooleanColumn(out, if (nulls == null && !outside) null else NullMask.slice(nulls, addresses))
    }
}

/**
 * Values held once each in the [dictionary], a [codes] per row (its position in the dictionary, -1 for null): for
 * columns of few distinct values, strings mostly.
 *
 * @author Luc Girardin
 */
class DictionaryColumn<T>(val codes: IntArray, val dictionary: List<T>, override val type: KClass<*>) : DataColumn<T?>() {
    override val size: Int get() = codes.size
    override fun get(index: Int): T? = codes[index].let { if (it < 0) null else dictionary[it] }
    override fun isNull(index: Int): Boolean = codes[index] < 0
    override fun slice(addresses: IntArray): DictionaryColumn<T> {
        val out = IntArray(addresses.size)
        if (gather(addresses, out.size) { i, a -> out[i] = codes[a] }) for (i in out.indices) if (addresses[i] < 0) out[i] = -1
        return DictionaryColumn(out, dictionary, type)
    }
}

/**
 * Any values, boxed.
 *
 * @author Luc Girardin
 */
class ObjectColumn<T>(internal val values: Array<Any?>, override val type: KClass<*>) : DataColumn<T?>() {
    override val size: Int get() = values.size
    @Suppress("UNCHECKED_CAST")
    override fun get(index: Int): T? = values[index] as T?
    override fun isNull(index: Int): Boolean = values[index] == null
    override fun slice(addresses: IntArray) = ObjectColumn<T>(Array(addresses.size) { val a = addresses[it]; if (a < 0) null else values[a] }, type)
    override fun copyInto(from: Int, to: Int, into: Array<Any?>, offset: Int) {
        values.copyInto(into, offset, from, to)
    }

    override fun copyDoubles(from: Int, to: Int, into: DoubleArray, offset: Int): Boolean {
        if (type != Double::class && type != Float::class && type != Number::class && type != Short::class && type != Byte::class) return false
        for (i in from until to) into[offset + i - from] = (values[i] as Number?)?.toDouble() ?: Double.NaN
        return true
    }
}

/**
 * Builds a [DataColumn] of values of the [type], appended one by one: Double, Int, Long and Boolean unboxed, String in
 * a dictionary if at most half of the values are distinct (else boxed), anything else boxed. A number of another
 * class than [type] is converted; any other value of another class fails, or, if [lenient], is kept as it is (the
 * column then held boxed, still declared of the [type]).
 *
 * @author Luc Girardin
 */
class DataColumnBuilder(val type: KClass<*>, initialCapacity: Int = 16, private val lenient: Boolean = false) {
    private val typeCode = typeCode(type)
    private var size = 0
    private var doubles: DoubleArray? = null
    private var ints: IntArray? = null
    private var longs: LongArray? = null
    private var booleans: BooleanArray? = null
    private var objects: Array<Any?>? = null
    private var nulls: BooleanArray? = null
    private var hasNull = false

    init {
        when (type) {
            Double::class -> doubles = DoubleArray(initialCapacity)
            Int::class -> ints = IntArray(initialCapacity)
            Long::class -> longs = LongArray(initialCapacity)
            Boolean::class -> booleans = BooleanArray(initialCapacity)
            else -> objects = arrayOfNulls(initialCapacity)
        }
        if (objects == null) nulls = BooleanArray(initialCapacity)
    }

    /** The number of values added. */
    val count: Int get() = size

    private fun capacity(): Int = doubles?.size ?: ints?.size ?: longs?.size ?: booleans?.size ?: objects!!.size

    private fun copyArrays() {
        doubles = doubles?.copyOf()
        ints = ints?.copyOf()
        longs = longs?.copyOf()
        booleans = booleans?.copyOf()
        objects = objects?.copyOf()
        handedOver = false
    }

    private fun grow() {
        handedOver = false
        val n = maxOf(16, capacity() * 2)
        doubles = doubles?.copyOf(n)
        ints = ints?.copyOf(n)
        longs = longs?.copyOf(n)
        booleans = booleans?.copyOf(n)
        objects = objects?.copyOf(n)
        nulls = nulls?.copyOf(n)
    }

    /** Adds a [value], null if it is missing. */
    fun add(value: Any?): DataColumnBuilder {
        if (size == capacity()) grow() else if (handedOver) copyArrays()
        if (value == null) {
            hasNull = true
            nulls?.set(size, true)
            size++
            return this
        }
        val fits = if (booleans != null) value is Boolean else if (objects == null) value is Number else isOfType(value, type, typeCode)
        if (!fits) {
            if (!lenient) mismatch(value)
            box()
            // held as they are, whatever the class of the column (no dictionary of strings then)
            boxedForMismatch = true
        }
        when {
            doubles != null -> doubles!![size] = (value as Number).toDouble()
            ints != null -> ints!![size] = (value as Number).toInt()
            longs != null -> longs!![size] = (value as Number).toLong()
            booleans != null -> booleans!![size] = value as Boolean
            else -> objects!![size] = value
        }
        size++
        return this
    }

    /** Adds all the [values]. */
    fun addAll(values: Iterable<Any?>): DataColumnBuilder {
        for (value in values) add(value)
        return this
    }

    /** Moves the values appended so far to boxed storage (a value of another class met), if not already. */
    private fun box() {
        if (objects != null) return
        val flags = nulls!!
        val n = capacity()
        objects = arrayOfNulls<Any?>(n).also { boxed ->
            for (i in 0 until size) {
                if (!flags[i]) boxed[i] = doubles?.get(i) ?: ints?.get(i) ?: longs?.get(i) ?: booleans!![i]
            }
        }
        doubles = null
        ints = null
        longs = null
        booleans = null
        nulls = null
        boxedForMismatch = true
    }

    private var boxedForMismatch = false

    private fun mismatch(value: Any): Nothing =
        throw IllegalArgumentException("${value::class.simpleName} ($value) in a column of ${type.simpleName}")

    /**
     * The column of the values added. The arrays filled to their capacity are handed to the column rather than copied;
     * values added after are added to copies.
     */
    fun build(): DataColumn<Any?> {
        val n = size
        val mask = if (hasNull) nulls?.let { flags -> flagMask(flags) } else null
        handedOver = true
        doubles?.let { return DoubleColumn(if (it.size == n) it else it.copyOf(n), mask) }
        ints?.let { return IntColumn(if (it.size == n) it else it.copyOf(n), mask) }
        longs?.let { return LongColumn(if (it.size == n) it else it.copyOf(n), mask) }
        booleans?.let { return BooleanColumn(if (it.size == n) it else it.copyOf(n), mask) }
        val values = objects!!.let { if (it.size == n) it else it.copyOf(n) }
        if (boxedForMismatch) return ObjectColumn(values, type)
        if (typeCode == 1) {
            // strings in a dictionary, unless more than half of them are distinct
            if (ParallelGroups.worth(n)) return dictionaryInChunks(values, n, type)
            val codes = IntArray(n)
            val dictionary = StringDictionary()
            for (i in 0 until n) {
                val value = values[i] as String?
                codes[i] = if (value == null) -1 else dictionary.code(value)
                if (dictionary.size > n / 2 + 1) return ObjectColumn(values, type)
            }
            return DictionaryColumn(codes, dictionary.values, type)
        }
        return ObjectColumn(values, type)
    }

    // whether build() gave its arrays to a column: copied before adding to them
    private var handedOver = false
}

/**
 * The strings [values] (n of them, nulls among them) in a dictionary as [DataColumnBuilder.build] makes it, coded in
 * chunks (in parallel where [overChunks] is): each chunk in a dictionary of its own, the dictionaries merged in the order
 * of the chunks (the values of each in the order they first appear in it: in all, the order they first appear), then
 * each chunk's codes made those of the merged one. An [ObjectColumn] if more than half of them are distinct.
 */
private fun dictionaryInChunks(values: Array<Any?>, n: Int, type: KClass<*>): DataColumn<Any?> {
    val codes = IntArray(n)
    val chunks = ParallelGroups.chunks(n)
    val locals = overChunks(n, chunks) { _, from, to ->
        val dictionary = StringDictionary()
        for (i in from until to) {
            val value = values[i] as String?
            codes[i] = if (value == null) -1 else dictionary.code(value)
        }
        dictionary
    }
    val merged = StringDictionary()
    val remaps = Array(chunks) { c -> val local = locals[c].values; IntArray(local.size) { merged.code(local[it]) } }
    if (merged.size > n / 2 + 1) return ObjectColumn(values, type)
    overChunks(n, chunks) { c, from, to ->
        val remap = remaps[c]
        for (i in from until to) { val code = codes[i]; if (code >= 0) codes[i] = remap[code] }
    }
    return DictionaryColumn(codes, merged.values, type)
}

/** A column of the [values], of the class [T] (unboxed or in a dictionary when it can). */
inline fun <reified T> dataColumnOf(vararg values: T?): DataColumn<T?> {
    @Suppress("UNCHECKED_CAST")
    return DataColumnBuilder(T::class, values.size).addAll(values.asList()).build() as DataColumn<T?>
}

/** A column of the [values], of the class [type]. */
fun dataColumnOf(type: KClass<*>, values: Iterable<Any?>): DataColumn<Any?> =
    stringColumnOf(type, values) ?: DataColumnBuilder(type, (values as? Collection<*>)?.size ?: 16).addAll(values).build()

/**
 * The column of many strings held in a collection, copied at once and coded in chunks, not added one after the other to a
 * [DataColumnBuilder]: the same column. Null if [type] is not String, for few [values], or if one of them is not a string
 * (the builder then tells which).
 */
private fun stringColumnOf(type: KClass<*>, values: Iterable<Any?>): DataColumn<Any?>? {
    if (type != String::class || values !is Collection<*> || !ParallelGroups.worth(values.size)) return null
    val array: Array<Any?> = values.toTypedArray()
    val n = array.size
    if (n == 0 || !overChunks(n, doubleChunks(n)) { _, from, to -> stringsOrNull(array, from, to) }.all { it }) return null
    return dictionaryInChunks(array, n, type)
}

private fun stringsOrNull(values: Array<Any?>, from: Int, to: Int): Boolean {
    for (i in from until to) { val value = values[i]; if (value != null && value !is String) return false }
    return true
}

/** A column of the [values], of the class [type]: those of a column read, say ([readValues]). */
fun dataColumnOf(type: KClass<*>, values: Array<out Any?>): DataColumn<Any?> = dataColumnOf(type, values.asList())

/** A column of these doubles, none of them null. */
fun doubleColumnOf(vararg values: Double): DoubleColumn = DoubleColumn(doubleArrayOf(*values))
/** A column of these integers, none of them null. */
fun intColumnOf(vararg values: Int): IntColumn = IntColumn(intArrayOf(*values))
/** A column of these longs, none of them null. */
fun longColumnOf(vararg values: Long): LongColumn = LongColumn(longArrayOf(*values))

/**
 * The class [type] as a code for [isOfType], computed once: comparing classes (`X::class`) at every cell goes through
 * reflection on the JVM, as does KClass.isInstance, many times slower than `is`.
 */
@PublishedApi
internal fun typeCode(type: KClass<*>): Int = when (type) {
    Any::class -> 0
    String::class -> 1
    Double::class -> 2
    Int::class -> 3
    Long::class -> 4
    Boolean::class -> 5
    Float::class -> 6
    else -> -1
}

/** Whether the [value] is of the class [type], of the [code] given by [typeCode]: by `is` for the common classes. */
@PublishedApi
internal fun isOfType(value: Any, type: KClass<*>, code: Int): Boolean = when (code) {
    0 -> true
    1 -> value is String
    2 -> value is Double
    3 -> isInt(value)
    4 -> value is Long
    5 -> value is Boolean
    6 -> value is Float
    else -> type.isInstance(value)
}

/**
 * Whether the classes of numbers are not told apart at run time: in JavaScript an Int, a Double and a Float are the
 * same number (1.5 `is Int`, 1 `is Double`), unlike on the JVM and in Wasm.
 */
internal val numbersAlike: Boolean = isAnInt(1.5)

private fun isAnInt(value: Any): Boolean = value is Int

/**
 * Whether the [value] is an Int: where the classes of numbers are not told apart ([numbersAlike]), a number with the
 * value of an Int (neither 1.5, 3e9 nor NaN), as its `::class` there.
 */
internal fun isInt(value: Any): Boolean = value is Int && (!numbersAlike || value.toDouble().let { it == it.toInt().toDouble() })

/**
 * The [count], [sum], [min] and [max] of numbers (min and max null if none, NaN if one is).
 *
 * @author Luc Girardin
 */
internal class NumberStatistics(val count: Int, val sum: Double, val min: Double?, val max: Double?) {
    companion object {
        fun of(slice: ColumnSlice): NumberStatistics? {
            val c = slice.column
            if (slice.addresses == null && c is DoubleColumn && c.nulls == null) return ofDoubles(c.values)
            if (reductionsInBlocks && (c is DoubleColumn || c is IntColumn || c is LongColumn)) return inBlocks(slice, finiteOnly = false)
            var count = 0
            var sum = 0.0
            var min = Double.POSITIVE_INFINITY
            var max = Double.NEGATIVE_INFINITY
            var nan = false
            val numbers = slice.forEachDouble { _, v ->
                count++
                sum += v
                if (v < min) min = v
                if (v > max) max = v
                if (v.isNaN()) nan = true
            }
            if (!numbers) return null
            return when {
                count == 0 -> NumberStatistics(0, 0.0, null, null)
                nan -> NumberStatistics(count, sum, Double.NaN, Double.NaN)
                else -> NumberStatistics(count, sum, min, max)
            }
        }

        /**
         * Those of [values] (no nulls), in chunks (in parallel where [overChunks] is), each summed in four lanes: the
         * same sum for the same number of values, which may differ in its last bits from that added one after the other.
         */
        fun ofDoubles(values: DoubleArray): NumberStatistics {
            val n = values.size
            if (n == 0) return NumberStatistics(0, 0.0, null, null)
            val parts = overChunks(n, doubleChunks(n)) { _, from, to -> statisticsOfLanes(values, from, to) }
            var sum = 0.0
            var min = Double.POSITIVE_INFINITY
            var max = Double.NEGATIVE_INFINITY
            var nan = false
            for (p in parts) {
                sum += p[0]
                if (p[1] < min) min = p[1]
                if (p[2] > max) max = p[2]
                nan = nan || p[3] != 0.0
            }
            return if (nan) NumberStatistics(n, sum, Double.NaN, Double.NaN) else NumberStatistics(n, sum, min, max)
        }

        /** Those of the finite numbers of the [slice] (NaN and infinities left out), null if not numbers. */
        fun finite(slice: ColumnSlice): NumberStatistics? {
            val c = slice.column
            if (reductionsInBlocks && (c is DoubleColumn || c is IntColumn || c is LongColumn)) return inBlocks(slice, finiteOnly = true)
            val finite = FiniteStatistics()
            return if (slice.forEachDouble { _, v -> finite.add(v) }) finite.build() else null
        }

        /**
         * Those of the numbers of the [slice] (of doubles, ints or longs; with [finiteOnly], of its finite numbers), read
         * in blocks ([numbersInBlocks]), in chunks (in parallel where [overChunks] is), each block summed in four lanes
         * ([sumOfLanes]): the same sum for the same rows, which may differ in its last bits from that added one after the
         * other (not for ints: their sums are whole numbers, exact as doubles up to 2^53, in any order).
         */
        fun inBlocks(slice: ColumnSlice, finiteOnly: Boolean): NumberStatistics {
            val n = slice.size
            if (n == 0) return NumberStatistics(0, 0.0, null, null)
            val parts = overChunks(n, doubleChunks(n)) { _, from, to ->
                val buffer = DoubleArray(minOf(NUMBER_BLOCK, to - from))
                var count = 0
                var sum = 0.0
                var min = Double.POSITIVE_INFINITY
                var max = Double.NEGATIVE_INFINITY
                var nan = false
                slice.numbersInBlocks(from, to, buffer, finiteOnly) { k ->
                    count += k
                    // the sum, smallest and largest of the block in one pass ([statisticsOfLanes])
                    val block = statisticsOfLanes(buffer, 0, k)
                    sum += block[0]
                    if (block[1] < min) min = block[1]
                    if (block[2] > max) max = block[2]
                    nan = nan or (block[3] != 0.0)
                }
                doubleArrayOf(count.toDouble(), sum, min, max, if (nan) 1.0 else 0.0)
            }
            var count = 0
            var sum = 0.0
            var min = Double.POSITIVE_INFINITY
            var max = Double.NEGATIVE_INFINITY
            var nan = false
            for (p in parts) {
                count += p[0].toInt()
                sum += p[1]
                if (p[2] < min) min = p[2]
                if (p[3] > max) max = p[3]
                nan = nan || p[4] != 0.0
            }
            return when {
                count == 0 -> NumberStatistics(0, 0.0, null, null)
                nan -> NumberStatistics(count, sum, Double.NaN, Double.NaN)
                else -> NumberStatistics(count, sum, min, max)
            }
        }
    }
}

/**
 * The count, sum, smallest and largest of the finite numbers [add]ed, NaN and infinities left out (they have no place
 * on an axis, a scale or a color map): min and max null if none.
 *
 * @author Luc Girardin
 */
internal class FiniteStatistics {
    private var count = 0
    private var sum = 0.0
    private var min = Double.POSITIVE_INFINITY
    private var max = Double.NEGATIVE_INFINITY

    fun add(value: Double) {
        if (!value.isFinite()) return
        count++
        sum += value
        if (value < min) min = value
        if (value > max) max = value
    }

    fun build(): NumberStatistics = if (count == 0) NumberStatistics(0, 0.0, null, null) else NumberStatistics(count, sum, min, max)
}

/**
 * Distinct strings coded in the order they first appear: an open-addressing table, no boxed codes.
 *
 * @author Luc Girardin
 */
internal class StringDictionary {
    val values = ArrayList<String>()
    val size: Int get() = values.size
    private var hashes = IntArray(16)
    // the code + 1 of the string in each slot, 0 if free
    private var table = IntArray(64)

    fun code(value: String): Int {
        val h = value.hashCode()
        var mask = table.size - 1
        var slot = mix(h) and mask
        while (true) {
            val entry = table[slot]
            if (entry == 0) break
            val code = entry - 1
            if (hashes[code] == h && values[code] == value) return code
            slot = (slot + 1) and mask
        }
        val code = values.size
        values.add(value)
        if (code == hashes.size) hashes = hashes.copyOf(code * 2)
        hashes[code] = h
        table[slot] = code + 1
        if (values.size * 2 > table.size) {
            table = IntArray(table.size * 2)
            mask = table.size - 1
            for (c in values.indices) {
                var s = mix(hashes[c]) and mask
                while (table[s] != 0) s = (s + 1) and mask
                table[s] = c + 1
            }
        }
        return code
    }

    private fun mix(h: Int): Int = (h * -0x61c88647).let { it xor (it ushr 16) }
}

/** The chunks of a pass over [n] doubles: in parallel from [ParallelGroups.minimumRows]. */
internal fun doubleChunks(n: Int): Int = if (n > 0 && ParallelGroups.worth(n)) ParallelGroups.chunks(n) else 1

/** The sum of [values], as the sum of [NumberStatistics.ofDoubles] (the same chunks and lanes, the same bits). */
internal fun sumOfDoubles(values: DoubleArray): Double {
    val n = values.size
    var sum = 0.0
    for (part in overChunks(n, doubleChunks(n)) { _, from, to -> sumOfLanes(values, from, to) }) sum += part
    return sum
}

/** The numbers a loop in lanes takes in one call, from one block to the next: a multiple of its eight lanes. */
private const val LANES_BLOCK = 1024

/**
 * Calls [block] with the bounds of each [LANES_BLOCK] numbers from [from] until [end]. The loops over a chunk of a
 * column are run so, their lanes kept from one block to the next (the same bits as in one loop): a JIT compiles a short
 * method called often within the first call or two, which every thread runs from its next block on. A loop of a whole
 * chunk stays in the code that profiles it for about ten calls, on every thread at once, each writing the same counters:
 * a sum of a million numbers took 8 ms on 4 to 48 cores of two Xeons, 1 ms on one, 0.2 ms once compiled.
 */
internal inline fun inLaneBlocks(from: Int, end: Int, block: (from: Int, to: Int) -> Unit) {
    var i = from
    while (i < end) {
        val next = if (end - i > LANES_BLOCK) i + LANES_BLOCK else end
        block(i, next)
        i = next
    }
}

/**
 * The sum of values[from until to] in eight lanes (the values of index 0, 8, 16… in one, of 1, 9, 17… in the next…),
 * added together at the end: eight additions at once rather than each waiting for the one before (four kept the
 * pipeline of a core of the M1 half idle). In blocks ([inLaneBlocks]).
 */
internal fun sumOfLanes(values: DoubleArray, from: Int, to: Int): Double {
    val lanes = DoubleArray(8)
    val end = to - (to - from) % 8
    inLaneBlocks(from, end) { a, b -> addToLanes(values, a, b, lanes) }
    for (i in end until to) lanes[0] += values[i]
    return sumOf(lanes)
}

/** The eight sums of the [lanes], added together. */
private fun sumOf(lanes: DoubleArray): Double =
    ((lanes[0] + lanes[1]) + (lanes[2] + lanes[3])) + ((lanes[4] + lanes[5]) + (lanes[6] + lanes[7]))

/** The [lanes] of [sumOfLanes] after values[from until to], a multiple of eight numbers. */
private fun addToLanes(values: DoubleArray, from: Int, to: Int, lanes: DoubleArray) {
    var s0 = lanes[0]
    var s1 = lanes[1]
    var s2 = lanes[2]
    var s3 = lanes[3]
    var s4 = lanes[4]
    var s5 = lanes[5]
    var s6 = lanes[6]
    var s7 = lanes[7]
    var i = from
    while (i < to) {
        s0 += values[i]
        s1 += values[i + 1]
        s2 += values[i + 2]
        s3 += values[i + 3]
        s4 += values[i + 4]
        s5 += values[i + 5]
        s6 += values[i + 6]
        s7 += values[i + 7]
        i += 8
    }
    lanes[0] = s0
    lanes[1] = s1
    lanes[2] = s2
    lanes[3] = s3
    lanes[4] = s4
    lanes[5] = s5
    lanes[6] = s6
    lanes[7] = s7
}

/**
 * The sum (as [sumOfLanes], to the bit, in eight lanes), smallest and largest of values[from until to] in one pass, the
 * latter in four lanes, and whether one is NaN (1.0, else 0.0). The smallest and largest by comparisons in four lanes,
 * which NaN fails (of 0.0 and -0.0, the one a lane met first): on x86 three times as fast as one chain of comparisons,
 * or as kotlin.math's min and max, which are several instructions there; by those where they are one each
 * ([minMaxInstructions]). A NaN makes the sum NaN, so the numbers are looked through for one
 * only then (a sum of NaN may also come of infinities).
 */
internal fun statisticsOfLanes(values: DoubleArray, from: Int, to: Int): DoubleArray =
    if (minMaxInstructions) statisticsByMinMax(values, from, to) else statisticsByComparisons(values, from, to)

/**
 * Whether kotlin.math's min and max of doubles are an instruction each (fmin and fmax on ARM: the JVM on aarch64), then
 * 3.6 times as fast on an M1 as comparisons in lanes ([statisticsOfLanes]).
 */
internal expect val minMaxInstructions: Boolean

/**
 * [statisticsOfLanes] by kotlin.math's min and max in four lanes: NaN propagated (the sum NaN too, then looked for), of
 * 0.0 and -0.0 the smaller -0.0. In blocks ([inLaneBlocks]).
 */
private fun statisticsByMinMax(values: DoubleArray, from: Int, to: Int): DoubleArray {
    // the sums of the eight lanes, the smallest of four, the largest of four
    val lanes = DoubleArray(16) { if (it < 8) 0.0 else if (it < 12) Double.POSITIVE_INFINITY else Double.NEGATIVE_INFINITY }
    val end = to - (to - from) % 8
    inLaneBlocks(from, end) { a, b -> lanesByMinMax(values, a, b, lanes) }
    for (i in end until to) {
        val v = values[i]
        lanes[0] += v
        lanes[8] = kotlin.math.min(lanes[8], v)
        lanes[12] = kotlin.math.max(lanes[12], v)
    }
    val sum = sumOf(lanes)
    var nan = false
    if (sum != sum) for (k in from until to) if (values[k] != values[k]) { nan = true; break }
    val lo = kotlin.math.min(kotlin.math.min(lanes[8], lanes[9]), kotlin.math.min(lanes[10], lanes[11]))
    val hi = kotlin.math.max(kotlin.math.max(lanes[12], lanes[13]), kotlin.math.max(lanes[14], lanes[15]))
    return doubleArrayOf(sum, lo, hi, if (nan) 1.0 else 0.0)
}

/** The [lanes] of [statisticsByMinMax] after values[from until to], a multiple of eight numbers. */
private fun lanesByMinMax(values: DoubleArray, from: Int, to: Int, lanes: DoubleArray) {
    var s0 = lanes[0]
    var s1 = lanes[1]
    var s2 = lanes[2]
    var s3 = lanes[3]
    var s4 = lanes[4]
    var s5 = lanes[5]
    var s6 = lanes[6]
    var s7 = lanes[7]
    var lo0 = lanes[8]
    var lo1 = lanes[9]
    var lo2 = lanes[10]
    var lo3 = lanes[11]
    var hi0 = lanes[12]
    var hi1 = lanes[13]
    var hi2 = lanes[14]
    var hi3 = lanes[15]
    var i = from
    while (i < to) {
        val a = values[i]
        val b = values[i + 1]
        val c = values[i + 2]
        val d = values[i + 3]
        val e = values[i + 4]
        val f = values[i + 5]
        val g = values[i + 6]
        val h = values[i + 7]
        s0 += a
        s1 += b
        s2 += c
        s3 += d
        s4 += e
        s5 += f
        s6 += g
        s7 += h
        lo0 = kotlin.math.min(lo0, kotlin.math.min(a, e))
        lo1 = kotlin.math.min(lo1, kotlin.math.min(b, f))
        lo2 = kotlin.math.min(lo2, kotlin.math.min(c, g))
        lo3 = kotlin.math.min(lo3, kotlin.math.min(d, h))
        hi0 = kotlin.math.max(hi0, kotlin.math.max(a, e))
        hi1 = kotlin.math.max(hi1, kotlin.math.max(b, f))
        hi2 = kotlin.math.max(hi2, kotlin.math.max(c, g))
        hi3 = kotlin.math.max(hi3, kotlin.math.max(d, h))
        i += 8
    }
    lanes[0] = s0
    lanes[1] = s1
    lanes[2] = s2
    lanes[3] = s3
    lanes[4] = s4
    lanes[5] = s5
    lanes[6] = s6
    lanes[7] = s7
    lanes[8] = lo0
    lanes[9] = lo1
    lanes[10] = lo2
    lanes[11] = lo3
    lanes[12] = hi0
    lanes[13] = hi1
    lanes[14] = hi2
    lanes[15] = hi3
}

/** [statisticsOfLanes] by comparisons. In blocks ([inLaneBlocks]). */
private fun statisticsByComparisons(values: DoubleArray, from: Int, to: Int): DoubleArray {
    // the sums of the eight lanes, the smallest of four, the largest of four
    val lanes = DoubleArray(16) { if (it < 8) 0.0 else if (it < 12) Double.POSITIVE_INFINITY else Double.NEGATIVE_INFINITY }
    val end = to - (to - from) % 8
    inLaneBlocks(from, end) { a, b -> lanesByComparisons(values, a, b, lanes) }
    for (i in end until to) {
        val v = values[i]
        lanes[0] += v
        if (v < lanes[8]) lanes[8] = v
        if (v > lanes[12]) lanes[12] = v
    }
    val sum = sumOf(lanes)
    var nan = false
    if (sum != sum) for (k in from until to) if (values[k] != values[k]) { nan = true; break }
    var lo = lanes[8]
    var hi = lanes[12]
    for (k in 1 until 4) {
        if (lanes[8 + k] < lo) lo = lanes[8 + k]
        if (lanes[12 + k] > hi) hi = lanes[12 + k]
    }
    return doubleArrayOf(sum, lo, hi, if (nan) 1.0 else 0.0)
}

/** The [lanes] of [statisticsByComparisons] after values[from until to], a multiple of eight numbers. */
private fun lanesByComparisons(values: DoubleArray, from: Int, to: Int, lanes: DoubleArray) {
    var s0 = lanes[0]
    var s1 = lanes[1]
    var s2 = lanes[2]
    var s3 = lanes[3]
    var s4 = lanes[4]
    var s5 = lanes[5]
    var s6 = lanes[6]
    var s7 = lanes[7]
    var lo0 = lanes[8]
    var lo1 = lanes[9]
    var lo2 = lanes[10]
    var lo3 = lanes[11]
    var hi0 = lanes[12]
    var hi1 = lanes[13]
    var hi2 = lanes[14]
    var hi3 = lanes[15]
    var i = from
    while (i < to) {
        val a = values[i]
        val b = values[i + 1]
        val c = values[i + 2]
        val d = values[i + 3]
        val e = values[i + 4]
        val f = values[i + 5]
        val g = values[i + 6]
        val h = values[i + 7]
        s0 += a
        s1 += b
        s2 += c
        s3 += d
        s4 += e
        s5 += f
        s6 += g
        s7 += h
        if (a < lo0) lo0 = a
        if (b < lo1) lo1 = b
        if (c < lo2) lo2 = c
        if (d < lo3) lo3 = d
        if (a > hi0) hi0 = a
        if (b > hi1) hi1 = b
        if (c > hi2) hi2 = c
        if (d > hi3) hi3 = d
        if (e < lo0) lo0 = e
        if (f < lo1) lo1 = f
        if (g < lo2) lo2 = g
        if (h < lo3) lo3 = h
        if (e > hi0) hi0 = e
        if (f > hi1) hi1 = f
        if (g > hi2) hi2 = g
        if (h > hi3) hi3 = h
        i += 8
    }
    lanes[0] = s0
    lanes[1] = s1
    lanes[2] = s2
    lanes[3] = s3
    lanes[4] = s4
    lanes[5] = s5
    lanes[6] = s6
    lanes[7] = s7
    lanes[8] = lo0
    lanes[9] = lo1
    lanes[10] = lo2
    lanes[11] = lo3
    lanes[12] = hi0
    lanes[13] = hi1
    lanes[14] = hi2
    lanes[15] = hi3
}

/**
 * The sum of the squared deviations of values[from until to] from [mean], in four lanes as [sumOfLanes]. In blocks
 * ([inLaneBlocks]).
 */
internal fun squaresOfLanes(values: DoubleArray, from: Int, to: Int, mean: Double): Double {
    val lanes = DoubleArray(4)
    val end = to - (to - from) % 4
    inLaneBlocks(from, end) { a, b -> addSquaresToLanes(values, a, b, mean, lanes) }
    for (i in end until to) { val d = values[i] - mean; lanes[0] += d * d }
    return (lanes[0] + lanes[1]) + (lanes[2] + lanes[3])
}

/** The [lanes] of [squaresOfLanes] after values[from until to], a multiple of four numbers. */
private fun addSquaresToLanes(values: DoubleArray, from: Int, to: Int, mean: Double, lanes: DoubleArray) {
    var s0 = lanes[0]
    var s1 = lanes[1]
    var s2 = lanes[2]
    var s3 = lanes[3]
    var i = from
    while (i < to) {
        val d0 = values[i] - mean
        val d1 = values[i + 1] - mean
        val d2 = values[i + 2] - mean
        val d3 = values[i + 3] - mean
        s0 += d0 * d0
        s1 += d1 * d1
        s2 += d2 * d2
        s3 += d3 * d3
        i += 4
    }
    lanes[0] = s0
    lanes[1] = s1
    lanes[2] = s2
    lanes[3] = s3
}

/**
 * Whether the reductions of numbers other than a whole column of doubles without nulls (with nulls, of a view, of ints
 * or longs) copy them in blocks to sum them in lanes ([NumberStatistics.inBlocks]): faster where the compiler runs the
 * lanes at once (the JVM), slower than one pass where it does not (Wasm, JS).
 */
internal expect val reductionsInBlocks: Boolean

/** The rows read at a time by [numbersInBlocks]: a buffer of doubles that stays in the first-level cache. */
internal const val NUMBER_BLOCK = 2048

/**
 * Calls [block] with the count of the numbers of the rows [from] until [to] of the slice put first into [buffer], as
 * doubles, [NUMBER_BLOCK] rows at a time: the rows without a number (nulls, rows that have no value there) and, with
 * [finiteOnly], NaN and infinities left out without a branch on them (each value written where the next number goes,
 * kept by moving on), so that the sums run on the [buffer] in lanes ([sumOfLanes]). False, and nothing called, if the
 * column is not of doubles, ints or longs.
 */
internal inline fun ColumnSlice.numbersInBlocks(from: Int, to: Int, buffer: DoubleArray, finiteOnly: Boolean, block: (count: Int) -> Unit): Boolean {
    val c = column
    when (c) {
        is DoubleColumn -> { val v = c.values; numbersInBlocks(addresses, c.nulls, c.size, from, to, buffer, finiteOnly, block) { v[it] } }
        is IntColumn -> { val v = c.values; numbersInBlocks(addresses, c.nulls, c.size, from, to, buffer, finiteOnly, block) { v[it].toDouble() } }
        is LongColumn -> { val v = c.values; numbersInBlocks(addresses, c.nulls, c.size, from, to, buffer, finiteOnly, block) { v[it].toDouble() } }
        else -> return false
    }
    return true
}

internal inline fun numbersInBlocks(
    addresses: IntArray?,
    nulls: NullMask?,
    size: Int,
    from: Int,
    to: Int,
    buffer: DoubleArray,
    finiteOnly: Boolean,
    block: (count: Int) -> Unit,
    value: (address: Int) -> Double,
) {
    // a column without values has no number at any row (an unmatched join)
    if (size == 0) return
    var start = from
    while (start < to) {
        val end = minOf(to, start + buffer.size)
        var j = 0
        if (addresses == null && nulls == null) {
            if (finiteOnly) {
                // x - x is 0 for a finite x, NaN for NaN and the infinities
                for (i in start until end) { val x = value(i); buffer[j] = x; j += if (x - x == 0.0) 1 else 0 }
            } else {
                for (i in start until end) buffer[j++] = value(i)
            }
        } else {
            for (i in start until end) {
                val a = if (addresses == null) i else addresses[i]
                // a row without a value read at address 0, then left out
                val r = if (a < 0) 0 else a
                val x = value(r)
                buffer[j] = x
                val number = (a >= 0) and (nulls == null || !nulls[r])
                j += if (number and (!finiteOnly || x - x == 0.0)) 1 else 0
            }
        }
        block(j)
        start = end
    }
}

/**
 * Calls [set] with each position below [size] and its address in [addresses] that is not negative (a row outside the
 * column), in a loop Kotlin/Native compiles without a bounds check on [addresses]; whether there was a negative one.
 */
internal inline fun gather(addresses: IntArray, size: Int, set: (Int, Int) -> Unit): Boolean {
    check(size == addresses.size)
    var outside = 0
    for (i in addresses.indices) {
        val a = addresses[i]
        outside = outside or a
        if (a >= 0) set(i, a)
    }
    return outside < 0
}
