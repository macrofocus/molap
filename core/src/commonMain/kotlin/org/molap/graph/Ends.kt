/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graph

import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.Groups
import org.molap.dataframe.LongIntMap
import org.molap.dataframe.chosenAddresses
import org.molap.dataframe.columnSlice
import org.molap.dataframe.commonClass
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.groupKey
import org.molap.dataframe.groups
import org.molap.dataframe.joinChunks
import org.molap.dataframe.overRows
import org.molap.dataframe.readValues
import org.molap.platform.sharedLazy
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass

/**
 * The nodes at the two ends of each link, by number, in one state of the tables: never changed, so that two of the same
 * identity are the same state.
 *
 * @param from the node that each row starts from, -1 (in [to] too) for a row without one of its ends
 * @param keys the keys of the nodes, by number
 * @param numbers gives the numbers of the nodes by key, when first asked for: seldom, and as costly as the rest
 * @author Luc Girardin
 */
internal class Ends(val from: IntArray, val to: IntArray, val keys: DataColumn<*>, numbers: () -> NodeNumbers) {
    val numbers: NodeNumbers by sharedLazy(numbers)
    val nodeCount: Int get() = keys.size
}

/** Where a graph has its links from: gives the same [Ends] until they change. */
internal interface EndsSource {
    fun ends(): Ends
}

/** One state, for a graph that follows nothing. */
internal class FixedEnds(private val ends: Ends) : EndsSource {
    override fun ends(): Ends = ends
}

/**
 * Keeps the ends last computed until [drop]ped. Those computed while they were dropped are given to the one who asked, but
 * not kept.
 *
 * @author Luc Girardin
 */
internal abstract class KeptEnds : EndsSource {
    /** Another object after each change. */
    @Volatile
    private var state = Any()

    /** The ends with the [state] they were computed in: written at once, so that a change meanwhile makes them outdated. */
    @Volatile
    private var kept: Pair<Any, Ends>? = null

    /** How many times the ends were computed, for the tests. */
    var computed = 0
        private set

    protected fun drop() {
        state = Any()
        kept = null
    }

    protected abstract fun compute(): Ends

    override fun ends(): Ends {
        val now = state
        kept?.let { if (it.first === now) return it.second }
        val ends = compute()
        computed++
        kept = now to ends
        return ends
    }
}

/**
 * The ends of the links in the columns [from] and [to] of the table of [links], the nodes those of the column [key] of the
 * table of [nodes], numbered by its rows, or without one those that occur. They are dropped when one of these columns
 * changes, and not when another does, where the event of the table says which ([DataFrameEvent.affectedColumns]).
 *
 * @param rowsAreNodes whether the links are the rows of the table of nodes itself (its first ones), each a link to its own
 * node: that of a hierarchy
 * @param dropMissing whether a link from a node that is not among the [nodes] is none, instead of refused
 * @author Luc Girardin
 */
@OptIn(ExperimentalGraphApi::class)
internal class TableEnds<C>(
    private val links: DataFrame<*, C, *>,
    private val from: C,
    private val to: C,
    private val nodes: DataFrame<*, C, *>?,
    private val key: C?,
    private val rowsAreNodes: Boolean = false,
    private val dropMissing: Boolean = false,
) : KeptEnds() {
    // held here: the tables only hold them weakly
    private val linksListener = listenerOf(setOf(from, to))
    private val nodesListener = listenerOf(setOf(key))

    init {
        links.requireColumns(from, to)
        @Suppress("UNCHECKED_CAST")
        (links as DataFrame<Any?, Any?, Any?>).addWeakDataFrameListener(linksListener)
        @Suppress("UNCHECKED_CAST")
        if (nodes != null) {
            nodes.requireColumns(key as C)
            (nodes as DataFrame<Any?, Any?, Any?>).addWeakDataFrameListener(nodesListener)
        }
    }

    private fun listenerOf(columns: Set<Any?>) = object : DataFrameListener<Any?, Any?> {
        override fun dataFrameChanged(event: DataFrameEvent<Any?, Any?>) {
            val changed = event.affectedColumns
            if (event.isStructureChanged || changed == null || changed.any { it in columns }) drop()
        }
    }

    override fun compute(): Ends {
        if (nodes == null) return endsOfLinksAlone()
        val numbers = NodeNumbers()
        @Suppress("UNCHECKED_CAST")
        val keys = nodes.dataColumnAt(key as C)
        checkKeys(keys, numbers)
        val missing = DistinctKeys()
        val number = { value: Any -> numbers.get(value).also { if (it < 0 && !dropMissing) missing.add(value) } }
        val (fromNodes, toNodes) = if (rowsAreNodes) numbered(from, number) to IntArray(links.rowCount) { it } else numbered(textsNotCoded(), number)
        if (missing.keys.isNotEmpty()) throw IntegrityException(
            if (rowsAreNodes) "${listed(missing.keys)} in the column $from, but not in the column $key"
            else "${listed(missing.keys)} at the end of a link, but not in the column $key of the nodes", missing.keys,
        )
        withoutHalves(fromNodes, toNodes)
        return Ends(fromNodes, toNodes, keys) { numbers }
    }

    private fun endsOfLinksAlone(): Ends {
        val found = ArrayList<Any?>()
        val ends: Pair<IntArray, IntArray>
        val numbers: () -> NodeNumbers
        val texts = textsNotCoded()
        if (texts != null) {
            // each value comes once: nothing to look up
            ends = numbered(texts) { value -> found.add(value); found.size - 1 }
            numbers = { NodeNumbers().also { for (i in found.indices) it.getOrPut(found[i]!!, i) } }
        } else {
            val known = NodeNumbers()
            ends = numbered(null) { value -> known.getOrPut(value, found.size).also { if (it == found.size) found.add(value) } }
            numbers = { known }
        }
        withoutHalves(ends.first, ends.second)
        return Ends(ends.first, ends.second, keyColumnOf(found, setOf(links.getColumnClass(from), links.getColumnClass(to))), numbers)
    }

    /**
     * The values of the column [from] followed by those of [to], if they are texts and nulls only and not both coded by a
     * dictionary: numbering them together takes a third of the time.
     */
    private fun textsNotCoded(): Array<Any?>? {
        val n = links.rowCount
        val ends = listOf(from, to)
        if (n > Int.MAX_VALUE / 2 || ends.any { links.getColumnClass(it) != String::class }) return null
        val slices = ends.map { links.columnSlice(it) }
        if (slices.all { it?.column is DictionaryColumn<*> }) return null
        val values = arrayOfNulls<Any?>(2 * n)
        // a column may hold values that are not of its class
        var others = false
        for ((k, slice) in slices.withIndex()) {
            val start = k * n
            val read = if (slice == null) links.readValues(ends[k]) else null
            overRows(n, joinChunks(n)) { a, b ->
                var other = false
                for (i in a until b) {
                    val value = if (slice != null) slice[i] else read!![i]
                    if (value != null && value !is String) other = true
                    values[start + i] = value
                }
                if (other) others = true
            }
        }
        return if (others) null else values
    }

    /**
     * The numbers of the nodes in the columns [from] and [to], -1 for null: [number] is called for the values in the order
     * in which they first appear, once for each if the [texts] of both columns are given, else once for each and column.
     */
    private fun numbered(texts: Array<Any?>?, number: (Any) -> Int): Pair<IntArray, IntArray> {
        if (texts == null) return numbered(from, number) to numbered(to, number)
        val n = texts.size / 2
        val groups = columnStoreOf(0 to dataColumnOf(String::class, texts.asList())).groups(listOf(0))
        val numbers = IntArray(groups.count) { g -> texts[groups.firsts[g]].let { if (it == null) -1 else number(it) } }
        return numbersOf(numbers, groups.codes, 0, n) to numbersOf(numbers, groups.codes, n, n)
    }

    private fun numbered(column: C, number: (Any) -> Int): IntArray {
        val groups: Groups = links.groups(listOf(column))
        val values = links.valuesAt(column, groups.firsts)
        val numbers = IntArray(groups.count) { g -> values[g].let { if (it == null) -1 else number(it) } }
        return numbersOf(numbers, groups.codes, 0, groups.codes.size)
    }

    /** The [numbers] of [count] of the [codes], from the one at [start]. */
    private fun numbersOf(numbers: IntArray, codes: IntArray, start: Int, count: Int): IntArray {
        val result = IntArray(count)
        overRows(count, joinChunks(count)) { a, b -> for (i in a until b) result[i] = numbers[codes[start + i]] }
        return result
    }

    /** Numbers the [keys] of the nodes by their rows: each must have one, of its own. */
    private fun checkKeys(keys: DataColumn<*>, numbers: NodeNumbers) {
        val twice = DistinctKeys()
        for (row in 0 until keys.size) {
            val value = keys[row] ?: throw IntegrityException("The node in row $row has no key in the column $key", listOf(null))
            if (numbers.getOrPut(value, row) != row) twice.add(value)
        }
        if (twice.keys.isNotEmpty()) throw IntegrityException("${listed(twice.keys)} more than once in the column $key of the nodes", twice.keys)
    }
}

/**
 * The ends of the rows of a view of the links of [parent] and, if [nodes] is given, of a view of its nodes: taken from
 * those of the parent, without looking at the keys again.
 *
 * @author Luc Girardin
 */
internal class FilteredEnds(
    private val parent: EndsSource,
    private val links: DataFrame<*, *, *>,
    private val nodes: DataFrame<*, *, *>?,
    /** Held for as long as the graph is, which may be the only one left of its network. */
    @Suppress("unused") private val held: Any? = null,
) : EndsSource {
    private class Kept(val of: Ends, val links: IntArray, val nodes: IntArray?, val ends: Ends)

    @Volatile
    private var kept: Kept? = null

    /** How many times the ends were computed, for the tests. */
    var computed = 0
        private set

    override fun ends(): Ends {
        val whole = parent.ends()
        val rows = checkNotNull(links.chosenAddresses()) { "Not a view of the links" }
        val keptNodes = nodes?.let { checkNotNull(it.chosenAddresses()) { "Not a view of the nodes" } }
        // chosen again after any change of the tables, the rows are often the same
        kept?.let {
            if (it.of === whole && it.links.contentEquals(rows) && it.nodes.contentEquals(keptNodes)) {
                // the arrays of now: the next to ask finds them to be the same without reading them
                if (it.links !== rows || it.nodes !== keptNodes) kept = Kept(whole, rows, keptNodes, it.ends)
                return it.ends
            }
        }
        val from = IntArray(rows.size) { whole.from[rows[it]] }
        val to = IntArray(rows.size) { whole.to[rows[it]] }
        val ends = if (keptNodes == null) {
            Ends(from, to, whole.keys) { whole.numbers }
        } else {
            val numbers = IntArray(whole.nodeCount) { -1 }
            for (i in keptNodes.indices) numbers[keptNodes[i]] = i
            for (i in from.indices) {
                if (from[i] >= 0) from[i] = numbers[from[i]]
                if (to[i] >= 0) to[i] = numbers[to[i]]
            }
            withoutHalves(from, to)
            Ends(from, to, ColumnSlice(whole.keys, keptNodes).toDataColumn()) { NodeNumbers(whole.numbers, numbers) }
        }
        computed++
        kept = Kept(whole, rows, keptNodes, ends)
        return ends
    }
}

/**
 * The numbers of the nodes by their keys. A number is the same key whatever its class (2 as an Int, a Long or a Double), as
 * JavaScript does not tell them apart. A Double beyond 2^53 is not the same key as a Long: it may stand for another one.
 *
 * @author Luc Girardin
 */
internal class NodeNumbers(private val whole: NodeNumbers? = null, private val renumbered: IntArray? = null) {
    private val integers = LongIntMap()
    private val others = HashMap<Any?, Int>()

    /** The number of the [key], -1 if it has none. */
    fun get(key: Any?): Int {
        if (key == null) return -1
        if (whole != null) return whole.get(key).let { if (it < 0) -1 else renumbered!![it] }
        val integer = wholeNumberOf(key)
        return if (integer != null) integers.get(integer) else others[other(key)] ?: -1
    }

    /** The number of the [key], or [number] given to it if it has none. */
    fun getOrPut(key: Any, number: Int): Int {
        val integer = wholeNumberOf(key)
        return if (integer != null) integers.getOrPut(integer, number) else others.getOrPut(other(key)) { number }
    }

    /** A Float as the Double of the same value: 2.5 is one key too. */
    private fun other(key: Any): Any? = groupKey(if (key !is Double && key is Float) key.toDouble() else key)
}

/** Keys without those that are the same ([NodeNumbers]), in the order in which they were added. */
internal class DistinctKeys {
    private val numbers = NodeNumbers()
    val keys = ArrayList<Any?>()

    fun add(key: Any) {
        if (numbers.getOrPut(key, keys.size) == keys.size) keys.add(key)
    }
}

/**
 * The tables of a network do not fit together: a link to a node that is missing, or a node without a key or with that of
 * another. [keys] are those in question.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class IntegrityException(message: String, val keys: List<Any?>) : IllegalStateException(message)

/** A row without one of its ends has neither. */
private fun withoutHalves(from: IntArray, to: IntArray) {
    for (i in from.indices) if (from[i] < 0 || to[i] < 0) { from[i] = -1; to[i] = -1 }
}

/** The first of the [keys], for a message. */
private fun listed(keys: Collection<Any?>): String = keys.take(5).joinToString() + if (keys.size > 5) " and ${keys.size - 5} more" else ""

internal fun <C> DataFrame<*, C, *>.requireColumns(vararg columns: C) {
    for (column in columns) require(columnIndex.contains(column)) { "No column $column" }
}

/**
 * The values of the [column] in a column of their own, that of the data frame itself where it can give it. Values that are
 * not of the class of the column are kept as they are.
 */
internal fun <C> DataFrame<*, C, *>.dataColumnAt(column: C): DataColumn<*> =
    columnSlice(column)?.toDataColumn() ?: DataColumnBuilder(getColumnClass(column), rowCount, lenient = true).addAll(readValues(column).asList()).build()

/**
 * A column of the [keys] of nodes, each as it is, [from] columns of these classes: whole numbers of several classes as Long,
 * where [commonClass] makes them Double, which rounds the large ones and makes two keys the same.
 */
internal fun keyColumnOf(keys: List<Any?>, from: Set<KClass<*>>): DataColumn<*> {
    // no key tells its class: that of the columns
    if (keys.all { it == null }) return dataColumnOf(from.singleOrNull() ?: when {
        from.all { it in WHOLE } -> Long::class
        from.all { it in WHOLE || it == Double::class || it == Float::class } -> Double::class
        else -> Any::class
    }, keys)
    // of one class: they keep it, in JavaScript too, where a whole Double does not tell that it is one
    if (from.singleOrNull() == Double::class && keys.all { it == null || it is Double }) return dataColumnOf(Double::class, keys)
    val type = commonClass(keys)
    if (type != Double::class || keys.all { it == null || it is Double }) return dataColumnOf(type, keys)
    val whole = keys.map { if (it == null) null else wholeNumberOf(it) }
    return when {
        keys.indices.all { whole[it] != null || keys[it] == null } -> dataColumnOf(Long::class, whole)
        whole.any { it != null && (it > EXACT_LONG || it < -EXACT_LONG) } -> dataColumnOf(Any::class, keys)
        else -> dataColumnOf(type, keys)
    }
}

/** The [key] if it is a whole number, of any class: null if not, or if it is a Double too large to hold every one. */
private fun wholeNumberOf(key: Any): Long? = when (key) {
    // before the others: in JavaScript any number but a Long is an Int, 2.5 too
    is Double -> if (key >= -EXACT && key <= EXACT && key == key.toLong().toDouble()) key.toLong() else null
    is Int -> key.toLong()
    is Long -> key
    is Short -> key.toLong()
    is Byte -> key.toLong()
    is Float -> wholeNumberOf(key.toDouble())
    else -> null
}

private val WHOLE = setOf<KClass<*>>(Int::class, Long::class, Short::class, Byte::class)

/** Up to here a Double holds every whole number: 2^53. */
private const val EXACT = 9007199254740992.0
private const val EXACT_LONG = 9007199254740992L

/** The values of the [column] in these [rows]. */
private fun <C> DataFrame<*, C, *>.valuesAt(column: C, rows: IntArray): Array<Any?> {
    val slice = columnSlice(column)
    if (slice != null) return Array(rows.size) { slice[rows[it]] }
    val values = readValues(column)
    return Array(rows.size) { values[rows[it]] }
}
