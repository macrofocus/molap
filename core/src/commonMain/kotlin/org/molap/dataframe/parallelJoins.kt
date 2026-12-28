/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/*
 * The joins on equal keys in chunks of rows, computed in parallel where [mapInParallel] is (the JVM, native), from
 * [ParallelGroups.minimumRows] rows: the keys read, the rows of the left matched with those of the right, and the
 * pairs of rows made, the same pairs in the same order as one after the other.
 */

/** The chunks for [n] rows of a join: one where it does not pay. */
internal fun joinChunks(n: Int): Int = if (n > 0 && ParallelGroups.worth(n)) ParallelGroups.chunks(n) else 1

/**
 * The integers of the [slice] as longs (0 where null) and where they are null (null if none), read in chunks; null if
 * the column is not of integers.
 */
internal fun integersOf(slice: ColumnSlice): Pair<LongArray, BooleanArray?>? {
    val c = slice.column
    if (c !is IntColumn && c !is LongColumn) return null
    val n = slice.size
    val longs = LongArray(n)
    val chunks = joinChunks(n)
    if (slice.addresses == null && c is IntColumn && c.nulls == null) {
        val values = c.values
        overRows(n, chunks) { from, to -> for (i in from until to) longs[i] = values[i].toLong() }
        return longs to null
    }
    val nullCounts = overBlocks(n, chunks) { _, from, to ->
        val count = IntArray(1)
        inBlocks(from, to) { a, b ->
            for (i in a until b) {
                val r = slice.address(i)
                if (r < 0 || c.isNull(r)) count[0]++
                else longs[i] = if (c is IntColumn) c.values[r].toLong() else (c as LongColumn).values[r]
            }
        }
        count[0]
    }
    if (nullCounts.sum() == 0) return longs to null
    val nulls = BooleanArray(n)
    overRows(n, chunks) { from, to -> for (i in from until to) nulls[i] = slice.isNull(i) }
    return longs to nulls
}

/** [heads] of [count] left rows: for each, [head] of it (the first row of the right that matches it, -1 if none), in chunks. */
internal inline fun headsInChunks(count: Int, crossinline head: (Int) -> Int): IntArray {
    val heads = IntArray(count)
    overRows(count, joinChunks(count)) { from, to -> for (i in from until to) heads[i] = head(i) }
    return heads
}

/**
 * What [joinHeads] finds: for each left row the first right row of its key ([heads], -1 if none), and for each right row
 * the next one of its key ([next], -1 if none); [next] null where each key is of one right row at most ([component2]
 * makes it then).
 *
 * @author Luc Girardin
 */
internal class JoinHeads(val heads: IntArray, val next: IntArray?, private val rightCount: Int) {
    operator fun component1(): IntArray = heads
    operator fun component2(): IntArray = next ?: noRows(rightCount)
}

/**
 * The rows of a join: row r pairs the left row of address left[r] with the right one of right[r] (-1: none); [left] null
 * where every left row is there once, in its order.
 *
 * @author Luc Girardin
 */
internal class JoinPairs(val left: IntArray?, val right: IntArray)

/**
 * The pairs of rows of an equi-join from its [heads]: each left row with every right row it matches in their order, and
 * alone ([keepLeft]) if none; the left rows in their order. The right rows paired marked in [matched]. In chunks of left
 * rows: the pairs of each chunk counted, then made where they go.
 */
internal fun joinPairs(heads: JoinHeads, keepLeft: Boolean, matched: BooleanArray?, mostRows: Int = Int.MAX_VALUE): JoinPairs {
    val next = heads.next ?: return joinPairs(heads.heads, keepLeft, matched)
    @Suppress("NAME_SHADOWING")
    val heads = heads.heads
    val n = heads.size
    val chunks = joinChunks(n)
    val counts = overBlocks(n, chunks) { _, from, to ->
        val count = LongArray(1)
        inBlocks(from, to) { a, b ->
            var k = 0L
            for (i in a until b) {
                // too many already: not counted to the end, which can take minutes
                if (count[0] + k > mostRows) break
                var j = heads[i]
                if (j < 0) { if (keepLeft) k++ }
                else while (j >= 0) { k++; j = next[j] }
            }
            count[0] += k
        }
        count[0]
    }
    val offsets = LongArray(chunks + 1)
    for (c in 0 until chunks) offsets[c + 1] = offsets[c] + counts[c]
    require(offsets[chunks] <= mostRows) { "A join of more than $mostRows rows" }
    val size = offsets[chunks].toInt()
    val (left, right) = twoArrays(size, chunks)
    overBlocks(n, chunks) { c, from, to ->
        val at = intArrayOf(offsets[c].toInt())
        inBlocks(from, to) { a, b ->
            var r = at[0]
            for (i in a until b) {
                var j = heads[i]
                if (j < 0) {
                    if (keepLeft) { left[r] = i; right[r] = -1; r++ }
                } else {
                    while (j >= 0) {
                        left[r] = i; right[r] = j; r++
                        // the same true from any thread
                        if (matched != null) matched[j] = true
                        j = next[j]
                    }
                }
            }
            at[0] = r
        }
    }
    return JoinPairs(left, right)
}

/** [joinPairs] where a left row matches one right row at most: that of [heads], -1 if none. */
private fun joinPairs(heads: IntArray, keepLeft: Boolean, matched: BooleanArray?): JoinPairs {
    val n = heads.size
    val chunks = joinChunks(n)
    // the same true from any thread
    if (matched != null) overRows(n, chunks) { from, to -> for (i in from until to) { val j = heads[i]; if (j >= 0) matched[j] = true } }
    if (keepLeft) return JoinPairs(null, heads)
    val offsets = IntArray(chunks + 1)
    overBlocks(n, chunks) { c, from, to ->
        val count = IntArray(1)
        inBlocks(from, to) { a, b -> count[0] += countOfRows(heads, a, b) }
        offsets[c + 1] = count[0]
    }
    for (c in 0 until chunks) offsets[c + 1] += offsets[c]
    val size = offsets[chunks]
    if (size == n) return JoinPairs(null, heads)
    val (left, right) = twoArrays(size, chunks)
    overBlocks(n, chunks) { c, from, to ->
        val at = intArrayOf(offsets[c])
        inBlocks(from, to) { a, b ->
            var r = at[0]
            for (i in a until b) {
                val j = heads[i]
                if (j >= 0) { left[r] = i; right[r] = j; r++ }
            }
            at[0] = r
        }
    }
    return JoinPairs(left, right)
}

/** Two arrays of [size], large ones by two threads: an array is cleared by the thread that makes it, 10 ms for ten million rows. */
private fun twoArrays(size: Int, chunks: Int): List<IntArray> =
    if (chunks > 1) List(2) { size }.mapInParallel { IntArray(it) } else List(2) { IntArray(size) }

/** How many of rows[from until to] are not -1. */
private fun countOfRows(rows: IntArray, from: Int, to: Int): Int {
    var missing = 0
    for (i in from until to) missing += rows[i] ushr 31
    return to - from - missing
}

/**
 * [joinHeads] of keys of ints within a range not much wider than their number on the right, each of one row there at
 * most (the key of a table, the commonest join): the row of each key written at its place in the range, from any thread,
 * then every right row found where it was written, or else its key is of several rows. Null for other keys.
 */
internal fun uniqueJoinHeads(left: ColumnSlice, right: ColumnSlice): JoinHeads? {
    val l = left.column as? IntColumn ?: return null
    val r = right.column as? IntColumn ?: return null
    // of the plain columns of a table; of a view of its rows, as the other keys
    if (right.addresses != null || r.nulls != null) return null
    val rightValues = r.values
    val m = rightValues.size
    if (m == 0) return null
    val chunks = joinChunks(m)
    val ranges = overBlocks(m, chunks) { _, from, to ->
        val range = intArrayOf(Int.MAX_VALUE, Int.MIN_VALUE)
        inBlocks(from, to) { a, b -> rangeOf(rightValues, a, b, range) }
        range
    }
    val min = ranges.minOf { it[0] }
    val width = ranges.maxOf { it[1] }.toLong() - min + 1
    if (width > 2L * m + 1024 || width > Int.MAX_VALUE - 8) return null
    // the row of each key, + 1 (0: none)
    val rows = IntArray(width.toInt())
    overRows(m, chunks) { from, to -> for (j in from until to) rows[rightValues[j] - min] = j + 1 }
    val several = overBlocks(m, chunks) { _, from, to ->
        val others = IntArray(1)
        inBlocks(from, to) { a, b -> if (others[0] == 0) others[0] = othersOf(rightValues, min, rows, a, b) }
        others[0] != 0
    }
    if (several.any { it }) return null
    val addresses = left.addresses
    val nulls = l.nulls
    val values = l.values
    val limit = rows.size + Int.MIN_VALUE
    val n = left.size
    val heads = IntArray(n)
    overRows(n, joinChunks(n)) { from, to ->
        // a key out of the range: its offset from the smallest beyond the range, as unsigned
        if (addresses == null && nulls == null) for (i in from until to) {
            val k = values[i] - min
            heads[i] = if (k + Int.MIN_VALUE < limit) rows[k] - 1 else -1
        } else for (i in from until to) {
            val a = if (addresses == null) i else addresses[i]
            heads[i] = if (a < 0 || (nulls != null && nulls[a])) -1 else {
                val k = values[a] - min
                if (k + Int.MIN_VALUE < limit) rows[k] - 1 else -1
            }
        }
    }
    return JoinHeads(heads, null, m)
}

/** The smaller of range[0] and the smallest of values[from until to], and the larger of range[1] and their largest. */
internal fun rangeOf(values: IntArray, from: Int, to: Int, range: IntArray) {
    var min = range[0]
    var max = range[1]
    for (i in from until to) {
        val v = values[i]
        min = minOf(min, v)
        max = maxOf(max, v)
    }
    range[0] = min
    range[1] = max
}

/** 0 if rows[values[j] - min] is j + 1 for each j from [from] until [to]. */
private fun othersOf(values: IntArray, min: Int, rows: IntArray, from: Int, to: Int): Int {
    var others = 0
    for (j in from until to) others = others or (rows[values[j] - min] xor (j + 1))
    return others
}

// ---------------------------------------------------------------------------------------------------------------------
// The table of the right rows, built in partitions

/**
 * [joinHeads] of keys of integers with many rows on the right, the table of the right built in partitions of its keys
 * (by range where the keys are within a range not much wider than their number, else by a hash), each partition by a
 * thread in the order of its rows: the same first rows and next rows as built one row after the other. Null where it
 * does not pay (then built at once).
 */
internal fun partitionedJoinHeads(left: Pair<LongArray, BooleanArray?>, right: Pair<LongArray, BooleanArray?>): JoinHeads? {
    val (rightValues, rightNulls) = right
    val (leftValues, leftNulls) = left
    val m = rightValues.size
    if (m == 0 || !ParallelGroups.worth(m)) return null
    val chunks = joinChunks(m).coerceAtLeast(if (ParallelGroups.forced) minOf(4, m) else 1)
    val ranges = overBlocks(m, chunks) { _, from, to ->
        val range = longArrayOf(Long.MAX_VALUE, Long.MIN_VALUE)
        inBlocks(from, to) { a, b ->
            var min = range[0]
            var max = range[1]
            for (j in a until b) {
                if (rightNulls != null && rightNulls[j]) continue
                val v = rightValues[j]
                if (v < min) min = v
                if (v > max) max = v
            }
            range[0] = min
            range[1] = max
        }
        range
    }
    val min = ranges.minOf { it[0] }
    val max = ranges.maxOf { it[1] }
    val next = IntArray(m)
    overBlocks(m, chunks) { _, from, to -> next.fillInBlocks(-1, from, to) }
    if (min > max) return JoinHeads(noRows(leftValues.size), next, m)
    // as the sequential kernel: (max - min negative: overflowed, the keys spread over almost all of Long)
    val dense = max - min in 0 until 2L * m + 1024
    val partitions = 1 shl JOIN_PARTITION_BITS
    val range = if (dense) max - min + 1 else 0L
    val shift = if (dense) maxOf(0, 64 - (range - 1).countLeadingZeroBits() - JOIN_PARTITION_BITS) else 0
    fun partitionOf(v: Long): Int = if (dense) ((v - min) ushr shift).toInt() else hashPartition(v, JOIN_PARTITION_BITS)
    // the rows of the right by partition, in their order (nulls in none: they match no row)
    val histograms = overBlocks(m, chunks) { _, from, to ->
        IntArray(partitions).also { h -> inBlocks(from, to) { a, b -> for (j in a until b) if (rightNulls == null || !rightNulls[j]) h[partitionOf(rightValues[j])]++ } }
    }
    val starts = Array(chunks) { IntArray(partitions) }
    val bounds = IntArray(partitions + 1)
    var position = 0
    for (p in 0 until partitions) {
        bounds[p] = position
        for (c in 0 until chunks) { starts[c][p] = position; position += histograms[c][p] }
    }
    bounds[partitions] = position
    val order = IntArray(position)
    overBlocks(m, chunks) { c, from, to ->
        val s = starts[c]
        inBlocks(from, to) { a, b -> for (j in a until b) if (rightNulls == null || !rightNulls[j]) order[s[partitionOf(rightValues[j])]++] = j }
    }
    if (dense) {
        // the first and last row of each key at key - min, each partition its range of keys
        val firsts = IntArray(range.toInt())
        val lasts = IntArray(range.toInt())
        overBlocks(range.toInt(), joinChunks(range.toInt()).coerceAtLeast(1)) { _, from, to -> firsts.fillInBlocks(-1, from, to) }
        List(partitions) { it }.mapInParallel { p ->
            inBlocks(bounds[p], bounds[p + 1]) { a, b ->
                for (o in a until b) {
                    val j = order[o]
                    val k = (rightValues[j] - min).toInt()
                    if (firsts[k] < 0) firsts[k] = j else next[lasts[k]] = j
                    lasts[k] = j
                }
            }
        }
        val heads = headsInChunks(leftValues.size) { i ->
            val v = leftValues[i]
            if ((leftNulls != null && leftNulls[i]) || v < min || v > max) -1 else firsts[(v - min).toInt()]
        }
        return JoinHeads(heads, next, m)
    }
    // each partition its keys, numbered as they first appear in it, with their first and last row
    val tables = List(partitions) { it }.mapInParallel { p ->
        val ids = LongIntMap(maxOf(16, bounds[p + 1] - bounds[p]))
        val firsts = IntArrayList(16)
        val lasts = IntArrayList(16)
        inBlocks(bounds[p], bounds[p + 1]) { a, b ->
            for (o in a until b) {
                val j = order[o]
                val count = firsts.size
                val id = ids.getOrPut(rightValues[j], count)
                if (id == count) { firsts.add(j); lasts.add(j) } else { next[lasts[id]] = j; lasts[id] = j }
            }
        }
        ids to firsts.toIntArray()
    }
    val heads = headsInChunks(leftValues.size) { i ->
        if (leftNulls != null && leftNulls[i]) -1 else {
            val v = leftValues[i]
            val (ids, firsts) = tables[hashPartition(v, JOIN_PARTITION_BITS)]
            ids.get(v).let { id -> if (id < 0) -1 else firsts[id] }
        }
    }
    return JoinHeads(heads, next, m)
}

private const val JOIN_PARTITION_BITS = 6

// ---------------------------------------------------------------------------------------------------------------------
// The columns of a join gathered

/** The [addresses] of the rows of the [outer] addresses (-1: none), in chunks where there are many. */
internal fun remapInChunks(addresses: IntArray, outer: IntArray): IntArray {
    val result = IntArray(outer.size)
    overRows(outer.size, joinChunks(outer.size)) { from, to ->
        for (i in from until to) { val o = outer[i]; result[i] = if (o < 0) -1 else addresses[o] }
    }
    return result
}

/**
 * The values of each slice ([gathersInChunks] true of its column, its addresses of [n] rows, -1: null) as a column of
 * its own: all gathered in one parallel call, in chunks of whole words of 64 rows of the nulls, each chunk of a column
 * writing its values and its words of nulls (one call rather than one per column and one per mask: on Kotlin/Native a
 * call costs its threads' waking up, as much as a small gather).
 */
internal fun gatherColumnsInChunks(slices: List<ColumnSlice>, n: Int): List<DataColumn<*>> {
    val perColumn = maxOf(1, (joinChunks(n) + slices.size - 1) / slices.size)
    val size = ((n + perColumn - 1) / perColumn + 63) and 63.inv()
    val count = (n + size - 1) / size
    val values: List<Any> = slices.map { s ->
        when (s.column) {
            is DoubleColumn -> DoubleArray(n)
            is LongColumn -> LongArray(n)
            else -> IntArray(n)
        }
    }
    val bits = slices.map { if (it.column is DictionaryColumn<*>) null else LongArray((n + 63) ushr 6) }
    val nulls = (0 until slices.size * count).toList().mapInParallel { t ->
        val k = t / count
        val from = (t % count) * size
        val to = minOf(n, from + size)
        val a = slices[k].addresses!!
        val b = bits[k]
        when (val c = slices[k].column) {
            is DoubleColumn -> {
                val v = values[k] as DoubleArray
                val x = c.values
                gatherRange(a, from, to, c.nulls, b) { i, r -> v[i] = x[r] }
            }
            is IntColumn -> {
                val v = values[k] as IntArray
                val x = c.values
                gatherRange(a, from, to, c.nulls, b) { i, r -> v[i] = x[r] }
            }
            is LongColumn -> {
                val v = values[k] as LongArray
                val x = c.values
                gatherRange(a, from, to, c.nulls, b) { i, r -> v[i] = x[r] }
            }
            is DictionaryColumn<*> -> {
                val v = values[k] as IntArray
                val codes = c.codes
                for (i in from until to) { val r = a[i]; v[i] = if (r < 0) -1 else codes[r] }
                false
            }
            else -> error("not gathered in chunks: ${c::class}")
        }
    }
    return slices.indices.map { k ->
        val mask = if ((0 until count).any { nulls[k * count + it] }) NullMask.create(bits[k]!!) else null
        when (val c = slices[k].column) {
            is DoubleColumn -> DoubleColumn(values[k] as DoubleArray, mask)
            is IntColumn -> IntColumn(values[k] as IntArray, mask)
            is LongColumn -> LongColumn(values[k] as LongArray, mask)
            is DictionaryColumn<*> -> DictionaryColumn(values[k] as IntArray, c.dictionary, c.type)
            else -> error("not gathered in chunks: ${c::class}")
        }
    }
}

/** [set] each row [from] until [to] at its address in [a]; the null ones (-1, or null in [nulls]) in [bits]; whether any. */
private inline fun gatherRange(a: IntArray, from: Int, to: Int, nulls: NullMask?, bits: LongArray?, set: (Int, Int) -> Unit): Boolean {
    var any = false
    for (i in from until to) {
        val r = a[i]
        if (r >= 0) set(i, r)
        if (r < 0 || (nulls != null && nulls[r])) {
            bits!![i ushr 6] = bits[i ushr 6] or (1L shl (i and 63))
            any = true
        }
    }
    return any
}

/** Whether [gatherInChunks] gathers [n] values of the [column] in chunks. */
internal fun gathersInChunks(column: DataColumn<*>, n: Int): Boolean =
    (column is DoubleColumn || column is IntColumn || column is LongColumn || column is DictionaryColumn<*>) && joinChunks(n) > 1

/**
 * The values of the [column] at the [addresses] (-1: null), as a column of their own, gathered in chunks (the nulls by
 * words of 64 rows, each written by one chunk); null for a column of another kind (then gathered at once).
 */
internal fun gatherInChunks(column: DataColumn<*>, addresses: IntArray): DataColumn<*>? {
    val n = addresses.size
    // smaller chunks than of rows read in their order: most reads wait for memory
    val chunks = if (joinChunks(n) < 2) 1 else ParallelGroups.chunks(minOf(n * 8L, Int.MAX_VALUE.toLong()).toInt()).coerceAtMost(n)
    if (chunks < 2) return null
    return when (column) {
        is DoubleColumn -> {
            val values = column.values
            val v = DoubleArray(n)
            val missing = gatheredRows(addresses, chunks) { from, to ->
                var any = 0
                for (i in from until to) { val a = addresses[i]; any = any or a; v[i] = if (a < 0) 0.0 else values[a] }
                any
            }
            DoubleColumn(v, if (missing || column.nulls != null) nullsInChunks(addresses, column.nulls) else null)
        }
        is IntColumn -> {
            val values = column.values
            val v = IntArray(n)
            val missing = gatheredRows(addresses, chunks) { from, to ->
                var any = 0
                for (i in from until to) { val a = addresses[i]; any = any or a; v[i] = if (a < 0) 0 else values[a] }
                any
            }
            IntColumn(v, if (missing || column.nulls != null) nullsInChunks(addresses, column.nulls) else null)
        }
        is LongColumn -> {
            val values = column.values
            val v = LongArray(n)
            val missing = gatheredRows(addresses, chunks) { from, to ->
                var any = 0
                for (i in from until to) { val a = addresses[i]; any = any or a; v[i] = if (a < 0) 0L else values[a] }
                any
            }
            LongColumn(v, if (missing || column.nulls != null) nullsInChunks(addresses, column.nulls) else null)
        }
        is DictionaryColumn<*> -> {
            val codes = column.codes
            val v = IntArray(n)
            overRows(n, chunks) { from, to -> for (i in from until to) { val a = addresses[i]; v[i] = if (a < 0) -1 else codes[a] } }
            DictionaryColumn(v, column.dictionary, column.type)
        }
        is ObjectColumn<*> -> {
            val values = column.values
            val v = arrayOfNulls<Any?>(n)
            overRows(n, chunks) { from, to -> for (i in from until to) { val a = addresses[i]; if (a >= 0) v[i] = values[a] } }
            ObjectColumn<Any?>(v, column.type)
        }
        else -> null
    }
}

/** Gathers a block of rows, and gives the bits set in any of their addresses: negative if one is -1. */
private fun interface GatherBlock {
    fun rows(from: Int, to: Int): Int
}

/** [gather] over the [addresses], in [chunks] of blocks in parallel; whether one of them is -1 (a row of nulls). */
private fun gatheredRows(addresses: IntArray, chunks: Int, gather: GatherBlock): Boolean =
    overBlocks(addresses.size, chunks) { _, from, to ->
        var any = 0
        var i = from
        while (i < to) {
            val next = if (to - i > ROWS_BLOCK) i + ROWS_BLOCK else to
            any = any or gather.rows(i, next)
            i = next
        }
        any
    }.any { it < 0 }

/** The mask of the values at the [addresses] of a column of the mask [nulls] (-1: null). */
private fun nullsInChunks(addresses: IntArray, nulls: NullMask?): NullMask? =
    maskInChunks(addresses.size) { bits, from, to -> nullWords(addresses, nulls, bits, from, to) }

/**
 * Puts the words of a mask from one until another where they go; the bits set in any of them.
 *
 * @author Luc Girardin
 */
internal fun interface MaskWords {
    fun into(bits: LongArray, from: Int, to: Int): Long
}

/** The mask of [n] rows made of [words] of 64 rows, in chunks in parallel; null if no bit is set. */
internal fun maskInChunks(n: Int, words: MaskWords): NullMask? {
    val count = (n + 63) ushr 6
    if (count == 0) return null
    val bits = LongArray(count)
    val any = overBlocks(count, minOf(count, joinChunks(n))) { _, from, to ->
        val set = LongArray(1)
        inBlocks(from, to, ROWS_BLOCK / 64, { a, b -> set[0] = set[0] or words.into(bits, a, b) }, words)
        set[0]
    }
    return if (any.any { it != 0L }) NullMask.create(bits) else null
}

/** The mask of the rows of which the flag is set, in chunks; null if none is. */
internal fun flagMask(flags: BooleanArray): NullMask? = maskInChunks(flags.size) { bits, from, to ->
    var any = 0L
    for (w in from until to) {
        var word = 0L
        for (i in w shl 6 until minOf(flags.size, (w + 1) shl 6)) word = word or ((if (flags[i]) 1L else 0L) shl (i and 63))
        bits[w] = word
        any = any or word
    }
    any
}

/** The mask of the [values] that are NaN, in chunks; null if none is. */
internal fun nanMask(values: DoubleArray): NullMask? = maskInChunks(values.size) { bits, from, to ->
    var any = 0L
    for (w in from until to) {
        var word = 0L
        for (i in w shl 6 until minOf(values.size, (w + 1) shl 6)) word = word or ((if (values[i].isNaN()) 1L else 0L) shl (i and 63))
        bits[w] = word
        any = any or word
    }
    any
}

/** The words of [nullsInChunks] from [from] until [to]: put without asking whether a bit is set, few of them being. */
private fun nullWords(addresses: IntArray, nulls: NullMask?, bits: LongArray, from: Int, to: Int): Long {
    var any = 0L
    for (w in from until to) {
        var word = 0L
        val start = w shl 6
        val end = minOf(addresses.size, start + 64)
        // without nulls in the column, only the missing rows (-1): the sign bit of each, without a branch
        if (nulls == null) for (i in start until end) word = word or ((addresses[i] ushr 31).toLong() shl (i and 63))
        else for (i in start until end) {
            val a = addresses[i]
            if (a < 0 || nulls[a]) word = word or (1L shl (i and 63))
        }
        bits[w] = word
        any = any or word
    }
    return any
}
