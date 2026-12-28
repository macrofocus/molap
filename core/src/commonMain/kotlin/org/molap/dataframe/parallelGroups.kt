/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.math.sqrt

/*
 * Grouping and aggregating in chunks of rows, computed in parallel where [mapInParallel] is (the JVM, native): the
 * kernels of [groups] and [aggregate] for large frames. The groups are the same as the sequential kernels make them,
 * numbered in the order in which they first appear; the aggregations the same but for sums of doubles, added chunk by
 * chunk (in an order that depends on the number of rows and groups only, not on the number of processors).
 */

/**
 * When the chunked kernels are used.
 *
 * @author Luc Girardin
 */
internal object ParallelGroups {
    /** The number of rows from which the chunked kernels are used, where there is more than one processor. */
    var minimumRows = 1 shl 17

    /** The chunked kernels at any size and with any number of processors (tests). */
    var forced = false

    /** The aggregations of many groups ([aggregateByFirstChunks]) for any number of groups (tests). */
    var byFirstChunks = false

    /** The rows per chunk, at least, outside tests. */
    var rowsPerChunk = 1 shl 16

    fun worth(n: Int): Boolean = forced || (n >= minimumRows && parallelProcessors > 1)

    /** The number of chunks of [n] rows for work of [n] rows, each chunk with [perChunk] more work of its own. */
    fun chunks(n: Int, perChunk: Long = 0): Int {
        val size = maxOf(if (forced) 1L else rowsPerChunk.toLong(), perChunk * 2)
        return (n / size).coerceIn(1L, MAXIMUM_CHUNKS.toLong()).toInt()
    }

    const val MAXIMUM_CHUNKS = 64
}

/**
 * [work] over [chunks] chunks of the rows from 0 until [n], in parallel; the results in the order of the chunks. The
 * same rows in the same chunks for the same [n] and [chunks].
 */
internal inline fun <R> overChunks(n: Int, chunks: Int, crossinline work: (chunk: Int, from: Int, to: Int) -> R): List<R> =
    chunksInParallel(chunks) { c -> work(c, (c.toLong() * n / chunks).toInt(), ((c + 1).toLong() * n / chunks).toInt()) }

/**
 * What to do with the rows from one until another, called block after block by [inBlocks]: a method of its own, compiled so.
 *
 * @author Luc Girardin
 */
internal fun interface RowBlock {
    fun rows(from: Int, to: Int)
}

/** The rows of a block of [inBlocks]. */
internal const val ROWS_BLOCK = 1024

/**
 * Calls [block] with the bounds of each [size] rows from [from] until [to]. The loops over many rows are run so, for the
 * reason [inLaneBlocks] gives: a method called often is compiled within its first few hundred calls, whatever thread
 * makes them, and every thread runs the compiled code from its next block on. Until then by one thread at a time
 * ([warmUp]).
 */
internal fun inBlocks(from: Int, to: Int, size: Int = ROWS_BLOCK, block: RowBlock) = inBlocks(from, to, size, block, block)

/** [inBlocks] of a [block] whose code is told by the class of the [key] ([warmUp]). */
internal fun inBlocks(from: Int, to: Int, size: Int, block: RowBlock, key: Any) {
    var i = warmUp(from, to, size, block, key)
    while (i < to) {
        val next = if (to - i > size) i + size else to
        block.rows(i, next)
        i = next
    }
}

/** Puts [value] into the array from [from] until [to], [inBlocks]: one loop for all the arrays filled so, compiled once. */
internal fun IntArray.fillInBlocks(value: Int, from: Int = 0, to: Int = size): IntArray {
    inBlocks(from, to) { a, b -> for (i in a until b) this[i] = value }
    return this
}

/** [n] rows, none of them any (-1): filled by the platform, where the loop of a constructor waits for its compiled code. */
internal fun noRows(n: Int): IntArray = IntArray(n).also { it.fill(-1) }

/** The rows from 0 until [n]. */
internal fun ownRows(n: Int): IntArray {
    val rows = IntArray(n)
    inBlocks(0, n) { from, to -> for (i in from until to) rows[i] = i }
    return rows
}

private fun LongArray.fillInBlocks(value: Long): LongArray {
    inBlocks(0, size) { a, b -> for (i in a until b) this[i] = value }
    return this
}

/**
 * As [overChunks], for a [work] whose loops are all run [inBlocks]: every chunk in parallel from the first time, none
 * run alone before the others to have the code compiled ([chunksInParallel]).
 */
internal inline fun <R> overBlocks(n: Int, chunks: Int, crossinline work: (chunk: Int, from: Int, to: Int) -> R): List<R> =
    List(chunks) { it }.mapInParallel { c -> work(c, (c.toLong() * n / chunks).toInt(), ((c + 1).toLong() * n / chunks).toInt()) }

/** [block] over the rows from 0 until [n], in [chunks] in parallel, each [inBlocks]. */
internal fun overRows(n: Int, chunks: Int, block: RowBlock) {
    overBlocks(n, chunks) { _, from, to -> inBlocks(from, to, block = block) }
}

/**
 * How many rows each of the [groups] has: in chunks, each with counts of its own added together at the end, where there
 * are several times as many rows as counts to add. In blocks ([inLaneBlocks]).
 */
internal fun rowCounts(groups: Groups): IntArray {
    val codes = groups.codes
    val n = codes.size
    val chunks = if (ParallelGroups.worth(n)) ParallelGroups.chunks(n) else 1
    if (chunks < 2 || groups.count.toLong() * chunks * 4 > n) return IntArray(groups.count).also { counts -> inLaneBlocks(0, n) { a, b -> countRows(codes, a, b, counts) } }
    val parts = overChunks(n, chunks) { _, from, to ->
        IntArray(groups.count).also { counts -> inLaneBlocks(from, to) { a, b -> countRows(codes, a, b, counts) } }
    }
    val counts = parts[0]
    for (c in 1 until chunks) { val part = parts[c]; for (g in counts.indices) counts[g] += part[g] }
    return counts
}

private fun countRows(codes: IntArray, from: Int, to: Int, counts: IntArray) {
    for (i in from until to) counts[codes[i]]++
}

// ---------------------------------------------------------------------------------------------------------------------
// Coding the rows by their keys

/**
 * The groups of the rows by the values of the [columns], coded in chunks; null if a column is not held so that it can be
 * (then coded by the sequential kernel).
 */
internal fun <C> DataFrame<*, C, *>.parallelGroups(columns: List<C>): Groups? {
    val n = rowCount
    rawGroups(columns, n)?.let { return it }
    val coded = ArrayList<Groups>(columns.size)
    for (column in columns) coded.add(parallelCodes(column, n) ?: return null)
    var groups = coded[0]
    var j = 1
    while (j < coded.size) {
        // as many columns as their codes fit together in a long: coded at once
        val start = j
        var product = groups.count.toLong()
        while (j < coded.size && product <= Long.MAX_VALUE / maxOf(1, coded[j].count)) product *= coded[j++].count
        val parts = coded.subList(start, j)
        val outer = groups
        val counts = IntArray(parts.size) { parts[it].count }
        val partCodes = Array(parts.size) { parts[it].codes }
        groups = if (product <= Int.MAX_VALUE && denseChunks(n, product.toInt()) >= MINIMUM_DENSE_CHUNKS) {
            denseRangeCodes(n, product.toInt()) { i ->
                var key = outer.codes[i]
                for (p in counts.indices) key = key * counts[p] + partCodes[p][i]
                key
            }
        } else {
            hashCodes(n) { keys, offset, from, to ->
                for (i in from until to) {
                    var key = outer.codes[i].toLong()
                    for (p in counts.indices) key = key * counts[p] + partCodes[p][i]
                    keys[i - offset] = key
                }
            }
        }
    }
    return groups
}

internal const val MINIMUM_DENSE_CHUNKS = 8

/**
 * The groups of the rows by several [columns] each holding a key from 0 until a range of its own (the codes of a
 * dictionary, the offsets of ints from the smallest; null the last), coded at once by the combination of those keys,
 * without coding each column first: the same groups, numbered in the order in which they first appear. Null if a column
 * holds other values or the combinations do not fit in a long.
 */
private fun <C> DataFrame<*, C, *>.rawGroups(columns: List<C>, n: Int): Groups? {
    val slices = columns.map { column -> columnSlice(column)?.takeIf { it.column is DictionaryColumn<*> || it.column is IntColumn } ?: return null }
    // the smallest and the largest of the ints of each column of them, all read at once
    val ints = slices.filter { it.column is IntColumn }
    val ranges = if (ints.isEmpty()) emptyList() else overBlocks(n, ParallelGroups.chunks(n)) { _, from, to ->
        ints.map { slice ->
            val range = intArrayOf(Int.MAX_VALUE, Int.MIN_VALUE)
            val c = slice.column as IntColumn
            val values = c.values
            val nulls = c.nulls
            val a = slice.addresses
            if (a == null && nulls == null) inBlocks(from, to) { start, end -> rangeOf(values, start, end, range) }
            else inBlocks(from, to) { start, end ->
                for (i in start until end) {
                    val r = if (a == null) i else a[i]
                    if (r < 0 || (nulls != null && nulls[r])) continue
                    range[0] = minOf(range[0], values[r])
                    range[1] = maxOf(range[1], values[r])
                }
            }
            range
        }
    }
    val raws = ArrayList<RawKeys>(columns.size)
    var product = 1L
    var k = 0
    for (slice in slices) {
        val c = slice.column
        val raw = if (c is DictionaryColumn<*>) RawKeys(slice, c.dictionary.size + 1L, 0) else {
            val min = ranges.minOf { it[k][0] }
            val max = ranges.maxOf { it[k][1] }
            k++
            // the last for null
            if (min > max) RawKeys(slice, 1L, 0) else RawKeys(slice, max.toLong() - min + 2, min)
        }
        if (product > Long.MAX_VALUE / raw.range) return null
        product *= raw.range
        raws.add(raw)
    }
    return if (product <= Int.MAX_VALUE && denseChunks(n, product.toInt()) >= MINIMUM_DENSE_CHUNKS) denseCodes(n, product.toInt()) { codes, from, to ->
        for (raw in raws) raw.combineInto(codes, from, to)
    } else hashCodes(n) { keys, offset, from, to -> for (raw in raws) raw.combineInto(keys, offset, from, to) }
}

/** The keys of a column from 0 until [range]: a dictionary's codes, or ints less [base]; null the last, range - 1. */
private class RawKeys(val slice: ColumnSlice, val range: Long, val base: Int) {
    /** Each key from [from] until [to] ([keys] from the row [offset] on) times the range plus the key of its row in this column. */
    fun combineInto(keys: LongArray, offset: Int, from: Int, to: Int) {
        val a = slice.addresses
        val nullKey = range - 1
        when (val c = slice.column) {
            is DictionaryColumn<*> -> if (a == null) combineCodes(keys, offset, from, to, c.codes, range) else {
                val codes = c.codes
                for (i in from until to) {
                    val r = a[i]
                    val code = if (r < 0) -1 else codes[r]
                    keys[i - offset] = keys[i - offset] * range + (if (code < 0) nullKey else code.toLong())
                }
            }
            is IntColumn -> if (a == null && c.nulls == null) combineInts(keys, offset, from, to, c.values, base.toLong(), range) else {
                val values = c.values
                val nulls = c.nulls
                val base = base.toLong()
                for (i in from until to) {
                    val r = if (a == null) i else a[i]
                    keys[i - offset] = keys[i - offset] * range + (if (r < 0 || (nulls != null && nulls[r])) nullKey else values[r] - base)
                }
            }
            else -> throw IllegalStateException("Not raw keys: $c")
        }
    }

    /** The same of keys of ints, all the rows of them (as many keys as an int has values, at most). */
    fun combineInto(keys: IntArray, from: Int, to: Int) {
        val a = slice.addresses
        val range = range.toInt()
        val nullKey = range - 1
        when (val c = slice.column) {
            is DictionaryColumn<*> -> if (a == null) combineCodes(keys, from, to, c.codes, range) else {
                val codes = c.codes
                for (i in from until to) {
                    val r = a[i]
                    val code = if (r < 0) -1 else codes[r]
                    keys[i] = keys[i] * range + (if (code < 0) nullKey else code)
                }
            }
            is IntColumn -> if (a == null && c.nulls == null) combineInts(keys, from, to, c.values, base, range) else {
                val values = c.values
                val nulls = c.nulls
                for (i in from until to) {
                    val r = if (a == null) i else a[i]
                    keys[i] = keys[i] * range + (if (r < 0 || (nulls != null && nulls[r])) nullKey else values[r] - base)
                }
            }
            else -> throw IllegalStateException("Not raw keys: $c")
        }
    }
}

private fun combineCodes(keys: LongArray, offset: Int, from: Int, to: Int, codes: IntArray, range: Long) {
    for (i in from until to) { val code = codes[i]; keys[i - offset] = keys[i - offset] * range + (if (code < 0) range - 1 else code.toLong()) }
}

private fun combineInts(keys: LongArray, offset: Int, from: Int, to: Int, values: IntArray, base: Long, range: Long) {
    for (i in from until to) keys[i - offset] = keys[i - offset] * range + (values[i] - base)
}

private fun combineCodes(keys: IntArray, from: Int, to: Int, codes: IntArray, range: Int) {
    for (i in from until to) { val code = codes[i]; keys[i] = keys[i] * range + (if (code < 0) range - 1 else code) }
}

private fun combineInts(keys: IntArray, from: Int, to: Int, values: IntArray, base: Int, range: Int) {
    for (i in from until to) keys[i] = keys[i] * range + (values[i] - base)
}

/** The chunks for coding [n] rows by keys from 0 until [range] in arrays as large as the range, a pair per chunk. */
internal fun denseChunks(n: Int, range: Int): Int =
    if (ParallelGroups.forced) minOf(MINIMUM_DENSE_CHUNKS, maxOf(1, n)) else ParallelGroups.chunks(n, range.toLong())

/** The rows coded by the values of the [column], in chunks; null if the column is not held so. */
private fun <C> DataFrame<*, C, *>.parallelCodes(column: C, n: Int): Groups? {
    val slice = columnSlice(column) ?: return null
    val c = slice.column
    val a = slice.addresses
    return when (c) {
        is DictionaryColumn<*>, is IntColumn -> rawGroups(listOf(column), n)
        is LongColumn, is DoubleColumn -> {
            // every long is a value: a column with nulls is coded by the sequential kernel
            if (c.nulls() != null || (a != null && a.any { it < 0 })) return null
            hashCodes(n) { keys, offset, from, to ->
                if (c is LongColumn) for (i in from until to) keys[i - offset] = c.values[if (a == null) i else a[i]]
                // as Double.equals: the bits, NaN canonical
                else for (i in from until to) keys[i - offset] = (c as DoubleColumn).values[if (a == null) i else a[i]].toBits()
            }
        }
        is BooleanColumn -> {
            val values = c.values
            denseRangeCodes(n, 3) { i -> val r = if (a == null) i else a[i]; if (r < 0 || c.isNull(r)) 2 else if (values[r]) 1 else 0 }
        }
        else -> null
    }
}

private fun DataColumn<*>.nulls(): NullMask? = when (this) {
    is LongColumn -> nulls
    is DoubleColumn -> nulls
    else -> null
}

/** Puts the key of each row of a block, from 0 until a range, into the codes at that row (0 until then). */
private fun interface DenseKeys {
    fun into(codes: IntArray, from: Int, to: Int)
}

/** The rows coded by a key from 0 until [range] ([raw] of each row), as [denseCodes]. */
private inline fun denseRangeCodes(n: Int, range: Int, crossinline raw: (Int) -> Int): Groups =
    denseCodes(n, range) { codes, from, to -> for (i in from until to) codes[i] = raw(i) }

/**
 * The rows coded by their [keys] from 0 until [range], in the order in which the keys first appear, in chunks: the
 * keys each chunk has, in the order in which they first appear in it, then those of the chunks one after the other.
 */
private fun denseCodes(n: Int, range: Int, keys: DenseKeys): Groups {
    val chunks = denseChunks(n, range)
    val codes = IntArray(n)
    val parts = overBlocks(n, chunks) { _, from, to ->
        val part = ChunkKeys(range)
        inBlocks(from, to) { a, b ->
            keys.into(codes, a, b)
            part.add(codes, a, b)
        }
        part
    }
    // most often the first chunks have every key: none to look for in the others (the last key, null's, mostly in none)
    val most = if (parts.any { it.firsts[range - 1] != 0 }) range else range - 1
    val dense = IntArray(range).fillInBlocks(-1)
    val firsts = IntArrayList(minOf(range, 1 shl 16))
    for (part in parts) {
        if (firsts.size == most) break
        for (j in 0 until part.keys.size) {
            val key = part.keys[j]
            if (dense[key] < 0) { dense[key] = firsts.size; firsts.add(part.firsts[key] - 1) }
        }
    }
    overRows(n, chunks) { from, to -> for (i in from until to) codes[i] = dense[codes[i]] }
    return Groups(firsts.size, codes, firsts.toIntArray())
}

/** The keys of a chunk of rows from 0 until [range]: in the order in which they first appear, and the first row of each, + 1 (0: none). */
private class ChunkKeys(range: Int) {
    val firsts = IntArray(range)
    val keys = IntArrayList(16)

    fun add(codes: IntArray, from: Int, to: Int) {
        for (i in from until to) {
            val key = codes[i]
            if (firsts[key] == 0) { firsts[key] = i + 1; keys.add(key) }
        }
    }
}

private const val PARTITION_BITS = 8

/** The partition of a [key] among 2^[bits] (the high bits of a mix of all of its bits). */
internal fun hashPartition(key: Long, bits: Int): Int {
    var h = key
    h = h xor (h ushr 33)
    h *= -0xae502812aa7333L
    h = h xor (h ushr 33)
    return (h ushr (64 - bits)).toInt()
}

private fun partition(key: Long): Int = hashPartition(key, PARTITION_BITS)

/**
 * Puts the key of each row of a block into the keys from the row offset on (0 until then).
 *
 * @author Luc Girardin
 */
internal fun interface LongKeys {
    fun into(keys: LongArray, offset: Int, from: Int, to: Int)
}

/** The rows coded by their [keys], as [hashCodes] of what gives them. */
internal fun hashCodes(keys: LongArray): Groups = hashCodes(keys.size) { into, offset, from, to -> keys.copyInto(into, from - offset, from, to) }

/** The keys of a chunk of rows, and how many of them each partition has. */
private class PartitionedKeys(val keys: LongArray, val counts: IntArray)

/** The rows of a partition, in their order, with their keys; then the code of each in the partition, and the first row of each code. */
private class Partition(size: Int) {
    val rows = IntArray(size)
    val keys = LongArray(size)
    val codes = IntArray(size)
    var firsts = NO_ROWS

    fun code() {
        val coder = KeyCoder(distinctEstimate(keys, 0, keys.size))
        val list = IntArrayList(1024)
        inBlocks(0, keys.size) { from, to ->
            for (j in from until to) {
                val code = coder.codeOf(keys[j], list.size)
                if (code == list.size) list.add(rows[j])
                codes[j] = code
            }
        }
        firsts = list.toIntArray()
    }
}

private val NO_ROWS = IntArray(0)

/**
 * [n] rows coded by their [keys], in the order in which the keys first appear: the rows partitioned by a hash of their
 * key (in their order within each partition), each partition coded on its own, then the codes renumbered by the ranks
 * of the first rows. The arrays of the chunks and of the partitions are made by the threads that fill them.
 */
internal fun hashCodes(n: Int, keys: LongKeys): Groups {
    val chunks = ParallelGroups.chunks(n)
    val count = 1 shl PARTITION_BITS
    // the rows by partition, in their order: counted, then placed by chunk
    val parts = overBlocks(n, chunks) { _, from, to ->
        val part = PartitionedKeys(LongArray(to - from), IntArray(count))
        inBlocks(from, to) { a, b ->
            keys.into(part.keys, from, a, b)
            countPartitions(part.keys, a - from, b - from, part.counts)
        }
        part
    }
    val sizes = IntArray(count)
    val starts = Array(chunks) { c -> val counts = parts[c].counts; IntArray(count) { p -> sizes[p].also { sizes[p] = it + counts[p] } } }
    val partitions = List(count) { it }.mapInParallel { p -> Partition(sizes[p]) }
    val rowsOf = Array(count) { partitions[it].rows }
    val keysOf = Array(count) { partitions[it].keys }
    overBlocks(n, chunks) { c, from, to ->
        val at = starts[c]
        val chunkKeys = parts[c].keys
        inBlocks(from, to) { a, b ->
            for (i in a until b) {
                val key = chunkKeys[i - from]
                val p = partition(key)
                val j = at[p]++
                rowsOf[p][j] = i
                keysOf[p][j] = key
            }
        }
    }
    partitions.mapInParallel { it.code() }
    val groups = partitions.sumOf { it.firsts.size }
    if (groups == n) return Groups(n)
    if (groups <= MARKED_ALONE) return numberedByBits(n, groups, partitions)
    val codes = IntArray(n)
    // the ranks of the first rows, at those rows of the codes: marked, counted by chunk, then numbered
    partitions.mapInParallel { p -> val firsts = p.firsts; inBlocks(0, firsts.size) { from, to -> for (j in from until to) codes[firsts[j]] = 1 } }
    val offsets = IntArray(chunks + 1)
    overBlocks(n, chunks) { c, from, to ->
        val k = IntArray(1)
        inBlocks(from, to) { a, b -> var sum = 0; for (i in a until b) sum += codes[i]; k[0] += sum }
        offsets[c + 1] = k[0]
    }
    for (c in 0 until chunks) offsets[c + 1] += offsets[c]
    val firsts = IntArray(groups)
    overBlocks(n, chunks) { c, from, to ->
        val at = intArrayOf(offsets[c])
        inBlocks(from, to) { a, b -> var g = at[0]; for (i in a until b) if (codes[i] != 0) { firsts[g] = i; codes[i] = g++ }; at[0] = g }
    }
    // each partition reads the ranks of its first rows before it writes the codes of its rows, and touches no other row
    partitions.mapInParallel { p ->
        val firstRows = p.firsts
        val ranks = IntArray(firstRows.size)
        inBlocks(0, ranks.size) { from, to -> for (j in from until to) ranks[j] = codes[firstRows[j]] }
        val rows = p.rows
        val local = p.codes
        inBlocks(0, rows.size) { from, to -> for (j in from until to) codes[rows[j]] = ranks[local[j]] }
    }
    return Groups(groups, codes, firsts)
}

/** The groups up to which one thread marks their first rows, sooner than all threads read every row for them. */
private const val MARKED_ALONE = 1 shl 17

/**
 * The [groups] of the coded [partitions] of [n] rows, numbered by their first rows: a bit for each of these, and the
 * number of a group is that of the bits before its own. No pass over all the rows but the one that writes their codes.
 */
private fun numberedByBits(n: Int, groups: Int, partitions: List<Partition>): Groups {
    val marks = LongArray((n + 63) ushr 6)
    for (p in partitions) {
        val rows = p.firsts
        inBlocks(0, rows.size) { from, to -> for (j in from until to) { val row = rows[j]; marks[row ushr 6] = marks[row ushr 6] or (1L shl (row and 63)) } }
    }
    // how many there are before each word
    val before = IntArray(marks.size)
    val sum = IntArray(1)
    inBlocks(0, marks.size) { from, to -> var k = sum[0]; for (w in from until to) { before[w] = k; k += marks[w].countOneBits() }; sum[0] = k }
    val codes = IntArray(n)
    val firsts = IntArray(groups)
    partitions.mapInParallel { p ->
        val firstRows = p.firsts
        val ranks = IntArray(firstRows.size)
        inBlocks(0, ranks.size) { from, to ->
            for (j in from until to) {
                val row = firstRows[j]
                val rank = before[row ushr 6] + (marks[row ushr 6] and ((1L shl (row and 63)) - 1)).countOneBits()
                ranks[j] = rank
                firsts[rank] = row
            }
        }
        val rows = p.rows
        val local = p.codes
        inBlocks(0, rows.size) { from, to -> for (j in from until to) codes[rows[j]] = ranks[local[j]] }
    }
    return Groups(groups, codes, firsts)
}

private fun countPartitions(keys: LongArray, from: Int, to: Int, counts: IntArray) {
    for (i in from until to) counts[partition(keys[i])]++
}

/**
 * The number of distinct keys from [from] until [to] of [keys], estimated from the first 4,096 of them: as many as the
 * keys if those are all distinct, else in proportion.
 */
private fun distinctEstimate(keys: LongArray, from: Int, to: Int): Int {
    val size = to - from
    val sample = minOf(size, 4096)
    if (sample == 0) return 16
    val seen = KeyCoder(sample)
    var distinct = 0
    inBlocks(from, from + sample) { a, b -> var d = distinct; for (j in a until b) if (seen.codeOf(keys[j], d) == d) d++; distinct = d }
    return if (distinct == sample) size else maxOf(16, (size.toLong() * distinct / sample).toInt())
}

/**
 * The codes of keys, numbered as they first come, in an open-addressing table of two arrays: a key and its code + 1 (0
 * where the slot is empty), so that a lookup reads one slot of each.
 */
private class KeyCoder(capacity: Int) {
    private var keys: LongArray
    private var codes: IntArray
    private var size = 0

    init {
        var n = 16
        while (n < capacity * 2) n = n shl 1
        keys = LongArray(n)
        codes = IntArray(n)
    }

    /** The code of the [key], or [code] given to it if it has none. */
    fun codeOf(key: Long, code: Int): Int {
        var mask = keys.size - 1
        if ((size + 1) * 2 > keys.size) { grow(); mask = keys.size - 1 }
        var i = slot(key, mask)
        while (true) {
            val c = codes[i]
            if (c == 0) break
            if (keys[i] == key) return c - 1
            i = (i + 1) and mask
        }
        keys[i] = key
        codes[i] = code + 1
        size++
        return code
    }

    private fun slot(key: Long, mask: Int): Int {
        var h = key * -0x61c8864680b583ebL
        h = h xor (h ushr 32)
        return h.toInt() and mask
    }

    private fun grow() {
        val oldKeys = keys
        val oldCodes = codes
        keys = LongArray(oldKeys.size * 2)
        codes = IntArray(keys.size)
        val mask = keys.size - 1
        for (j in oldKeys.indices) {
            val c = oldCodes[j]
            if (c == 0) continue
            var i = slot(oldKeys[j], mask)
            while (codes[i] != 0) i = (i + 1) and mask
            keys[i] = oldKeys[j]
            codes[i] = c
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Aggregating the groups

/** Calls [action] with the index and value of every row from [from] until [to] that holds a number, unboxed. */
internal inline fun ColumnSlice.forEachDoubleIn(from: Int, to: Int, action: (index: Int, value: Double) -> Unit) {
    val c = column
    val a = addresses
    when (c) {
        is DoubleColumn -> {
            val v = c.values
            val nulls = c.nulls
            if (a == null) {
                if (nulls == null) for (i in from until to) action(i, v[i])
                else for (i in from until to) if (!nulls[i]) action(i, v[i])
            } else {
                for (i in from until to) { val r = a[i]; if (r >= 0 && (nulls == null || !nulls[r])) action(i, v[r]) }
            }
        }
        is IntColumn -> {
            val v = c.values
            val nulls = c.nulls
            if (a == null && nulls == null) for (i in from until to) action(i, v[i].toDouble())
            else for (i in from until to) { val r = if (a == null) i else a[i]; if (r >= 0 && (nulls == null || !nulls[r])) action(i, v[r].toDouble()) }
        }
        is LongColumn -> {
            val v = c.values
            val nulls = c.nulls
            for (i in from until to) { val r = if (a == null) i else a[i]; if (r >= 0 && (nulls == null || !nulls[r])) action(i, v[r].toDouble()) }
        }
        else -> throw IllegalArgumentException("Not a column of numbers: $c")
    }
}

/**
 * [forEachDoubleIn] in blocks ([inBlocks]): a loop of its own for each kind of column, so that each is compiled for its
 * kind and the compiled code of one is not thrown away when a column of another kind comes.
 */
internal inline fun ColumnSlice.forEachDoubleInBlocks(from: Int, to: Int, crossinline action: (index: Int, value: Double) -> Unit) {
    val c = column
    if (addresses == null && c is DoubleColumn && c.nulls == null) {
        val v = c.values
        inBlocks(from, to) { a, b -> for (i in a until b) action(i, v[i]) }
    } else if (addresses == null && c is IntColumn && c.nulls == null) {
        val v = c.values
        inBlocks(from, to) { a, b -> for (i in a until b) action(i, v[i].toDouble()) }
    } else inBlocks(from, to) { a, b -> forEachDoubleIn(a, b) { i, v -> action(i, v) } }
}

/** [forEachLongIn] in blocks, as [forEachDoubleInBlocks]. */
private inline fun ColumnSlice.forEachLongInBlocks(from: Int, to: Int, crossinline action: (index: Int, value: Long) -> Unit) {
    val c = column
    if (addresses == null && c is IntColumn && c.nulls == null) {
        val v = c.values
        inBlocks(from, to) { a, b -> for (i in a until b) action(i, v[i].toLong()) }
    } else inBlocks(from, to) { a, b -> forEachLongIn(a, b) { i, v -> action(i, v) } }
}

/** Calls [action] with the index and value of every row from [from] until [to] that holds an integer. */
private inline fun ColumnSlice.forEachLongIn(from: Int, to: Int, action: (index: Int, value: Long) -> Unit) {
    val c = column
    val a = addresses
    when (c) {
        is IntColumn -> {
            val v = c.values
            val nulls = c.nulls
            if (a == null && nulls == null) for (i in from until to) action(i, v[i].toLong())
            else for (i in from until to) { val r = if (a == null) i else a[i]; if (r >= 0 && (nulls == null || !nulls[r])) action(i, v[r].toLong()) }
        }
        is LongColumn -> {
            val v = c.values
            val nulls = c.nulls
            for (i in from until to) { val r = if (a == null) i else a[i]; if (r >= 0 && (nulls == null || !nulls[r])) action(i, v[r]) }
        }
        else -> throw IllegalArgumentException("Not a column of integers: $c")
    }
}

/**
 * The aggregation [a] of the [groups] of [source] in chunks of rows, each with its partial aggregates of every group,
 * merged in the order of the chunks; null where it is not computed so (too many groups for partial aggregates of every
 * chunk, a column not held unboxed, an aggregation of another kind).
 */
internal fun <C> parallelAggregate(source: DataFrame<*, C, *>, groups: Groups, a: GroupAggregation<C>, numbersOf: NumbersByGroupOf = NumbersByGroupOf()): DataColumn<*>? {
    val n = groups.rowCount
    val k = groups.count
    val chunks = if (ParallelGroups.forced) minOf(4, maxOf(1, n)) else ParallelGroups.chunks(n, k.toLong() * 2)
    if (groups.ofOneRow && !ParallelGroups.byFirstChunks) return aggregateRows(source, n, ParallelGroups.chunks(n), a)
    if (chunks < 2 || ParallelGroups.byFirstChunks) return aggregateByFirstChunks(source, groups, a)
    val codes = groups.codes
    val slice = a.column?.let { source.columnSlice(it) ?: return null }
    val numbers = slice != null && (slice.column is DoubleColumn || slice.column is IntColumn || slice.column is LongColumn)
    val integers = slice != null && (slice.column is IntColumn || slice.column is LongColumn)
    return when (a.kind) {
        GroupAggregation.Kind.COUNT -> {
            val partials = overBlocks(n, chunks) { _, from, to -> IntArray(k).also { counts -> inBlocks(from, to) { x, y -> countRows(codes, x, y, counts) } } }
            IntColumn(mergeInts(k, partials))
        }
        GroupAggregation.Kind.SUM -> when {
            integers -> {
                val partials = overBlocks(n, chunks) { _, from, to -> LongArray(k).also { sums -> slice.forEachLongInBlocks(from, to) { i, v -> sums[codes[i]] += v } } }
                LongColumn(mergeLongs(k, partials))
            }
            numbers -> {
                val partials = overBlocks(n, chunks) { _, from, to -> DoubleArray(k).also { sums -> slice.forEachDoubleInBlocks(from, to) { i, v -> sums[codes[i]] += v } } }
                DoubleColumn(mergeDoubles(k, partials))
            }
            else -> null
        }
        GroupAggregation.Kind.MEAN -> {
            if (!numbers) return null
            val partials = overBlocks(n, chunks) { _, from, to ->
                val sums = DoubleArray(k)
                val counts = IntArray(k)
                slice.forEachDoubleInBlocks(from, to) { i, v -> val g = codes[i]; sums[g] += v; counts[g]++ }
                sums to counts
            }
            val sums = mergeDoubles(k, partials.map { it.first })
            val counts = mergeInts(k, partials.map { it.second })
            DoubleColumn(DoubleArray(k) { if (counts[it] == 0) Double.NaN else sums[it] / counts[it] })
        }
        GroupAggregation.Kind.MIN, GroupAggregation.Kind.MAX -> {
            val largest = a.kind == GroupAggregation.Kind.MAX
            when {
                integers && slice.addresses == null && (slice.column as? IntColumn)?.nulls == null && slice.column is IntColumn -> {
                    // ints without nulls: each group has one
                    val values = slice.column.values
                    val partials = overBlocks(n, chunks) { _, from, to ->
                        val best = IntArray(k).fillInBlocks(if (largest) Int.MIN_VALUE else Int.MAX_VALUE)
                        if (largest) inBlocks(from, to) { x, y -> for (i in x until y) { val g = codes[i]; best[g] = maxOf(best[g], values[i]) } }
                        else inBlocks(from, to) { x, y -> for (i in x until y) { val g = codes[i]; best[g] = minOf(best[g], values[i]) } }
                        best
                    }
                    val best = partials[0]
                    overBlocks(k, mergeChunks(k, partials.size)) { _, from, to ->
                        for (p in 1 until partials.size) {
                            val part = partials[p]
                            inBlocks(from, to) { x, y -> for (g in x until y) best[g] = if (largest) maxOf(best[g], part[g]) else minOf(best[g], part[g]) }
                        }
                    }
                    IntColumn(best)
                }
                integers -> {
                    val partials = overBlocks(n, chunks) { _, from, to ->
                        val best = LongArray(k).fillInBlocks(if (largest) Long.MIN_VALUE else Long.MAX_VALUE)
                        val seen = BooleanArray(k)
                        if (largest) slice.forEachLongInBlocks(from, to) { i, v -> val g = codes[i]; seen[g] = true; if (v > best[g]) best[g] = v }
                        else slice.forEachLongInBlocks(from, to) { i, v -> val g = codes[i]; seen[g] = true; if (v < best[g]) best[g] = v }
                        best to seen
                    }
                    val best = LongArray(k).fillInBlocks(if (largest) Long.MIN_VALUE else Long.MAX_VALUE)
                    val seen = BooleanArray(k)
                    overBlocks(k, mergeChunks(k, partials.size)) { _, from, to ->
                        for ((b, s) in partials) inBlocks(from, to) { x, y -> for (g in x until y) if (s[g]) { seen[g] = true; best[g] = if (largest) maxOf(best[g], b[g]) else minOf(best[g], b[g]) } }
                    }
                    val nulls = if (seen.all { it }) null else NullMask.of(k) { !seen[it] }
                    if (slice.column is IntColumn) IntColumn(IntArray(k) { best[it].toInt() }, nulls) else LongColumn(best, nulls)
                }
                slice?.column is DoubleColumn -> {
                    // as the sequential kernel: the best of the numbers, NaN if the group has only NaN
                    val partials = overBlocks(n, chunks) { _, from, to ->
                        val best = DoubleArray(k)
                        val seen = BooleanArray(k)
                        val numbered = BooleanArray(k)
                        slice.forEachDoubleInBlocks(from, to) { i, v ->
                            val g = codes[i]
                            seen[g] = true
                            if (!v.isNaN() && (!numbered[g] || (if (largest) v > best[g] else v < best[g]))) { best[g] = v; numbered[g] = true }
                        }
                        Partial(best, seen, numbered)
                    }
                    val best = DoubleArray(k)
                    val seen = BooleanArray(k)
                    overBlocks(k, mergeChunks(k, partials.size)) { _, from, to ->
                        for (g in from until to) {
                            var numbered = false
                            var b = 0.0
                            for (p in partials) {
                                if (!p.seen[g]) continue
                                seen[g] = true
                                if (p.numbered[g] && (!numbered || (if (largest) p.best[g] > b else p.best[g] < b))) { b = p.best[g]; numbered = true }
                            }
                            best[g] = if (seen[g] && !numbered) Double.NaN else b
                        }
                    }
                    DoubleColumn(best, NullMask.of(k) { !seen[it] })
                }
                else -> null
            }
        }
        GroupAggregation.Kind.MEDIAN, GroupAggregation.Kind.STD, GroupAggregation.Kind.PERCENTILE, GroupAggregation.Kind.VARIANCE -> {
            if (!numbers) return null
            val grouped = numbersOf.of(a.column, slice, groups, chunks)
            val sizes = grouped.sizes
            val result = DoubleArray(k)
            when (a.kind) {
                GroupAggregation.Kind.MEDIAN, GroupAggregation.Kind.PERCENTILE -> {
                    grouped.overGroups { g, values, start, size ->
                        if (size > 0) result[g] = if (a.kind == GroupAggregation.Kind.PERCENTILE) percentileOf(values, start, start + size, a.percentile)!!
                        else medianOf(values, start, start + size)!!
                    }
                    DoubleColumn(result, NullMask.of(k) { sizes[it] == 0 })
                }
                else -> {
                    val variance = a.kind == GroupAggregation.Kind.VARIANCE
                    grouped.overGroups { g, values, start, size -> result[g] = if (size < 2) Double.NaN else varianceOf(values, start, size).let { if (variance) it else sqrt(it) } }
                    DoubleColumn(result)
                }
            }
        }
        GroupAggregation.Kind.CORR -> {
            val other = source.columnSlice(a.other!!) ?: return null
            if (!numbers || !(other.column is DoubleColumn || other.column is IntColumn || other.column is LongColumn)) return null
            if (slice.plain && other.plain) return correlations(slice, other, codes, k, n, chunks)
            val (xs, xn) = source.doublesOf(a.column, share = true)
            val (ys, yn) = source.doublesOf(a.other, share = true)
            // two passes, as the sequential kernel: the means of the rows where both have a number, then the sums of the products
            val first = overBlocks(n, chunks) { _, from, to ->
                val counts = IntArray(k)
                val sx = DoubleArray(k)
                val sy = DoubleArray(k)
                inBlocks(from, to) { start, end ->
                    for (i in start until end) {
                        if ((xn != null && xn[i]) || (yn != null && yn[i])) continue
                        val g = codes[i]
                        counts[g]++; sx[g] += xs[i]; sy[g] += ys[i]
                    }
                }
                Triple(counts, sx, sy)
            }
            val counts = mergeInts(k, first.map { it.first })
            val mx = mergeDoubles(k, first.map { it.second })
            val my = mergeDoubles(k, first.map { it.third })
            for (g in 0 until k) if (counts[g] > 0) { mx[g] /= counts[g]; my[g] /= counts[g] }
            val second = overBlocks(n, chunks) { _, from, to ->
                val sxy = DoubleArray(k)
                val sxx = DoubleArray(k)
                val syy = DoubleArray(k)
                inBlocks(from, to) { start, end ->
                    for (i in start until end) {
                        if ((xn != null && xn[i]) || (yn != null && yn[i])) continue
                        val g = codes[i]
                        val dx = xs[i] - mx[g]
                        val dy = ys[i] - my[g]
                        sxy[g] += dx * dy; sxx[g] += dx * dx; syy[g] += dy * dy
                    }
                }
                Triple(sxy, sxx, syy)
            }
            val sxy = mergeDoubles(k, second.map { it.first })
            val sxx = mergeDoubles(k, second.map { it.second })
            val syy = mergeDoubles(k, second.map { it.third })
            DoubleColumn(DoubleArray(k) { g -> if (counts[g] < 2) Double.NaN else sxy[g] / sqrt(sxx[g] * syy[g]) })
        }
        else -> null
    }
}

/** Whether the slice is a whole column, in its order, without nulls. */
private val ColumnSlice.plain: Boolean
    get() = addresses == null && when (val c = column) {
        is DoubleColumn -> c.nulls == null
        is IntColumn -> c.nulls == null
        is LongColumn -> c.nulls == null
        else -> false
    }

/** The numbers of a column of numbers ([DoubleColumn], [IntColumn] or [LongColumn]) from [from] until [to], into [into] from 0. */
private fun numbersInto(c: DataColumn<*>, from: Int, to: Int, into: DoubleArray) {
    when (c) {
        is DoubleColumn -> c.values.copyInto(into, 0, from, to)
        is IntColumn -> { val v = c.values; for (i in from until to) into[i - from] = v[i].toDouble() }
        is LongColumn -> { val v = c.values; for (i in from until to) into[i - from] = v[i].toDouble() }
        else -> throw IllegalArgumentException("Not a column of numbers: $c")
    }
}

/**
 * The correlation of two [plain] columns in each group, in two passes as the sequential kernel: the means, then the sums
 * of the products; the numbers read block by block rather than copied as doubles before.
 */
private fun correlations(x: ColumnSlice, y: ColumnSlice, codes: IntArray, k: Int, n: Int, chunks: Int): DataColumn<*> {
    val first = overBlocks(n, chunks) { _, from, to ->
        val counts = IntArray(k)
        val sums = DoubleArray(k * 2)
        val xs = DoubleArray(ROWS_BLOCK)
        val ys = DoubleArray(ROWS_BLOCK)
        inBlocks(from, to) { a, b ->
            numbersInto(x.column, a, b, xs)
            numbersInto(y.column, a, b, ys)
            for (i in a until b) { val g = codes[i]; counts[g]++; sums[g * 2] += xs[i - a]; sums[g * 2 + 1] += ys[i - a] }
        }
        counts to sums
    }
    val counts = mergeInts(k, first.map { it.first })
    val means = mergeDoubles(k * 2, first.map { it.second })
    for (g in 0 until k) if (counts[g] > 0) { means[g * 2] /= counts[g]; means[g * 2 + 1] /= counts[g] }
    val sums = mergeDoubles(k * 3, overBlocks(n, chunks) { _, from, to ->
        val products = DoubleArray(k * 3)
        val xs = DoubleArray(ROWS_BLOCK)
        val ys = DoubleArray(ROWS_BLOCK)
        inBlocks(from, to) { a, b ->
            numbersInto(x.column, a, b, xs)
            numbersInto(y.column, a, b, ys)
            for (i in a until b) {
                val g = codes[i]
                val dx = xs[i - a] - means[g * 2]
                val dy = ys[i - a] - means[g * 2 + 1]
                products[g * 3] += dx * dy; products[g * 3 + 1] += dx * dx; products[g * 3 + 2] += dy * dy
            }
        }
        products
    })
    return DoubleColumn(DoubleArray(k) { g -> if (counts[g] < 2) Double.NaN else sums[g * 3] / sqrt(sums[g * 3 + 1] * sums[g * 3 + 2]) })
}

/** The variance of the [size] values from [start] on, two at least: their mean, then the squares of their distances to it. */
private fun varianceOf(values: DoubleArray, start: Int, size: Int): Double {
    var mean = 0.0
    for (j in start until start + size) mean += values[j]
    mean /= size
    var squares = 0.0
    for (j in start until start + size) squares += (values[j] - mean) * (values[j] - mean)
    return squares / (size - 1)
}

/**
 * The numbers of a column by group, those of each group one after the other in the order of their rows (until a median
 * rearranges them): the groups in parts of about as many numbers, an array each, made by the threads that fill them;
 * those of group g in values[partOf[g]] from starts[g] on, sizes[g] of them.
 *
 * @author Luc Girardin
 */
internal class NumbersByGroup(val sizes: IntArray, val starts: IntArray, val parts: IntArray, val values: List<DoubleArray>) {
    /** Calls [action] with every group, its numbers and where they are, the parts in parallel. */
    inline fun overGroups(crossinline action: (group: Int, values: DoubleArray, start: Int, size: Int) -> Unit) {
        List(values.size) { it }.mapInParallel { p ->
            val part = values[p]
            inBlocks(parts[p], parts[p + 1], 8) { from, to -> for (g in from until to) action(g, part, starts[g], sizes[g]) }
        }
    }
}

/**
 * The [NumbersByGroup] of the last column asked for: an aggregation of the groups after another of the same column
 * (the median and the standard deviation) finds them made.
 *
 * @author Luc Girardin
 */
internal class NumbersByGroupOf {
    private var column: Any? = null
    private var numbers: NumbersByGroup? = null

    fun of(column: Any?, slice: ColumnSlice, groups: Groups, chunks: Int): NumbersByGroup {
        numbers?.let { if (this.column == column) return it }
        numbers = null
        return numbersByGroup(slice, groups, chunks).also { numbers = it; this.column = column }
    }
}

private fun numbersByGroup(slice: ColumnSlice, groups: Groups, chunks: Int): NumbersByGroup {
    val codes = groups.codes
    val n = codes.size
    val k = groups.count
    // counted by chunk, then placed by chunk
    val at = overBlocks(n, chunks) { _, from, to -> IntArray(k).also { counts -> slice.forEachDoubleInBlocks(from, to) { i, _ -> counts[codes[i]]++ } } }
    val sizes = mergeInts(k, at)
    val total = sizes.sumOf { it.toLong() }
    val most = maxOf(1L, total / chunks)
    val partOf = IntArray(k)
    val starts = IntArray(k)
    val parts = IntArrayList(chunks + 2)
    val lengths = IntArrayList(chunks + 1)
    parts.add(0)
    var position = 0
    for (g in 0 until k) {
        if (position >= most) { lengths.add(position); parts.add(g); position = 0 }
        partOf[g] = lengths.size
        starts[g] = position
        position += sizes[g]
    }
    lengths.add(position)
    parts.add(k)
    startsByChunk(at, starts, k)
    val values = List(lengths.size) { it }.mapInParallel { DoubleArray(lengths[it]) }
    val valuesOf = Array(values.size) { values[it] }
    overBlocks(n, chunks) { c, from, to ->
        val s = at[c]
        slice.forEachDoubleInBlocks(from, to) { i, v -> val g = codes[i]; valuesOf[partOf[g]][s[g]++] = v }
    }
    return NumbersByGroup(sizes, starts, parts.toIntArray(), values)
}

/**
 * Makes the [counts] of the rows of each of [k] groups in each chunk where the first of them goes, those of a group in a
 * chunk after those in the chunks before it, from [starts] of the group on. Chunk after chunk (as the arrays are in
 * memory), the groups in ranges in parallel.
 */
internal fun startsByChunk(counts: List<IntArray>, starts: IntArray, k: Int) {
    val next = starts.copyOf()
    overBlocks(k, mergeChunks(k, counts.size)) { _, from, to ->
        for (part in counts) inBlocks(from, to) { a, b -> for (g in a until b) { val count = part[g]; part[g] = next[g]; next[g] += count } }
    }
}

/**
 * The aggregation [a] of many [groups] (too many for partial aggregates of every group in every chunk) in chunks of
 * rows, each aggregating the groups whose first row is in it into the result itself, and setting aside its rows of groups
 * that began in an earlier chunk, aggregated afterwards chunk after chunk: the rows of each group added in their order,
 * as one after the other. Null for another kind of aggregation, a column not held unboxed, or a single chunk.
 */
private fun <C> aggregateByFirstChunks(source: DataFrame<*, C, *>, groups: Groups, a: GroupAggregation<C>): DataColumn<*>? {
    val n = groups.rowCount
    val k = groups.count
    val chunks = ParallelGroups.chunks(n)
    if (chunks < 2) return null
    val codes = groups.codes
    val firsts = groups.firsts
    val slice = a.column?.let { source.columnSlice(it) ?: return null }
    val integers = slice != null && (slice.column is IntColumn || slice.column is LongColumn)
    val numbers = integers || (slice != null && slice.column is DoubleColumn)
    return when (a.kind) {
        GroupAggregation.Kind.COUNT -> IntColumn(IntArray(k).also { counts -> overRowsByFirstChunks(codes, firsts, chunks) { _, g -> counts[g]++ } })
        GroupAggregation.Kind.SUM -> when {
            integers -> {
                val sums = LongArray(k)
                overRowsByFirstChunks(codes, firsts, chunks) { i, g -> slice.forEachLongIn(i, i + 1) { _, v -> sums[g] += v } }
                LongColumn(sums)
            }
            numbers -> {
                val sums = DoubleArray(k)
                overRowsByFirstChunks(codes, firsts, chunks) { i, g -> slice.forEachDoubleIn(i, i + 1) { _, v -> sums[g] += v } }
                DoubleColumn(sums)
            }
            else -> null
        }
        GroupAggregation.Kind.MEAN -> {
            if (!numbers) return null
            val sums = DoubleArray(k)
            val counts = IntArray(k)
            overRowsByFirstChunks(codes, firsts, chunks) { i, g -> slice.forEachDoubleIn(i, i + 1) { _, v -> sums[g] += v; counts[g]++ } }
            DoubleColumn(DoubleArray(k) { if (counts[it] == 0) Double.NaN else sums[it] / counts[it] })
        }
        else -> null
    }
}

/**
 * [add] called with each row of [codes] and its group, in [chunks] in parallel: a group's rows in its first chunk (of
 * [firsts]) there, those in later chunks afterwards, chunk after chunk; the rows of each group in their order.
 */
private inline fun overRowsByFirstChunks(codes: IntArray, firsts: IntArray, chunks: Int, crossinline add: (row: Int, group: Int) -> Unit) {
    val later = overBlocks(codes.size, chunks) { _, from, to ->
        val rows = IntArrayList(16)
        inBlocks(from, to) { a, b ->
            for (i in a until b) {
                val g = codes[i]
                if (firsts[g] >= from) add(i, g) else rows.add(i)
            }
        }
        rows
    }
    for (rows in later) for (j in 0 until rows.size) { val i = rows[j]; add(i, codes[i]) }
}

/** [parallelAggregate] where each of the [n] rows is a group of its own: of its value alone. */
private fun <C> aggregateRows(source: DataFrame<*, C, *>, n: Int, chunks: Int, a: GroupAggregation<C>): DataColumn<*>? {
    if (a.kind == GroupAggregation.Kind.COUNT) return IntColumn(IntArray(n).also { counts -> overBlocks(n, chunks) { _, from, to -> counts.fillInBlocks(1, from, to) } })
    val slice = a.column?.let { source.columnSlice(it) } ?: return null
    val integers = slice.column is IntColumn || slice.column is LongColumn
    if (!integers && slice.column !is DoubleColumn) return null
    return when (a.kind) {
        GroupAggregation.Kind.SUM ->
            if (integers) LongColumn(LongArray(n).also { sums -> overBlocks(n, chunks) { _, from, to -> slice.forEachLongInBlocks(from, to) { i, v -> sums[i] = v } } })
            // added to 0.0, as any sum (0.0 of -0.0)
            else DoubleColumn(DoubleArray(n).also { sums -> overBlocks(n, chunks) { _, from, to -> slice.forEachDoubleInBlocks(from, to) { i, v -> sums[i] = 0.0 + v } } })
        GroupAggregation.Kind.MEAN -> DoubleColumn(DoubleArray(n).also { means ->
            overBlocks(n, chunks) { _, from, to -> inBlocks(from, to) { a, b -> for (i in a until b) means[i] = Double.NaN }; slice.forEachDoubleInBlocks(from, to) { i, v -> means[i] = 0.0 + v } }
        })
        else -> null
    }
}

private class Partial(val best: DoubleArray, val seen: BooleanArray, val numbered: BooleanArray)

/** The chunks of [k] groups in which [parts] partial aggregates of each are merged. */
private fun mergeChunks(k: Int, parts: Int): Int =
    ParallelGroups.chunks(minOf(k.toLong() * parts, Int.MAX_VALUE.toLong()).toInt()).coerceAtMost(maxOf(1, k))

/** The sums of the [partials] by group, added in their order. */
internal fun mergeInts(k: Int, partials: List<IntArray>): IntArray {
    val result = partials[0].copyOf()
    overBlocks(k, mergeChunks(k, partials.size)) { _, from, to -> for (p in 1 until partials.size) { val partial = partials[p]; inBlocks(from, to) { a, b -> for (g in a until b) result[g] += partial[g] } } }
    return result
}

private fun mergeLongs(k: Int, partials: List<LongArray>): LongArray {
    val result = partials[0].copyOf()
    overBlocks(k, mergeChunks(k, partials.size)) { _, from, to -> for (p in 1 until partials.size) { val partial = partials[p]; inBlocks(from, to) { a, b -> for (g in a until b) result[g] += partial[g] } } }
    return result
}

private fun mergeDoubles(k: Int, partials: List<DoubleArray>): DoubleArray {
    val result = partials[0].copyOf()
    overBlocks(k, mergeChunks(k, partials.size)) { _, from, to -> for (p in 1 until partials.size) { val partial = partials[p]; inBlocks(from, to) { a, b -> for (g in a until b) result[g] += partial[g] } } }
    return result
}

// ---------------------------------------------------------------------------------------------------------------------
// Sorting the rows within their groups

/**
 * The addresses of the rows of the [groups] in their order, each group's in the order of their rows: counted by chunk,
 * placed by chunk. The rows of group g from bounds[g] until bounds[g + 1].
 *
 * @author Luc Girardin
 */
internal class GroupedRows(val bounds: IntArray, val rows: IntArray)

internal fun groupedRows(groups: Groups): GroupedRows {
    val n = groups.rowCount
    val k = groups.count
    val codes = groups.codes
    val chunks = if (ParallelGroups.forced) minOf(4, maxOf(1, n)) else ParallelGroups.chunks(n, k.toLong())
    val at = overBlocks(n, chunks) { _, from, to -> IntArray(k).also { counts -> inBlocks(from, to) { a, b -> countRows(codes, a, b, counts) } } }
    val sizes = mergeInts(k, at)
    val bounds = IntArray(k + 1)
    for (g in 0 until k) bounds[g + 1] = bounds[g] + sizes[g]
    startsByChunk(at, bounds, k)
    val rows = IntArray(n)
    overBlocks(n, chunks) { c, from, to -> val s = at[c]; inBlocks(from, to) { a, b -> for (i in a until b) rows[s[codes[i]]++] = i } }
    return GroupedRows(bounds, rows)
}

/**
 * The addresses of the rows of [df] by group (the groups in the order in which they first appear), the rows of each
 * group ordered by the values of the [columns] as [sortedAddresses] orders them (stably, nulls first or last whatever the
 * direction), the groups sorted in parallel: what sorting all the rows and then placing them by group gives. Null where
 * the groups are too few or one too large for it to pay (then sorted at once).
 */
internal fun <C> parallelSortedWithin(df: DataFrame<*, C, *>, groups: Groups, columns: List<C>, descending: List<Boolean>, nullsFirst: List<Boolean>): GroupedRows? {
    val n = groups.rowCount
    val k = groups.count
    val grouped = groupedRows(groups)
    val bounds = grouped.bounds
    if (!ParallelGroups.forced) {
        if (k < MINIMUM_SORTED_GROUPS) return null
        var largest = 0
        for (g in 0 until k) largest = maxOf(largest, bounds[g + 1] - bounds[g])
        if (largest > n / 32) return null
    }
    val rows = grouped.rows
    val groupChunks = ParallelGroups.chunks(k).coerceAtLeast(minOf(k, ParallelGroups.MAXIMUM_CHUNKS))
    // one column of numbers: each group's values gathered once, as keys sorted in a small array of their own
    val slice = if (columns.size == 1) df.columnSlice(columns[0]) else null
    val c = slice?.column
    if (slice != null && (c is DoubleColumn || c is IntColumn || c is LongColumn)) {
        val down = descending[0]
        val first = nullsFirst[0]
        overChunks(k, groupChunks) { _, from, to ->
            val scratch = SortScratch()
            for (g in from until to) sortGroupByKeys(rows, bounds[g], bounds[g + 1], scratch, first, { row -> slice.isNull(row) }) { row ->
                val r = slice.address(row)
                val key = when (c) {
                    is DoubleColumn -> sortableBits(c.values[r])
                    is IntColumn -> c.values[r].toLong() xor Long.MIN_VALUE
                    else -> (c as LongColumn).values[r] xor Long.MIN_VALUE
                }
                if (down) key.inv() else key
            }
        }
        return grouped
    }
    val comparator = rowComparator(sortColumns(df, columns), descending, nullsFirst)
    overChunks(k, groupChunks) { _, from, to ->
        for (g in from until to) sortRange(rows, bounds[g], bounds[g + 1], comparator)
    }
    return grouped
}

private const val MINIMUM_SORTED_GROUPS = 256

/**
 * The values of the [columns] of [df] to sort by ([sortColumn]), read in parallel with many rows. Those computed on demand
 * (an added column, a concatenation) are computed before, one after the other on this thread, the last one first as a
 * sort by them all does: their functions are the caller's, and what they compute is kept without a lock.
 */
private fun <C> sortColumns(df: DataFrame<*, C, *>, columns: List<C>): List<SortColumn> {
    if (columns.size > 1 && ParallelGroups.worth(df.rowCount) && columns.asReversed().map { df.columnSlice(it) }.none { it == null }) {
        return columns.mapInParallel { df.sortColumn(it) }
    }
    return columns.asReversed().map { df.sortColumn(it) }.asReversed()
}

/**
 * The first [n] rows of each of the [groups] of [df] by the values of the [column] (a column of numbers, else null), as
 * [parallelSortedWithin] orders them (stably, nulls first or last), those of each group together, the groups in the
 * order in which they first appear: each group's rows read once, the first [n] kept in order as they come, without
 * sorting the group.
 */
internal fun <C> firstOfGroups(df: DataFrame<*, C, *>, groups: Groups, column: C, descending: Boolean, nullsFirst: Boolean, n: Int): IntArray? {
    val slice = df.columnSlice(column) ?: return null
    val c = slice.column
    if (c !is DoubleColumn && c !is IntColumn && c !is LongColumn) return null
    val k = groups.count
    if (n == 0 || k == 0) return IntArray(0)
    if (slice.plain) firstOfGroupsByChunk(c, groups, descending, n)?.let { return it }
    val grouped = groupedRows(groups)
    val bounds = grouped.bounds
    val rows = grouped.rows
    val starts = IntArray(k + 1)
    for (g in 0 until k) starts[g + 1] = starts[g] + minOf(n, bounds[g + 1] - bounds[g])
    val result = IntArray(starts[k])
    val chunks = if (ParallelGroups.worth(groups.rowCount)) ParallelGroups.chunks(k).coerceAtLeast(minOf(k, ParallelGroups.MAXIMUM_CHUNKS)) else 1
    overChunks(k, chunks) { _, from, to ->
        val keys = LongArray(n)
        val kept = IntArray(n)
        val nulls = IntArray(n)
        for (g in from until to) {
            var m = 0
            var nullCount = 0
            for (j in bounds[g] until bounds[g + 1]) {
                val row = rows[j]
                if (slice.isNull(row)) {
                    if (nullCount < n) nulls[nullCount++] = row
                    continue
                }
                val r = slice.address(row)
                val bits = when (c) {
                    is DoubleColumn -> sortableBits(c.values[r])
                    is IntColumn -> c.values[r].toLong() xor Long.MIN_VALUE
                    else -> (c as LongColumn).values[r] xor Long.MIN_VALUE
                }
                // compared as unsigned: flipped into signed order
                val key = (if (descending) bits.inv() else bits) xor Long.MIN_VALUE
                // kept if among the n smallest so far, after the equal ones (which came first)
                if (m == n && key >= keys[n - 1]) continue
                var i = if (m == n) n - 1 else m++
                while (i > 0 && keys[i - 1] > key) { keys[i] = keys[i - 1]; kept[i] = kept[i - 1]; i-- }
                keys[i] = key
                kept[i] = row
            }
            var p = starts[g]
            val end = starts[g + 1]
            if (nullsFirst) {
                for (i in 0 until nullCount) { if (p == end) break; result[p++] = nulls[i] }
                for (i in 0 until m) { if (p == end) break; result[p++] = kept[i] }
            } else {
                for (i in 0 until m) { if (p == end) break; result[p++] = kept[i] }
                for (i in 0 until nullCount) { if (p == end) break; result[p++] = nulls[i] }
            }
        }
    }
    return result
}

/**
 * [firstOfGroups] of a column [c] of numbers without nulls, the rows read in their order: the first [n] rows of each group
 * kept by each chunk, then the first [n] of those of the chunks. Null where the chunks would be few (many groups).
 */
private fun firstOfGroupsByChunk(c: DataColumn<*>, groups: Groups, descending: Boolean, n: Int): IntArray? {
    val codes = groups.codes
    val rows = codes.size
    val k = groups.count
    if (k.toLong() * n > rows / 8) return null
    val chunks = if (ParallelGroups.forced) minOf(4, rows) else if (ParallelGroups.worth(rows)) ParallelGroups.chunks(rows, k.toLong() * n) else 1
    if (chunks < MINIMUM_DENSE_CHUNKS && !ParallelGroups.forced) return null
    val parts = overBlocks(rows, chunks) { _, from, to ->
        val first = FirstOfGroups(k, n)
        val keys = LongArray(ROWS_BLOCK)
        inBlocks(from, to) { a, b ->
            sortKeys(c, a, b, descending, keys)
            first.add(codes, keys, a, b)
        }
        first
    }
    // those of each group in the later chunks after those of the first
    val first = parts[0]
    overBlocks(k, mergeChunks(k, parts.size)) { _, from, to ->
        for (p in 1 until parts.size) { val part = parts[p]; inBlocks(from, to) { a, b -> first.addAll(part, a, b) } }
    }
    val result = IntArray(first.sizes.sum())
    var j = 0
    for (g in 0 until k) for (i in 0 until first.sizes[g]) result[j++] = first.rows[g * n + i]
    return result
}

/** The keys of the numbers of [c] from [from] until [to] (without nulls), ascending in the order of the values, or [descending], from 0 in [into]. */
private fun sortKeys(c: DataColumn<*>, from: Int, to: Int, descending: Boolean, into: LongArray) {
    val flip = if (descending) -1L else 0L
    when (c) {
        // compared as unsigned: flipped into signed order
        is DoubleColumn -> { val v = c.values; for (i in from until to) into[i - from] = sortableBits(v[i]) xor flip xor Long.MIN_VALUE }
        is IntColumn -> { val v = c.values; for (i in from until to) into[i - from] = v[i].toLong() xor flip }
        is LongColumn -> { val v = c.values; for (i in from until to) into[i - from] = v[i] xor flip }
        else -> throw IllegalArgumentException("Not a column of numbers: $c")
    }
}

/** The [n] rows of the smallest keys of each of [groups] groups among those added, in the order of the keys, of equal ones the first added. */
private class FirstOfGroups(groups: Int, private val n: Int) {
    val sizes = IntArray(groups)
    val rows = IntArray(groups * n)
    private val keys = LongArray(groups * n)

    /** Adds the rows from [from] until [to], of the groups [codes] and the [rowKeys] from 0. */
    fun add(codes: IntArray, rowKeys: LongArray, from: Int, to: Int) {
        for (i in from until to) add(codes[i], rowKeys[i - from], i)
    }

    /** Adds those of the groups from [from] until [to] of [other]. */
    fun addAll(other: FirstOfGroups, from: Int, to: Int) {
        for (g in from until to) for (i in g * n until g * n + other.sizes[g]) add(g, other.keys[i], other.rows[i])
    }

    private fun add(g: Int, key: Long, row: Int) {
        val start = g * n
        val size = sizes[g]
        var i = start + size
        if (size == n) {
            if (key >= keys[i - 1]) return
            i--
        } else sizes[g] = size + 1
        while (i > start && keys[i - 1] > key) { keys[i] = keys[i - 1]; rows[i] = rows[i - 1]; i-- }
        keys[i] = key
        rows[i] = row
    }
}

/**
 * The first row of each of the [groups] of [df] in the order of the values of the [columns] (as [sortedAddresses] orders
 * them: stably, nulls first or last), the groups in the order in which they first appear: found without sorting any. Null
 * for a column of values of several classes, whose comparisons may contradict each other (10 before "5" before 9 before 10):
 * the first row is then what the sort makes of them.
 */
internal fun <C> firstRowsSorted(df: DataFrame<*, C, *>, groups: Groups, columns: List<C>, descending: List<Boolean>, nullsFirst: List<Boolean>): IntArray? {
    val slice = if (columns.size == 1) df.columnSlice(columns[0]) else null
    val c = slice?.column
    if (slice != null && slice.addresses == null) {
        // one column of numbers without nulls: compared where they are
        val down = descending[0]
        if (c is DoubleColumn && c.nulls == null) { val v = c.values; return if (down) firstRows(groups) { a, b -> isBefore(v[b], v[a]) } else firstRows(groups) { a, b -> isBefore(v[a], v[b]) } }
        if (c is IntColumn && c.nulls == null) { val v = c.values; return if (down) firstRows(groups) { a, b -> v[a] > v[b] } else firstRows(groups) { a, b -> v[a] < v[b] } }
        if (c is LongColumn && c.nulls == null) { val v = c.values; return if (down) firstRows(groups) { a, b -> v[a] > v[b] } else firstRows(groups) { a, b -> v[a] < v[b] } }
    }
    val keys = sortColumns(df, columns)
    if (keys.any { it is SortColumn.Objects && !ofOneClass(it.values) }) return null
    val comparator = rowComparator(keys, descending, nullsFirst)
    return firstRows(groups) { a, b -> comparator.compare(a, b) < 0 }
}

/** Whether the [values] that are not null are all of the same class. */
private fun ofOneClass(values: Array<Any?>): Boolean {
    val first = values.firstOrNull { it != null } ?: return true
    val type = first::class
    return values.all { it == null || it::class == type }
}

/** Whether [a] is before [b] in the order of Double.compareTo, which is asked only where < and > do not tell. */
@Suppress("NOTHING_TO_INLINE")
private inline fun isBefore(a: Double, b: Double): Boolean = a < b || (!(a > b) && a.compareTo(b) < 0)

/**
 * The first row of each of the [groups] in an order of the rows ([isBefore]: whether a row comes before another; of those
 * neither of which does, the first). With many rows of each group in a chunk of the rows: that of each group in each
 * chunk, then the first of those of the chunks; else the rows placed by group first, then those of each group read.
 */
private inline fun firstRows(groups: Groups, crossinline isBefore: (row: Int, other: Int) -> Boolean): IntArray {
    val codes = groups.codes
    val n = codes.size
    val k = groups.count
    val chunks = if (ParallelGroups.forced) minOf(4, maxOf(1, n)) else if (ParallelGroups.worth(n)) ParallelGroups.chunks(n) else 1
    if (chunks > 1 && k > n / chunks / MINIMUM_ROWS_PER_GROUP) {
        val grouped = groupedRows(groups)
        val bounds = grouped.bounds
        val rows = grouped.rows
        val firsts = IntArray(k)
        overChunks(k, ParallelGroups.chunks(k).coerceAtLeast(minOf(k, ParallelGroups.MAXIMUM_CHUNKS))) { _, from, to ->
            for (g in from until to) {
                var first = rows[bounds[g]]
                for (j in bounds[g] + 1 until bounds[g + 1]) if (isBefore(rows[j], first)) first = rows[j]
                firsts[g] = first
            }
        }
        return firsts
    }
    val partials = overBlocks(n, chunks) { _, from, to ->
        val rows = IntArray(k).fillInBlocks(-1)
        inBlocks(from, to) { a, b ->
            for (i in a until b) {
                val g = codes[i]
                val first = rows[g]
                if (first < 0 || isBefore(i, first)) rows[g] = i
            }
        }
        rows
    }
    // the rows of the first chunk, then those of the others that come before them
    val firsts = partials[0]
    for (p in 1 until partials.size) {
        val rows = partials[p]
        for (g in 0 until k) if (rows[g] >= 0 && (firsts[g] < 0 || isBefore(rows[g], firsts[g]))) firsts[g] = rows[g]
    }
    return firsts
}

/** The rows of each group in a chunk, on average, from which the first of each is looked for chunk by chunk ([firstRows]). */
private const val MINIMUM_ROWS_PER_GROUP = 8

/**
 * The groups of rows that come group after group, the groups in their order: those of group g from bounds[g] until
 * bounds[g + 1], none empty.
 */
internal fun contiguousGroups(bounds: IntArray): Groups {
    val k = bounds.size - 1
    val n = bounds[k]
    val codes = IntArray(n)
    val chunks = if (ParallelGroups.worth(n)) minOf(k, ParallelGroups.chunks(n)) else 1
    overChunks(k, maxOf(1, chunks)) { _, from, to -> for (g in from until to) codes.fill(g, bounds[g], bounds[g + 1]) }
    return Groups(k, codes, bounds.copyOf(k))
}

/** Compares rows by the [keys], the first one first, as [sortedAddresses] orders them. */
private fun rowComparator(keys: List<SortColumn>, descending: List<Boolean>, nullsFirst: List<Boolean>): IntComparator {
    if (keys.size == 1 && keys[0].nulls == null) {
        // the commonest: one column of numbers without nulls, compared unboxed
        val key = keys[0]
        val down = descending[0]
        when (key) {
            is SortColumn.Doubles -> { val v = key.values; return if (down) IntComparator { a, b -> v[b].compareTo(v[a]) } else IntComparator { a, b -> v[a].compareTo(v[b]) } }
            is SortColumn.Longs -> { val v = key.values; return if (down) IntComparator { a, b -> v[b].compareTo(v[a]) } else IntComparator { a, b -> v[a].compareTo(v[b]) } }
            is SortColumn.Ranks -> { val v = key.ranks; return if (down) IntComparator { a, b -> v[b].compareTo(v[a]) } else IntComparator { a, b -> v[a].compareTo(v[b]) } }
            else -> {}
        }
    }
    return IntComparator { a, b ->
        for (c in keys.indices) {
            val key = keys[c]
            val nulls = key.nulls
            val na = nulls != null && nulls[a]
            val nb = nulls != null && nulls[b]
            val nullSign = if (nullsFirst[c]) -1 else 1
            val result = when {
                na && nb -> 0
                na -> nullSign
                nb -> -nullSign
                descending[c] -> key.compareValues(b, a)
                else -> key.compareValues(a, b)
            }
            if (result != 0) return@IntComparator result
        }
        0
    }
}

/** The arrays of [sortGroupByKeys], reused from group to group. */
private class SortScratch {
    var keys = LongArray(64)
    var rows = IntArray(64)
    var nulls = IntArray(64)
    var order = IntArray(64)

    fun ensure(size: Int) {
        if (keys.size >= size) return
        val capacity = maxOf(size, keys.size * 2)
        keys = LongArray(capacity); rows = IntArray(capacity); nulls = IntArray(capacity); order = IntArray(capacity)
    }
}

/**
 * Sorts the [rows] from [from] until [to] (in ascending order) by the unsigned key of each ([keyOf]) stably: the keys
 * gathered once into a small array, sorted with their rows (equal keys by row, which is their order), the rows without
 * a value ([isNull]) set aside in their order and placed first if [nullsFirst], else last.
 */
private inline fun sortGroupByKeys(rows: IntArray, from: Int, to: Int, scratch: SortScratch, nullsFirst: Boolean, isNull: (row: Int) -> Boolean, keyOf: (row: Int) -> Long) {
    val size = to - from
    if (size < 2) return
    scratch.ensure(size)
    val keys = scratch.keys
    val local = scratch.rows
    val nulls = scratch.nulls
    var m = 0
    var nullCount = 0
    for (j in from until to) {
        val row = rows[j]
        if (isNull(row)) nulls[nullCount++] = row
        else { keys[m] = keyOf(row); local[m] = row; m++ }
    }
    if (m <= 32) {
        for (i in 1 until m) {
            val key = keys[i]
            val row = local[i]
            var j = i - 1
            while (j >= 0 && (keys[j] xor Long.MIN_VALUE) > (key xor Long.MIN_VALUE)) {
                keys[j + 1] = keys[j]; local[j + 1] = local[j]
                j--
            }
            keys[j + 1] = key; local[j + 1] = row
        }
    } else {
        val order = scratch.order
        val positions = ownRows(m)
        stableSort(positions, IntComparator { a, b -> (keys[a] xor Long.MIN_VALUE).compareTo(keys[b] xor Long.MIN_VALUE) })
        for (i in 0 until m) order[i] = local[positions[i]]
        order.copyInto(local, 0, 0, m)
    }
    var j = from
    if (nullsFirst) for (i in 0 until nullCount) rows[j++] = nulls[i]
    for (i in 0 until m) rows[j++] = local[i]
    if (!nullsFirst) for (i in 0 until nullCount) rows[j++] = nulls[i]
}

/** Sorts the [rows] from [from] until [to] by the [comparator], stably. */
private fun sortRange(rows: IntArray, from: Int, to: Int, comparator: IntComparator) {
    if (to - from <= 32) {
        for (i in from + 1 until to) {
            val x = rows[i]
            var j = i - 1
            while (j >= from && comparator.compare(rows[j], x) > 0) {
                rows[j + 1] = rows[j]
                j--
            }
            rows[j + 1] = x
        }
    } else {
        val part = rows.copyOfRange(from, to)
        stableSort(part, comparator)
        part.copyInto(rows, from)
    }
}

/** The first [n] rows of each group of rows that come group after group (group g from bounds[g] until bounds[g + 1]). */
internal fun headOfContiguous(bounds: IntArray, n: Int): IntArray {
    val k = bounds.size - 1
    var size = 0
    for (g in 0 until k) size += minOf(n, bounds[g + 1] - bounds[g])
    val result = IntArray(size)
    var j = 0
    for (g in 0 until k) {
        val end = minOf(bounds[g + 1], bounds[g] + n)
        for (i in bounds[g] until end) result[j++] = i
    }
    return result
}

/**
 * The addresses of the first [n] rows of each of the [groups], in the order of the rows, in chunks: the rows of each
 * group counted by chunk, then each chunk keeping those of its rows that come before the [n]th of their group.
 */
internal fun parallelHead(groups: Groups, n: Int): IntArray {
    val rows = groups.rowCount
    val k = groups.count
    val codes = groups.codes
    val chunks = if (ParallelGroups.forced) minOf(4, maxOf(1, rows)) else ParallelGroups.chunks(rows, k.toLong())
    val counts = overBlocks(rows, chunks) { _, from, to -> IntArray(k).also { c -> inBlocks(from, to) { a, b -> countRows(codes, a, b, c) } } }
    // the rows of each group before each chunk, as many as n at most
    val before = Array(chunks) { IntArray(k) }
    overChunks(k, ParallelGroups.chunks(k)) { _, from, to ->
        for (g in from until to) {
            var seen = 0
            for (c in 0 until chunks) { before[c][g] = seen; seen = minOf(n, seen + counts[c][g]) }
        }
    }
    val kept = overChunks(rows, chunks) { c, from, to ->
        val taken = before[c]
        val list = IntArrayList(minOf(to - from, k * n) + 1)
        for (i in from until to) {
            val g = codes[i]
            if (taken[g] < n) { taken[g]++; list.add(i) }
        }
        list.toIntArray()
    }
    val result = IntArray(kept.sumOf { it.size })
    var position = 0
    for (part in kept) { part.copyInto(result, position); position += part.size }
    return result
}

