/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.collection.UniversalComparator
import org.molap.platform.sharedLazy

/*
 * The kernels of the operations on columns: the rows sorted by the values of columns and the rows coded by their
 * groups, on primitive arrays read once per column (from a ColumnSlice when the data frame gives one), rather than
 * through a comparator or a hash of the values read cell by cell.
 */

// ---------------------------------------------------------------------------------------------------------------------
// Sorting

/**
 * Compares two rows by their addresses.
 *
 * @author Luc Girardin
 */
internal fun interface IntComparator {
    fun compare(a: Int, b: Int): Int
}

/**
 * Sorts [indices] by [comparator], stably (rows that compare equal keep their order): a merge sort of runs sorted by
 * insertion, on primitive arrays.
 */
internal fun stableSort(indices: IntArray, comparator: IntComparator) {
    val n = indices.size
    if (n < 2) return
    val run = 32
    var start = 0
    while (start < n) {
        val end = minOf(n, start + run)
        for (i in start + 1 until end) {
            val x = indices[i]
            var j = i - 1
            while (j >= start && comparator.compare(indices[j], x) > 0) {
                indices[j + 1] = indices[j]
                j--
            }
            indices[j + 1] = x
        }
        start = end
    }
    var from = indices
    var to = IntArray(n)
    var width = run
    while (width < n) {
        var low = 0
        while (low < n) {
            val middle = minOf(n, low + width)
            val high = minOf(n, low + 2 * width)
            if (middle >= high || comparator.compare(from[middle - 1], from[middle]) <= 0) {
                // already in order (or nothing to merge): copied as they are
                from.copyInto(to, low, low, high)
            } else {
                var i = low
                var j = middle
                var k = low
                while (i < middle && j < high) {
                    if (comparator.compare(from[j], from[i]) < 0) to[k++] = from[j++] else to[k++] = from[i++]
                }
                while (i < middle) to[k++] = from[i++]
                while (j < high) to[k++] = from[j++]
            }
            low = high
        }
        val swap = from
        from = to
        to = swap
        width *= 2
    }
    if (from !== indices) from.copyInto(indices)
}

/**
 * The chunks for a counting sort of [n] rows by keys from 0 until [range], each with counts of its own; 0 where the range
 * is too wide for it to pay (then sorted digit by digit: [sortedByKeys]).
 */
private fun countingChunks(n: Int, range: Long): Int = when {
    range <= 1L shl DIGIT_BITS -> sortingChunks(n)
    range > 4L * n + 16 -> 0
    !ParallelGroups.worth(n) -> 1
    else -> denseChunks(n, range.toInt()).let { if (it >= minOf(MINIMUM_DENSE_CHUNKS, ParallelGroups.chunks(n))) it else 0 }
}

/** The chunks of [n] rows for the kernels of a sort: one where the chunked kernels are not used. */
private fun sortingChunks(n: Int): Int = if (ParallelGroups.worth(n)) ParallelGroups.chunks(n) else 1

/** The bits of the keys sorted in a pass of [sortedByKeys]. */
private const val DIGIT_BITS = 11

/**
 * The rows from 0 until the size of [codes] sorted by the keys of their codes, stably: the key of code c in
 * keyOf[c + 1] (that of no value, -1, in keyOf[0]), from 0 until [range]. The rows of each key counted by chunk, then
 * placed by chunk after those of the smaller keys and those of the same key in the chunks before; without the key of
 * each row where the range allows.
 */
private fun sortedByCodes(codes: IntArray, keyOf: IntArray, range: Int, n: Int): IntArray {
    val chunks = countingChunks(n, range.toLong())
    if (chunks == 0) return sortedByKeys(null, keysOfCodes(codes, keyOf, null, null, n), range.toLong())
    val counts = overChunks(n, chunks) { _, from, to -> countCodes(codes, keyOf, range, from, to) }
    countsToStarts(counts, range)
    val sorted = IntArray(n)
    overChunks(n, chunks) { c, from, to -> placeByCode(codes, keyOf, counts[c], sorted, from, to) }
    return sorted
}

/**
 * The keys (of [keyOf], as [sortedByCodes]) of the rows of the [order] (all in theirs if null), the code of a row that of
 * its address among [addresses] (the row itself if null; -1: no value).
 */
private fun keysOfCodes(codes: IntArray, keyOf: IntArray, addresses: IntArray?, order: IntArray?, n: Int): IntArray {
    val keys = IntArray(n)
    overChunks(n, sortingChunks(n)) { _, from, to ->
        if (addresses == null) gatherKeys(codes, keyOf, order, keys, from, to) else gatherKeysOfView(codes, keyOf, addresses, order, keys, from, to)
    }
    return keys
}

private fun gatherKeys(codes: IntArray, keyOf: IntArray, order: IntArray?, keys: IntArray, from: Int, to: Int) {
    if (order == null) for (j in from until to) keys[j] = keyOf[codes[j] + 1]
    else for (j in from until to) keys[j] = keyOf[codes[order[j]] + 1]
}

private fun gatherKeysOfView(codes: IntArray, keyOf: IntArray, addresses: IntArray, order: IntArray?, keys: IntArray, from: Int, to: Int) {
    for (j in from until to) {
        val a = addresses[if (order == null) j else order[j]]
        keys[j] = keyOf[if (a < 0) 0 else codes[a] + 1]
    }
}

private fun countCodes(codes: IntArray, keyOf: IntArray, range: Int, from: Int, to: Int): IntArray {
    val counts = IntArray(range)
    for (i in from until to) counts[keyOf[codes[i] + 1]]++
    return counts
}

private fun placeByCode(codes: IntArray, keyOf: IntArray, starts: IntArray, sorted: IntArray, from: Int, to: Int) {
    for (i in from until to) sorted[starts[keyOf[codes[i] + 1]]++] = i
}

/** The [counts] of each key in each chunk turned into where the rows of the key in the chunk start, stably. */
private fun countsToStarts(counts: List<IntArray>, range: Int) {
    var position = 0
    for (k in 0 until range) for (c in counts.indices) { val count = counts[c][k]; counts[c][k] = position; position += count }
}

/**
 * The [rows] (from 0 on if null) sorted by their unsigned [keys] (keys[j] that of the j-th, from 0 until [range], at most
 * 2^32), stably, in chunks: a counting sort where the range allows ([countingChunks]), else one for each digit of the
 * keys, the least significant first. [keys] and [rows] are left as they are.
 */
private fun sortedByKeys(rows: IntArray?, keys: IntArray, range: Long): IntArray {
    val n = keys.size
    val once = countingChunks(n, range)
    val chunks = if (once > 0) once else sortingChunks(n)
    if (inOrder(keys)) return rows ?: ownRows(n)
    val bits = 64 - (range - 1).countLeadingZeroBits()
    val passes = if (once > 0) 1 else (bits + DIGIT_BITS - 1) / DIGIT_BITS
    val digit = if (once > 0) 0 else (bits + passes - 1) / passes
    val mask = if (once > 0) -1 else (1 shl digit) - 1
    var fromRows = rows
    var fromKeys = keys
    for (pass in 0 until passes) {
        val shift = pass * digit
        val fr = fromRows
        val fk = fromKeys
        val size = if (once > 0) range.toInt() else mask + 1
        val counts = overChunks(n, chunks) { _, from, to -> countDigits(fk, shift, mask, size, from, to) }
        countsToStarts(counts, size)
        val toRows = IntArray(n)
        // the keys carried along with their rows, but by the last pass
        val toKeys = if (pass < passes - 1) IntArray(n) else null
        overChunks(n, chunks) { c, from, to -> placeByDigit(fr, fk, shift, mask, counts[c], toRows, toKeys, from, to) }
        fromRows = toRows
        if (toKeys != null) fromKeys = toKeys
    }
    return fromRows!!
}

/** Whether the unsigned [keys] are in order as they are, so that there is nothing to sort: told by the first few of most. */
private fun inOrder(keys: IntArray): Boolean {
    val n = keys.size
    val few = minOf(n, 64)
    if (!inOrder(keys, 1, few)) return false
    return overChunks(n, sortingChunks(n)) { _, from, to -> inOrder(keys, maxOf(few, from), to) }.all { it }
}

private fun inOrder(keys: IntArray, from: Int, to: Int): Boolean {
    for (j in from until to) if ((keys[j - 1] xor Int.MIN_VALUE) > (keys[j] xor Int.MIN_VALUE)) return false
    return true
}

/** [inOrder] for keys of 64 bits. */
private fun inOrder(keys: LongArray): Boolean {
    val n = keys.size
    val few = minOf(n, 64)
    if (!inOrder(keys, 1, few)) return false
    return overChunks(n, sortingChunks(n)) { _, from, to -> inOrder(keys, maxOf(few, from), to) }.all { it }
}

private fun inOrder(keys: LongArray, from: Int, to: Int): Boolean {
    for (j in from until to) if ((keys[j - 1] xor Long.MIN_VALUE) > (keys[j] xor Long.MIN_VALUE)) return false
    return true
}

private fun countDigits(keys: IntArray, shift: Int, mask: Int, size: Int, from: Int, to: Int): IntArray {
    val counts = IntArray(size)
    for (j in from until to) counts[(keys[j] ushr shift) and mask]++
    return counts
}

private fun placeByDigit(rows: IntArray?, keys: IntArray, shift: Int, mask: Int, starts: IntArray, toRows: IntArray, toKeys: IntArray?, from: Int, to: Int) {
    if (toKeys == null) {
        for (j in from until to) toRows[starts[(keys[j] ushr shift) and mask]++] = if (rows == null) j else rows[j]
    } else {
        for (j in from until to) {
            val key = keys[j]
            val p = starts[(key ushr shift) and mask]++
            toRows[p] = if (rows == null) j else rows[j]
            toKeys[p] = key
        }
    }
}

/**
 * Sorts [indices] by the unsigned [keys] (keys[i] the key of indices[i]), stably: a least-significant-digit radix sort,
 * 11 bits a pass, the passes where all keys have the same digit skipped.
 */
internal fun radixSort(indices: IntArray, keys: LongArray) {
    val n = indices.size
    if (n < 2) return
    if (ParallelGroups.worth(n)) { radixSortInChunks(indices, keys); return }
    var fromIndices = indices
    var fromKeys = keys
    var toIndices = IntArray(n)
    var toKeys = LongArray(n)
    val counts = IntArray(2049)
    var shift = 0
    while (shift < 64) {
        counts.fill(0)
        for (k in fromKeys) counts[((k ushr shift) and 0x7FF).toInt() + 1]++
        // all the keys share this digit: nothing to do
        var skip = false
        for (d in 1..2048) if (counts[d] == n) { skip = true; break }
        if (!skip) {
            for (d in 1..2048) counts[d] += counts[d - 1]
            for (i in 0 until n) {
                val k = fromKeys[i]
                val p = counts[((k ushr shift) and 0x7FF).toInt()]++
                toIndices[p] = fromIndices[i]
                toKeys[p] = k
            }
            val si = fromIndices; fromIndices = toIndices; toIndices = si
            val sk = fromKeys; fromKeys = toKeys; toKeys = sk
        }
        shift += 11
    }
    if (fromIndices !== indices) fromIndices.copyInto(indices)
}

/**
 * [radixSort] in chunks of the rows (in parallel where [overChunks] is): the rows moved once into parts by the highest
 * bits that differ among their keys, then the parts sorted in parallel, each on one thread ([sortRange]). Moved once
 * over all the memory, not once for each 11 bits of the keys: a third to a half faster on an M1 and on two Xeons. Where
 * a part holds more rows than the share of a thread (many doubles of a few exponents, as those around 0), by passes over
 * all the rows ([radixSortByPasses]), whose time does not depend on the keys. The same order as [radixSort]; the [keys]
 * are overwritten.
 */
private fun radixSortInChunks(indices: IntArray, keys: LongArray) {
    val n = keys.size
    val threads = minOf(parallelProcessors, n / 4096)
    if (n <= PART_ROWS || threads < 2 || !partsEvenly(keys, threads)) { radixSortByPasses(indices, keys); return }
    val chunks = ParallelGroups.chunks(n)
    val differing = overChunks(n, chunks) { _, from, to -> differingBits(keys, 0, from, to) }.fold(0L) { x, y -> x or y }
    if (differing == 0L) return
    val shift = maxOf(0, 64 - differing.countLeadingZeroBits() - PART_BITS)
    val parts = 1 shl PART_BITS
    val places = overChunks(n, chunks) { _, from, to -> IntArray(parts).also { countKeys(keys, shift, parts - 1, it, from, to) } }
    val starts = countsToPlaces(places, parts, 0)
    for (d in 0 until parts) if (starts[d + 1] - starts[d] > 2 * (n / threads)) { radixSortByPasses(indices, keys); return }
    val otherKeys = LongArray(n)
    val otherIndices = IntArray(n)
    overChunks(n, chunks) { c, from, to -> placeKeys(keys, indices, otherKeys, otherIndices, shift, parts - 1, places[c], from, to) }
    // the parts by groups of about as many rows, several for each thread
    val groups = groupsOfParts(starts, maxOf(PART_ROWS / 4, n / (threads * 4)))
    chunksInParallel(groups.size - 1) { g ->
        for (d in groups[g] until groups[g + 1]) sortRange(otherKeys, otherIndices, keys, indices, starts[d], starts[d + 1], toOther = true)
    }
}

/**
 * Whether a thousand or so of the [keys], evenly spaced, leave no part of [radixSortInChunks] more rows than the share of
 * one of the [threads]: told before all of them are counted.
 */
private fun partsEvenly(keys: LongArray, threads: Int): Boolean {
    val step = keys.size / 1024
    val some = LongArray(1024) { keys[it * step] }
    val differing = differingBits(some, 0, 0, some.size)
    val counts = IntArray(1 shl PART_BITS)
    countKeys(some, maxOf(0, 64 - differing.countLeadingZeroBits() - PART_BITS), counts.size - 1, counts, 0, some.size)
    // those of few keys, each a part of its own already sorted, are parted all the same
    return differing.countOneBits() <= PART_BITS || counts.max() <= 3 * some.size / threads
}

/** The highest bits of the keys that part them. */
private const val PART_BITS = 10

/** The most rows sorted by passes over them on one thread ([sortPart]): their keys fit the second-level cache. */
private const val PART_ROWS = 1 shl 15

/**
 * The counts in [places] (of each of the [parts] in each chunk) made the places from [from] on where the rows of the
 * part in the chunk go, stably; where each part starts, and the last ends.
 */
private fun countsToPlaces(places: List<IntArray>, parts: Int, from: Int): IntArray {
    val starts = IntArray(parts + 1)
    var position = from
    for (d in 0 until parts) {
        starts[d] = position
        for (chunk in places) { val count = chunk[d]; chunk[d] = position; position += count }
    }
    starts[parts] = position
    return starts
}

/**
 * Sorts the rows [from] until [to] by their unsigned [keys] on one thread, stably, with the arrays [otherKeys] and
 * [otherIndices] to move them to: the sorted rows in these if [toOther], else in [keys] and [indices]. More rows than
 * [PART_ROWS] are moved into parts first.
 */
private fun sortRange(keys: LongArray, indices: IntArray, otherKeys: LongArray, otherIndices: IntArray, from: Int, to: Int, toOther: Boolean) {
    val differing = if (to - from <= PART_ROWS) 0L else differingBits(keys, from, from, to)
    if (differing == 0L) { sortPart(keys, indices, otherKeys, otherIndices, from, to, toOther); return }
    val shift = maxOf(0, 64 - differing.countLeadingZeroBits() - PART_BITS)
    val parts = 1 shl PART_BITS
    val places = IntArray(parts)
    countKeys(keys, shift, parts - 1, places, from, to)
    val starts = countsToPlaces(listOf(places), parts, from)
    placeKeys(keys, indices, otherKeys, otherIndices, shift, parts - 1, places, from, to)
    for (d in 0 until parts) sortRange(otherKeys, otherIndices, keys, indices, starts[d], starts[d + 1], !toOther)
}

/** [sortRange] by passes over the rows, one for each 8 bits that differ among the keys, the lowest first. */
private fun sortPart(keys: LongArray, indices: IntArray, otherKeys: LongArray, otherIndices: IntArray, from: Int, to: Int, toOther: Boolean) {
    val n = to - from
    if (n == 0) return
    var fromKeys = keys
    var fromIndices = indices
    var toKeys = otherKeys
    var toIndices = otherIndices
    if (n <= 24) insertionSort(keys, indices, from, to)
    else {
        val differing = differingBits(keys, from, from, to)
        val places = IntArray(256)
        var shift = 0
        while (shift < 64 && (differing ushr shift) != 0L) {
            if ((differing ushr shift) and 0xFF != 0L) {
                places.fill(0)
                countKeys(fromKeys, shift, 0xFF, places, from, to)
                var position = from
                for (d in 0 until 256) { val count = places[d]; places[d] = position; position += count }
                placeKeys(fromKeys, fromIndices, toKeys, toIndices, shift, 0xFF, places, from, to)
                val k = fromKeys; fromKeys = toKeys; toKeys = k
                val i = fromIndices; fromIndices = toIndices; toIndices = i
            }
            shift += 8
        }
    }
    val wantedKeys = if (toOther) otherKeys else keys
    if (fromKeys !== wantedKeys) {
        fromKeys.copyInto(wantedKeys, from, from, to)
        fromIndices.copyInto(if (toOther) otherIndices else indices, from, from, to)
    }
}

/** The rows [from] until [to], a few, sorted in place by their unsigned [keys], stably. */
private fun insertionSort(keys: LongArray, indices: IntArray, from: Int, to: Int) {
    for (i in from + 1 until to) {
        val key = keys[i]
        val index = indices[i]
        var j = i - 1
        while (j >= from && (keys[j] xor Long.MIN_VALUE) > (key xor Long.MIN_VALUE)) {
            keys[j + 1] = keys[j]
            indices[j + 1] = indices[j]
            j--
        }
        keys[j + 1] = key
        indices[j + 1] = index
    }
}

/** The bits in which the keys [from] until [to] differ from that at [first]. */
private fun differingBits(keys: LongArray, first: Int, from: Int, to: Int): Long {
    val key = keys[first]
    var bits = 0L
    for (i in from until to) bits = bits or (keys[i] xor key)
    return bits
}

private fun countKeys(keys: LongArray, shift: Int, mask: Int, counts: IntArray, from: Int, to: Int) {
    for (i in from until to) counts[(keys[i] ushr shift).toInt() and mask]++
}

private fun placeKeys(keys: LongArray, indices: IntArray, toKeys: LongArray, toIndices: IntArray, shift: Int, mask: Int, places: IntArray, from: Int, to: Int) {
    for (i in from until to) {
        val key = keys[i]
        val p = places[(key ushr shift).toInt() and mask]++
        toKeys[p] = key
        toIndices[p] = indices[i]
    }
}

/**
 * [radixSort] in chunks of the rows (in parallel where [overChunks] is): each pass the digits of each chunk counted, the
 * place of each chunk's keys of each digit after those of the chunks before, then each chunk's keys moved there. The
 * same order as [radixSort].
 */
private fun radixSortByPasses(indices: IntArray, keys: LongArray) {
    val n = indices.size
    val chunks = ParallelGroups.chunks(n)
    var fromIndices = indices
    var fromKeys = keys
    var toIndices = IntArray(n)
    var toKeys = LongArray(n)
    var shift = 0
    while (shift < 64) {
        val s = shift
        val fk = fromKeys
        val histograms = overChunks(n, chunks) { _, from, to -> IntArray(2048).also { h -> for (i in from until to) h[((fk[i] ushr s) and 0x7FF).toInt()]++ } }
        // all the keys share this digit (the first one any has): nothing to do
        var first = 0
        while (histograms.sumOf { it[first] } == 0) first++
        if (histograms.sumOf { it[first] } != n) {
            val starts = Array(chunks) { IntArray(2048) }
            var position = 0
            for (d in 0 until 2048) for (c in 0 until chunks) { starts[c][d] = position; position += histograms[c][d] }
            val fi = fromIndices
            val ti = toIndices
            val tk = toKeys
            overChunks(n, chunks) { c, from, to ->
                val st = starts[c]
                for (i in from until to) {
                    val k = fk[i]
                    val p = st[((k ushr s) and 0x7FF).toInt()]++
                    ti[p] = fi[i]
                    tk[p] = k
                }
            }
            val si = fromIndices; fromIndices = toIndices; toIndices = si
            val sk = fromKeys; fromKeys = toKeys; toKeys = sk
        }
        shift += 11
    }
    if (fromIndices !== indices) fromIndices.copyInto(indices)
}

/**
 * The unsigned [keys] sorted (a copy; the keys left as they are) in chunks (in parallel where [overChunks] is), as
 * [radixSortInChunks]: moved once into parts by the highest bits that differ among them, each part then sorted on one
 * thread; where a part holds more than the share of a thread, by passes over all the keys ([sortKeysByPasses]).
 */
internal fun sortKeysInChunks(keys: LongArray): LongArray {
    val n = keys.size
    val threads = minOf(parallelProcessors, n / 4096)
    if (n <= PART_ROWS || threads < 2 || !partsEvenly(keys, threads)) return sortKeysByPasses(keys)
    val chunks = ParallelGroups.chunks(n)
    val differing = overBlocks(n, chunks) { _, from, to ->
        val bits = LongArray(1)
        inBlocks(from, to) { a, b -> bits[0] = bits[0] or differingBits(keys, 0, a, b) }
        bits[0]
    }.fold(0L) { x, y -> x or y }
    if (differing == 0L) return keys.copyOf()
    val shift = maxOf(0, 64 - differing.countLeadingZeroBits() - PART_BITS)
    val parts = 1 shl PART_BITS
    val places = overBlocks(n, chunks) { _, from, to -> IntArray(parts).also { counts -> inBlocks(from, to) { a, b -> countKeys(keys, shift, parts - 1, counts, a, b) } } }
    val starts = countsToPlaces(places, parts, 0)
    for (d in 0 until parts) if (starts[d + 1] - starts[d] > 2 * (n / threads)) return sortKeysByPasses(keys)
    val sorted = LongArray(n)
    overBlocks(n, chunks) { c, from, to -> val at = places[c]; inBlocks(from, to) { a, b -> placeKeys(keys, sorted, shift, parts - 1, at, a, b) } }
    val groups = groupsOfParts(starts, maxOf(PART_ROWS / 4, n / (threads * 4)))
    chunksInParallel(groups.size - 1) { g ->
        // as many as the largest part of the group, for its thread alone
        var most = 0
        for (d in groups[g] until groups[g + 1]) most = maxOf(most, starts[d + 1] - starts[d])
        val other = LongArray(most)
        for (d in groups[g] until groups[g + 1]) sortPartOfKeys(sorted, other, starts[d], starts[d + 1])
    }
    return sorted
}

/** The keys [from] until [to] sorted in place, unsigned, on one thread, with [other] (at least as many) to move them to. */
private fun sortPartOfKeys(keys: LongArray, other: LongArray, from: Int, to: Int) {
    val n = to - from
    if (n < 2) return
    if (n <= 24) {
        for (i in from + 1 until to) {
            val key = keys[i]
            var j = i - 1
            while (j >= from && (keys[j] xor Long.MIN_VALUE) > (key xor Long.MIN_VALUE)) { keys[j + 1] = keys[j]; j-- }
            keys[j + 1] = key
        }
        return
    }
    val differing = differingBits(keys, from, from, to)
    val places = IntArray(256)
    var here = keys
    var there = other
    var start = from
    var shift = 0
    while (shift < 64 && (differing ushr shift) != 0L) {
        if ((differing ushr shift) and 0xFF != 0L) {
            places.fill(0)
            countKeys(here, shift, 0xFF, places, start, start + n)
            // the keys in [keys] from [from] on, in [other] from 0 on
            val into = if (here === keys) 0 else from
            var position = into
            for (d in 0 until 256) { val count = places[d]; places[d] = position; position += count }
            placeKeys(here, there, shift, 0xFF, places, start, start + n)
            val k = here; here = there; there = k
            start = into
        }
        shift += 8
    }
    if (here !== keys) here.copyInto(keys, from, 0, n)
}

/**
 * The parts that start at [starts] (and end at the next) in groups of about as many [rows], one or more parts each: the
 * first part of each group, and last the number of parts.
 */
private fun groupsOfParts(starts: IntArray, rows: Int): IntArray {
    val parts = starts.size - 1
    val groups = IntArray(parts + 1)
    var size = 0
    var first = 0
    while (first < parts) {
        var last = first + 1
        while (last < parts && starts[last + 1] - starts[first] <= rows) last++
        groups[size++] = first
        first = last
    }
    groups[size++] = parts
    return groups.copyOf(size)
}

private fun placeKeys(keys: LongArray, toKeys: LongArray, shift: Int, mask: Int, places: IntArray, from: Int, to: Int) {
    for (i in from until to) { val key = keys[i]; toKeys[places[(key ushr shift).toInt() and mask]++] = key }
}

/**
 * The unsigned [keys] sorted (a copy; the keys left as they are) in chunks of the keys (in parallel where [overChunks]
 * is), as [radixSortByPasses]: each pass the digits of each chunk counted, then each chunk's keys moved after those of
 * the same digit of the chunks before; the passes where all keys have the same digit skipped.
 */
private fun sortKeysByPasses(keys: LongArray): LongArray {
    val n = keys.size
    val chunks = ParallelGroups.chunks(n)
    var from = keys
    var to = LongArray(n)
    var spare: LongArray? = LongArray(n)
    var shift = 0
    while (shift < 64) {
        val s = shift
        val fk = from
        val histograms = overChunks(n, chunks) { _, f, t -> IntArray(2048).also { h -> for (i in f until t) h[((fk[i] ushr s) and 0x7FF).toInt()]++ } }
        var first = 0
        while (histograms.sumOf { it[first] } == 0) first++
        if (histograms.sumOf { it[first] } != n) {
            val starts = Array(chunks) { IntArray(2048) }
            var position = 0
            for (d in 0 until 2048) for (c in 0 until chunks) { starts[c][d] = position; position += histograms[c][d] }
            val tk = to
            overChunks(n, chunks) { c, f, t ->
                val st = starts[c]
                for (i in f until t) {
                    val k = fk[i]
                    tk[st[((k ushr s) and 0x7FF).toInt()]++] = k
                }
            }
            // the keys given are never written: the first pass writes to a new array, then the two alternate
            val written = to
            to = if (from === keys) spare!!.also { spare = null } else from
            from = written
        }
        shift += 11
    }
    return if (from === keys) keys.copyOf() else from
}

/**
 * Sorts [indices] by unsigned keys of 64 bits given as their [high] and [low] halves (high[i] and low[i] the key of
 * indices[i]), stably: [radixSort] for where a Long is an object ([longsAreObjects]). The halves are reordered too.
 */
internal fun radixSort(indices: IntArray, high: IntArray, low: IntArray) {
    val n = indices.size
    if (n < 2) return
    var fromIndices = indices
    var fromHigh = high
    var fromLow = low
    var toIndices = IntArray(n)
    var toHigh = IntArray(n)
    var toLow = IntArray(n)
    val counts = IntArray(2049)
    // the low half first, carrying the high one; then the high half
    for (half in 0..1) {
        var shift = 0
        while (shift < 32) {
            val keys = if (half == 0) fromLow else fromHigh
            counts.fill(0)
            for (k in keys) counts[((k ushr shift) and 0x7FF) + 1]++
            var skip = false
            for (d in 1..2048) if (counts[d] == n) { skip = true; break }
            if (!skip) {
                for (d in 1..2048) counts[d] += counts[d - 1]
                if (half == 0) {
                    for (i in 0 until n) {
                        val p = counts[(keys[i] ushr shift) and 0x7FF]++
                        toIndices[p] = fromIndices[i]
                        toHigh[p] = fromHigh[i]
                        toLow[p] = keys[i]
                    }
                    val sl = fromLow; fromLow = toLow; toLow = sl
                } else {
                    for (i in 0 until n) {
                        val p = counts[(keys[i] ushr shift) and 0x7FF]++
                        toIndices[p] = fromIndices[i]
                        toHigh[p] = keys[i]
                    }
                }
                val si = fromIndices; fromIndices = toIndices; toIndices = si
                val sh = fromHigh; fromHigh = toHigh; toHigh = sh
            }
            shift += 11
        }
    }
    if (fromIndices !== indices) fromIndices.copyInto(indices)
}

/** The smallest and the largest of the unsigned [keys] from [from] until [to], their sign flipped, and of the [bounds], put there. */
private fun boundsOfKeys(keys: LongArray, from: Int, to: Int, bounds: LongArray) {
    var min = bounds[0]
    var max = bounds[1]
    for (i in from until to) { val v = keys[i] xor Long.MIN_VALUE; min = minOf(min, v); max = maxOf(max, v) }
    bounds[0] = min
    bounds[1] = max
}

/**
 * The [keys] sorted, of values (their sign flipped) from [min] on within a [range]: how many there are of each counted, in
 * chunks where there are several times as many keys as counts to add together, then as many of each put.
 */
private fun countedKeys(keys: LongArray, min: Long, range: Int): LongArray {
    val n = keys.size
    val chunks = if (ParallelGroups.worth(n) && range.toLong() * ParallelGroups.chunks(n) * 4 <= n) ParallelGroups.chunks(n) else 1
    val parts = overBlocks(n, chunks) { _, from, to ->
        IntArray(range).also { counts -> inBlocks(from, to) { a, b -> for (i in a until b) counts[((keys[i] xor Long.MIN_VALUE) - min).toInt()]++ } }
    }
    val counts = parts[0]
    for (c in 1 until chunks) { val part = parts[c]; for (d in counts.indices) counts[d] += part[d] }
    val sorted = LongArray(n)
    val at = IntArray(1)
    inBlocks(0, range) { from, to ->
        var start = at[0]
        for (d in from until to) {
            val end = start + counts[d]
            if (end > start) sorted.fill((min + d) xor Long.MIN_VALUE, start, end)
            start = end
        }
        at[0] = start
    }
    return sorted
}

/** Whether a Long is an object (Kotlin/JS), slow to make and to compute with: sort keys are then held as two Ints. */
internal expect val longsAreObjects: Boolean

/** The high 32 bits of the bits of [value] (its sign, exponent and first bits of its fraction), without a Long. */
internal expect fun highBits(value: Double): Int

/** The low 32 bits of the bits of [value], without a Long. */
internal expect fun lowBits(value: Double): Int

/**
 * The unsigned [keys] sorted (a copy; the keys left as they are): as they are if already in order, else by a
 * least-significant-digit radix sort, 11 bits a pass, the passes where all keys have the same digit skipped.
 */
internal fun sortKeys(keys: LongArray): LongArray {
    val n = keys.size
    val unordered = BooleanArray(1)
    inBlocks(1, n) { from, to ->
        if (!unordered[0]) for (i in from until to) if ((keys[i - 1] xor Long.MIN_VALUE) > (keys[i] xor Long.MIN_VALUE)) { unordered[0] = true; break }
    }
    if (!unordered[0]) return keys.copyOf()
    // keys within a range not much wider than their number (integers of a narrow range): counted, not sorted
    val bounds = overBlocks(n, doubleChunks(n)) { _, from, to ->
        val range = longArrayOf(Long.MAX_VALUE, Long.MIN_VALUE)
        inBlocks(from, to) { a, b -> boundsOfKeys(keys, a, b, range) }
        range
    }
    val min = bounds.minOf { it[0] }
    val max = bounds.maxOf { it[1] }
    val range = max - min
    if (range in 0 until 2L * n + 1024) return countedKeys(keys, min, range.toInt() + 1)
    if (ParallelGroups.worth(n)) return sortKeysInChunks(keys)
    var from = keys
    var to = LongArray(n)
    var spare: LongArray? = LongArray(n)
    val counts = IntArray(2049)
    var shift = 0
    while (shift < 64) {
        counts.fill(0)
        for (k in from) counts[((k ushr shift) and 0x7FF).toInt() + 1]++
        var skip = false
        for (d in 1..2048) if (counts[d] == n) { skip = true; break }
        if (!skip) {
            for (d in 1..2048) counts[d] += counts[d - 1]
            for (k in from) to[counts[((k ushr shift) and 0x7FF).toInt()]++] = k
            // the keys given are never written: the first pass writes to a new array, then the two alternate
            val written = to
            to = if (from === keys) spare!!.also { spare = null } else from
            from = written
        }
        shift += 11
    }
    return if (from === keys) keys.copyOf() else from
}

/** The key of a double in the unsigned order of [radixSort] that is the order of Double.compareTo (NaN last, -0 < 0). */
internal fun sortableBits(value: Double): Long {
    val bits = value.toBits()
    return if (bits < 0) bits.inv() else bits or Long.MIN_VALUE
}

/**
 * The key of a double whose signed order is the order of Double.compareTo (NaN last and equal to itself, -0 < 0),
 * without a branch: the bits of a negative number but its sign turned over. Where Longs are not objects
 * ([longsAreObjects]).
 */
@Suppress("NOTHING_TO_INLINE")
internal inline fun orderKey(value: Double): Long {
    val bits = value.toBits()
    return bits xor ((bits shr 63) and Long.MAX_VALUE)
}

/**
 * The values of a column to sort by, by row address, read once.
 *
 * @author Luc Girardin
 */
internal sealed class SortColumn {
    /** The rows with no value. */
    abstract val nulls: BooleanArray?

    /** Compares the values (not null) of two rows. */
    abstract fun compareValues(a: Int, b: Int): Int

    /** The ranks of the values (equal values the same rank), from 0 until [rankCount], if small: for a counting sort. */
    open val ranks: IntArray? get() = null
    open val rankCount: Int get() = 0

    /** Values compared as doubles. */
    class Doubles(val values: DoubleArray, override val nulls: BooleanArray?) : SortColumn() {
        override fun compareValues(a: Int, b: Int): Int = values[a].compareTo(values[b])
    }

    /** Values compared as longs. */
    class Longs(val values: LongArray, override val nulls: BooleanArray?) : SortColumn() {
        override fun compareValues(a: Int, b: Int): Int = values[a].compareTo(values[b])
    }

    /** Values replaced by their rank among the distinct values (a dictionary, strings). */
    class Ranks(override val ranks: IntArray, override val rankCount: Int, override val nulls: BooleanArray?) : SortColumn() {
        override fun compareValues(a: Int, b: Int): Int = ranks[a].compareTo(ranks[b])
    }

    /** Values compared by the [comparator]. */
    class Objects(val values: Array<Any?>, val comparator: Comparator<Any?>, override val nulls: BooleanArray?) : SortColumn() {
        override fun compareValues(a: Int, b: Int): Int = comparator.compare(values[a], values[b])
    }
}

/**
 * The values of the [column] of the data frame to sort by: unboxed or ranked when they are numbers, booleans or held
 * in a dictionary, else compared by [UniversalComparator] (by value for numbers, alphabetically for strings).
 */
internal fun <C> DataFrame<*, C, *>.sortColumn(column: C): SortColumn {
    val n = rowCount
    val slice = columnSlice(column)
    if (slice != null) {
        val c = slice.column
        val a = slice.addresses
        // the values of the column themselves where its rows are those of the data frame (read only), else in chunks
        when (c) {
            is DoubleColumn -> return SortColumn.Doubles(if (a == null) c.values else DoubleArray(n).also { v -> overRows(n) { v[it] = if (a[it] < 0) 0.0 else c.values[a[it]] } }, slice.nullRows(n))
            is IntColumn -> return SortColumn.Longs(LongArray(n).also { v -> overRows(n) { val r = if (a == null) it else a[it]; v[it] = if (r < 0) 0L else c.values[r].toLong() } }, slice.nullRows(n))
            is LongColumn -> return SortColumn.Longs(if (a == null) c.values else LongArray(n).also { v -> overRows(n) { v[it] = if (a[it] < 0) 0L else c.values[a[it]] } }, slice.nullRows(n))
            is BooleanColumn -> return SortColumn.Ranks(IntArray(n).also { v -> overRows(n) { val r = if (a == null) it else a[it]; v[it] = if (r >= 0 && c.values[r]) 1 else 0 } }, 2, slice.nullRows(n))
            is DictionaryColumn<*> -> {
                // the rank of the value of each code, that of no value (-1) first
                val order = rankDictionary(c.dictionary)
                val rankOf = IntArray(order.size + 1) { if (it == 0) 0 else order[it - 1] }
                return SortColumn.Ranks(keysOfCodes(c.codes, rankOf, a, null, n), order.size, slice.nullRows(n))
            }
            else -> {}
        }
    }
    return sortColumnOf(readValues(column))
}

/** [action] of each of the [n] rows, in chunks (in parallel where [overChunks] is). */
private inline fun overRows(n: Int, crossinline action: (row: Int) -> Unit) {
    overChunks(n, sortingChunks(n)) { _, from, to -> for (i in from until to) action(i) }
}

/** The first [n] rows of the slice that hold no value, null if none (not looked for where there can be none). */
private fun ColumnSlice.nullRows(n: Int): BooleanArray? {
    val c = column
    if (addresses == null) when (c) {
        is DoubleColumn -> if (c.nulls == null) return null
        is IntColumn -> if (c.nulls == null) return null
        is LongColumn -> if (c.nulls == null) return null
        is BooleanColumn -> if (c.nulls == null) return null
        else -> {}
    }
    val nulls = BooleanArray(n)
    val any = overChunks(n, sortingChunks(n)) { _, from, to ->
        var some = false
        for (i in from until to) if (isNull(i)) { nulls[i] = true; some = true }
        some
    }
    return if (any.any { it }) nulls else null
}

/** The rank of each value of the [dictionary] (distinct values) in their order. */
private fun rankDictionary(dictionary: List<Any?>): IntArray {
    if (allStrings(dictionary)) {
        // strings, in the order of String.compareTo as UniversalComparator compares them: sorted on several threads where
        // there are
        @Suppress("UNCHECKED_CAST")
        val positions = sortedStrings(dictionary as List<String>)
        val n = positions.size
        val ranks = IntArray(n)
        overRows(n, sortingChunks(n)) { from, to -> for (rank in from until to) ranks[positions[rank]] = rank }
        return ranks
    }
    val comparator = UniversalComparator()
    val positions = dictionary.indices.sortedWith { a, b -> comparator.compare(dictionary[a], dictionary[b]) }
    val ranks = IntArray(dictionary.size)
    for ((rank, position) in positions.withIndex()) ranks[position] = rank
    return ranks
}

private fun allStrings(values: List<Any?>): Boolean {
    val others = BooleanArray(1)
    inBlocks(0, values.size) { from, to -> if (!others[0]) for (i in from until to) if (values[i] !is String) { others[0] = true; break } }
    return !others[0]
}

/** The values to sort by, unboxed when all those not null are doubles, integers or strings. */
internal fun sortColumnOf(values: Array<Any?>): SortColumn {
    val n = values.size
    var doubles = true
    var longs = true
    var strings = true
    var hasNull = false
    for (v in values) {
        when (v) {
            null -> hasNull = true
            is Double -> { longs = false; strings = false }
            is Int, is Long, is Short, is Byte -> { doubles = false; strings = false }
            is String -> { doubles = false; longs = false }
            else -> { doubles = false; longs = false; strings = false }
        }
    }
    val nulls = if (hasNull) BooleanArray(n) { values[it] == null } else null
    return when {
        n == 0 -> SortColumn.Objects(values, UniversalComparator(), null)
        doubles && !longs -> SortColumn.Doubles(DoubleArray(n) { (values[it] as Double?) ?: 0.0 }, nulls)
        longs -> SortColumn.Longs(LongArray(n) { (values[it] as Number?)?.toLong() ?: 0L }, nulls)
        strings -> {
            val positions = HashMap<String, Int>()
            val distinct = ArrayList<String>()
            val codes = IntArray(n) { i -> (values[i] as String?)?.let { s -> positions.getOrPut(s) { distinct.add(s); distinct.size - 1 } } ?: -1 }
            val order = rankDictionary(distinct)
            SortColumn.Ranks(IntArray(n) { if (codes[it] < 0) 0 else order[codes[it]] }, distinct.size, nulls)
        }
        else -> SortColumn.Objects(values, UniversalComparator(), nulls)
    }
}

/**
 * The key of each code of a dictionary whose values have the [ranks], in the order wanted: that of code c in [c + 1], that
 * of no value (-1) in [0], before or after the others.
 */
private fun keysOfRanks(ranks: IntArray, down: Boolean, nullsFirst: Boolean): IntArray {
    val count = ranks.size
    val first = if (nullsFirst) 1 else 0
    val keys = IntArray(count + 1)
    keys[0] = if (nullsFirst) 0 else count
    overRows(count, sortingChunks(count)) { from, to ->
        if (down) for (c in from until to) keys[c + 1] = first + count - 1 - ranks[c]
        else for (c in from until to) keys[c + 1] = first + ranks[c]
    }
    return keys
}

/**
 * The addresses of the rows of the data frame ordered by the values of the [columns], the first one first, stably.
 * Nulls last ([nullsFirst] false) or first, whatever the direction.
 */
internal fun <C> DataFrame<*, C, *>.sortedAddresses(columns: List<C>, descending: List<Boolean>, nullsFirst: List<Boolean>): IntArray {
    // sorted by the last column first: each stable sort then keeps the order of the columns after it among equal values
    var order: IntArray? = null
    for (k in columns.indices.reversed()) order = sortedBy(columns[k], descending[k], nullsFirst[k], order)
    return order ?: ownRows(rowCount)
}

/** The rows of the [order] (all in theirs if null; left as it is) sorted by the values of the [column], stably, as [sortedAddresses]. */
private fun <C> DataFrame<*, C, *>.sortedBy(column: C, down: Boolean, nullsFirst: Boolean, order: IntArray?): IntArray {
    val n = rowCount
    val slice = columnSlice(column)
    val c = slice?.column
    if (c is DictionaryColumn<*>) {
        // the rows counted by the rank of the value of their code
        val keyOf = keysOfRanks(rankDictionary(c.dictionary), down, nullsFirst)
        return if (slice.addresses == null && order == null) sortedByCodes(c.codes, keyOf, keyOf.size, n)
        else sortedByKeys(order, keysOfCodes(c.codes, keyOf, slice.addresses, order, n), keyOf.size.toLong())
    }
    if (c is IntColumn) sortedByInts(c, slice.addresses, order, n, down, nullsFirst)?.let { return it }
    if (!longsAreObjects && (c is DoubleColumn || c is IntColumn || c is LongColumn)) return sortedByNumbers(slice, order, n, down, nullsFirst)
    val key = sortColumn(column)
    val nulls = key.nulls
    val ranks = key.ranks
    if (ranks != null) {
        val keyOf = keysOfRanks(ownRows(key.rankCount), down, nullsFirst)
        val keys = IntArray(n) { j -> val i = if (order == null) j else order[j]; keyOf[if (nulls != null && nulls[i]) 0 else ranks[i] + 1] }
        return sortedByKeys(order, keys, keyOf.size.toLong())
    }
    if (key is SortColumn.Doubles || key is SortColumn.Longs) {
        if (longsAreObjects) return sortedByHalves(key, order, n, down, nullsFirst)
        val mask = nulls?.let { NullMask.of(n) { i -> it[i] } }
        return sortedByNumbers(ColumnSlice(if (key is SortColumn.Doubles) DoubleColumn(key.values, mask) else LongColumn((key as SortColumn.Longs).values, mask), null), order, n, down, nullsFirst)
    }
    val nullSign = if (nullsFirst) -1 else 1
    val indices = order?.copyOf() ?: ownRows(n)
    stableSort(indices, if (nulls == null) {
        if (down) IntComparator { a, b -> key.compareValues(b, a) } else IntComparator { a, b -> key.compareValues(a, b) }
    } else {
        IntComparator { a, b ->
            val na = nulls[a]
            val nb = nulls[b]
            when {
                na && nb -> 0
                na -> nullSign
                nb -> -nullSign
                down -> key.compareValues(b, a)
                else -> key.compareValues(a, b)
            }
        }
    })
    return indices
}

/**
 * The rows of the [order] (all in theirs if null) sorted by the numbers of [key], stably, the rows without a value kept in
 * their order before or after them: a radix sort of keys as their two halves of 32 bits, for where a Long is an object
 * ([longsAreObjects]), slow to make and to shift.
 */
private fun sortedByHalves(key: SortColumn, order: IntArray?, n: Int, down: Boolean, nullsFirst: Boolean): IntArray {
    val nulls = key.nulls
    var nullCount = 0
    if (nulls != null) for (i in 0 until n) if (nulls[i]) nullCount++
    val values = IntArray(n - nullCount)
    val missing = IntArray(nullCount)
    var v = 0
    var m = 0
    val high = IntArray(n - nullCount)
    val low = IntArray(n - nullCount)
    val flip = if (down) -1 else 0
    for (j in 0 until n) {
        val i = if (order == null) j else order[j]
        if (nulls != null && nulls[i]) {
            missing[m++] = i
        } else {
            var h: Int
            var l: Int
            if (key is SortColumn.Doubles) {
                val d = key.values[i]
                if (d.isNaN()) {
                    h = 0x7FF80000 or Int.MIN_VALUE; l = 0
                } else {
                    h = highBits(d); l = lowBits(d)
                    if (h < 0) { h = h.inv(); l = l.inv() } else h = h or Int.MIN_VALUE
                }
            } else {
                val x = (key as SortColumn.Longs).values[i]
                h = (x ushr 32).toInt() xor Int.MIN_VALUE
                l = x.toInt()
            }
            high[v] = h xor flip
            low[v] = l xor flip
            values[v++] = i
        }
    }
    radixSort(values, high, low)
    return valuesAndMissing(values, missing, nullsFirst)
}

/** The rows with [values] and those without ([missing]), these first if [nullsFirst], else last. */
private fun valuesAndMissing(values: IntArray, missing: IntArray, nullsFirst: Boolean): IntArray {
    if (missing.isEmpty()) return values
    val rows = IntArray(values.size + missing.size)
    values.copyInto(rows, if (nullsFirst) missing.size else 0)
    missing.copyInto(rows, if (nullsFirst) 0 else values.size)
    return rows
}

/**
 * The rows of the [order] (all in theirs if null) sorted by the ints of the column [c] at the [addresses], stably, by
 * their offsets from the smallest or the largest (no longs: [sortedByNumbers] for ints); null where the offsets and that
 * of no value do not fit in 32 bits.
 */
private fun sortedByInts(c: IntColumn, addresses: IntArray?, order: IntArray?, n: Int, down: Boolean, nullsFirst: Boolean): IntArray? {
    val chunks = sortingChunks(n)
    val ranges = overChunks(n, chunks) { _, from, to -> rangeOfInts(c.values, c.nulls, addresses, from, to) }
    val min = ranges.minOf { it[0] }
    val max = ranges.maxOf { it[1] }
    // no value in any row: all equal
    if (min > max) return order ?: ownRows(n)
    val values = max.toLong() - min + 1
    if (values + 1 > 1L shl 32) return null
    val keys = IntArray(n)
    val first = if (nullsFirst) 1 else 0
    val nullKey = if (nullsFirst) 0 else values.toInt()
    overChunks(n, chunks) { _, from, to -> offsetKeys(c.values, c.nulls, addresses, order, if (down) max else min, down, first, nullKey, keys, from, to) }
    return sortedByKeys(order, keys, values + 1)
}

/** The smallest and the largest of the values of the rows from [from] until [to] that have one. */
private fun rangeOfInts(values: IntArray, nulls: NullMask?, addresses: IntArray?, from: Int, to: Int): IntArray {
    var min = Int.MAX_VALUE
    var max = Int.MIN_VALUE
    if (addresses == null && nulls == null) {
        for (i in from until to) { val v = values[i]; min = minOf(min, v); max = maxOf(max, v) }
    } else {
        for (i in from until to) {
            val a = if (addresses == null) i else addresses[i]
            if (a < 0 || (nulls != null && nulls[a])) continue
            val v = values[a]
            min = minOf(min, v)
            max = maxOf(max, v)
        }
    }
    return intArrayOf(min, max)
}

/** The keys of [sortedByInts]: the offsets from [base] (its [down] side the smaller) after [first], or [nullKey]. */
private fun offsetKeys(
    values: IntArray, nulls: NullMask?, addresses: IntArray?, order: IntArray?, base: Int, down: Boolean, first: Int, nullKey: Int,
    keys: IntArray, from: Int, to: Int,
) {
    if (addresses == null && nulls == null && order == null) {
        if (down) for (j in from until to) keys[j] = base - values[j] + first
        else for (j in from until to) keys[j] = values[j] - base + first
        return
    }
    for (j in from until to) {
        val i = if (order == null) j else order[j]
        val a = if (addresses == null) i else addresses[i]
        keys[j] = if (a < 0 || (nulls != null && nulls[a])) nullKey else (if (down) base - values[a] else values[a] - base) + first
    }
}

/**
 * The rows of the [order] (all in theirs if null) sorted by the numbers of the [slice], stably: their keys of 64 bits
 * made in chunks straight from the values, sorted with their rows ([radixSort]), the rows without a value kept in their
 * order before or after them.
 */
private fun sortedByNumbers(slice: ColumnSlice, order: IntArray?, n: Int, down: Boolean, nullsFirst: Boolean): IntArray {
    val c = slice.column
    val addresses = slice.addresses
    val nulls = when (c) {
        is DoubleColumn -> c.nulls
        is IntColumn -> c.nulls
        else -> (c as LongColumn).nulls
    }
    val flip = if (down) -1L else 0L
    val chunks = sortingChunks(n)
    // where the rows without a value of each chunk go among them
    val missingFrom = IntArray(chunks + 1)
    if (addresses != null || nulls != null) {
        overChunks(n, chunks) { chunk, from, to -> missingFrom[chunk + 1] = countMissing(nulls, addresses, order, from, to) }
        for (chunk in 0 until chunks) missingFrom[chunk + 1] += missingFrom[chunk]
    }
    val missing = IntArray(missingFrom[chunks])
    val rows = IntArray(n - missing.size)
    val keys = LongArray(rows.size)
    if (addresses == null && nulls == null && order == null) {
        overChunks(n, chunks) { _, from, to ->
            when (c) {
                is DoubleColumn -> keysOfDoubles(c.values, flip, keys, rows, from, to)
                is LongColumn -> keysOfLongs(c.values, flip, keys, rows, from, to)
                else -> keysOfInts((c as IntColumn).values, flip, keys, rows, from, to)
            }
        }
    } else {
        overChunks(n, chunks) { chunk, from, to -> gatherNumberKeys(c, nulls, addresses, order, flip, keys, rows, missing, missingFrom[chunk], from, to) }
    }
    if (!inOrder(keys)) radixSort(rows, keys)
    return valuesAndMissing(rows, missing, nullsFirst)
}

private fun keysOfDoubles(values: DoubleArray, flip: Long, keys: LongArray, rows: IntArray, from: Int, to: Int) {
    for (i in from until to) { keys[i] = orderKey(values[i]) xor Long.MIN_VALUE xor flip; rows[i] = i }
}

private fun keysOfLongs(values: LongArray, flip: Long, keys: LongArray, rows: IntArray, from: Int, to: Int) {
    for (i in from until to) { keys[i] = values[i] xor Long.MIN_VALUE xor flip; rows[i] = i }
}

private fun keysOfInts(values: IntArray, flip: Long, keys: LongArray, rows: IntArray, from: Int, to: Int) {
    for (i in from until to) { keys[i] = values[i].toLong() xor Long.MIN_VALUE xor flip; rows[i] = i }
}

/** The number of rows without a value among those of the [order] from [from] until [to]. */
private fun countMissing(nulls: NullMask?, addresses: IntArray?, order: IntArray?, from: Int, to: Int): Int {
    var count = 0
    for (j in from until to) {
        val i = if (order == null) j else order[j]
        val a = if (addresses == null) i else addresses[i]
        if (a < 0 || (nulls != null && nulls[a])) count++
    }
    return count
}

/**
 * The [keys] and [rows] of [sortedByNumbers] for those of the [order] from [from] until [to], those without a value set
 * aside in [missing] from [missingFrom] on (as many before this chunk).
 */
private fun gatherNumberKeys(
    c: DataColumn<*>, nulls: NullMask?, addresses: IntArray?, order: IntArray?, flip: Long,
    keys: LongArray, rows: IntArray, missing: IntArray, missingFrom: Int, from: Int, to: Int,
) {
    when (c) {
        is DoubleColumn -> { val v = c.values; gatherKeys(nulls, addresses, order, keys, rows, missing, missingFrom, from, to) { a -> orderKey(v[a]) xor Long.MIN_VALUE xor flip } }
        is LongColumn -> { val v = c.values; gatherKeys(nulls, addresses, order, keys, rows, missing, missingFrom, from, to) { a -> v[a] xor Long.MIN_VALUE xor flip } }
        else -> { val v = (c as IntColumn).values; gatherKeys(nulls, addresses, order, keys, rows, missing, missingFrom, from, to) { a -> v[a].toLong() xor Long.MIN_VALUE xor flip } }
    }
}

private inline fun gatherKeys(
    nulls: NullMask?, addresses: IntArray?, order: IntArray?, keys: LongArray, rows: IntArray, missing: IntArray, missingFrom: Int, from: Int, to: Int,
    keyOf: (address: Int) -> Long,
) {
    var m = missingFrom
    var k = from - missingFrom
    for (j in from until to) {
        val i = if (order == null) j else order[j]
        val a = if (addresses == null) i else addresses[i]
        if (a < 0 || (nulls != null && nulls[a])) missing[m++] = i else { keys[k] = keyOf(a); rows[k++] = i }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Grouping

/**
 * The rows coded by the distinct combinations of values of some columns: [codes] the group of each row (by address),
 * from 0 until [count], numbered in the order in which they first appear; [firsts] the first row of each group.
 *
 * @author Luc Girardin
 */
internal class Groups private constructor(val count: Int, val rowCount: Int, codes: IntArray?, firsts: IntArray?) {
    constructor(count: Int, codes: IntArray, firsts: IntArray) : this(count, codes.size, codes, firsts)

    /** Each of [rowCount] rows a group of its own. */
    constructor(rowCount: Int) : this(rowCount, rowCount, null, null)

    /** The addresses of the rows, each a group: made when asked for, which most often they are not. */
    private val rows: IntArray by sharedLazy { IntArray(rowCount).also { rows -> overRows(rowCount, joinChunks(rowCount)) { from, to -> for (i in from until to) rows[i] = i } } }

    val codes: IntArray = codes ?: NONE
        get() = if (field === NONE) rows else field

    val firsts: IntArray = firsts ?: NONE
        get() = if (field === NONE) rows else field

    /** Whether each row is a group of its own: the codes and the first rows are the addresses of the rows. */
    val ofOneRow: Boolean get() = count == rowCount

    private companion object {
        val NONE = IntArray(0)
    }
}

/** The groups of the rows of the data frame by the values of the [columns] (one group of all rows if none). */
internal fun <C> DataFrame<*, C, *>.groups(columns: List<C>): Groups {
    val n = rowCount
    if (columns.isEmpty()) return Groups(if (n > 0) 1 else 0, IntArray(n), if (n > 0) intArrayOf(0) else IntArray(0))
    if (n > 0 && ParallelGroups.worth(n)) parallelGroups(columns)?.let { return it }
    var codes = IntArray(n)
    var count = denseCodes(columns[0], codes)
    for (k in 1 until columns.size) {
        val next = IntArray(n)
        val nextCount = denseCodes(columns[k], next)
        val combined = IntArray(n)
        count = combine(codes, count, next, nextCount, combined)
        codes = combined
    }
    val firsts = noRows(count)
    for (i in 0 until n) if (firsts[codes[i]] < 0) firsts[codes[i]] = i
    return Groups(count, codes, firsts)
}

/** Codes the rows by the values of the [column] into [codes], in the order they first appear; the number of codes. */
private fun <C> DataFrame<*, C, *>.denseCodes(column: C, codes: IntArray): Int {
    val n = codes.size
    val slice = columnSlice(column)
    val c = slice?.column
    when {
        slice != null && c is DictionaryColumn<*> -> {
            // the codes of the dictionary (null its last), renumbered in order of appearance
            val nullCode = c.dictionary.size
            val dense = IntArray(nullCode + 1) { -1 }
            var count = 0
            for (i in 0 until n) {
                val a = slice.address(i)
                val raw = if (a < 0) nullCode else c.codes[a].let { if (it < 0) nullCode else it }
                var d = dense[raw]
                if (d < 0) { d = count++; dense[raw] = d }
                codes[i] = d
            }
            return count
        }
        slice != null && (c is IntColumn || c is LongColumn || c is DoubleColumn || c is BooleanColumn) -> {
            val map = LongIntMap()
            var nullCode = -1
            var count = 0
            for (i in 0 until n) {
                val a = slice.address(i)
                if (a < 0 || c.isNull(a)) {
                    if (nullCode < 0) nullCode = count++
                    codes[i] = nullCode
                } else {
                    val bits = when (c) {
                        is IntColumn -> c.values[a].toLong()
                        is LongColumn -> c.values[a]
                        // as Double.equals: the bits, NaN canonical
                        is DoubleColumn -> c.values[a].toBits()
                        else -> if ((c as BooleanColumn).values[a]) 1L else 0L
                    }
                    codes[i] = map.getOrPut(bits, count).also { if (it == count) count++ }
                }
            }
            return count
        }
        else -> {
            val values = readValues(column)
            val map = HashMap<Any?, Int>()
            for (i in 0 until n) codes[i] = map.getOrPut(groupKey(values[i])) { map.size }
            return map.size
        }
    }
}

/** Codes the pairs of codes of [a] and [b] (by row) into [into], in order of appearance; the number of pairs. */
private fun combine(a: IntArray, aCount: Int, b: IntArray, bCount: Int, into: IntArray): Int {
    var count = 0
    val pairs = aCount.toLong() * bCount
    if (pairs <= maxOf(1L shl 20, a.size.toLong() * 2)) {
        val dense = IntArray(pairs.toInt()) { -1 }
        for (i in a.indices) {
            val p = a[i] * bCount + b[i]
            var d = dense[p]
            if (d < 0) { d = count++; dense[p] = d }
            into[i] = d
        }
    } else {
        // sized at once for as many pairs as there can be (at most a pair per row): no growing
        val map = LongIntMap(minOf(pairs, a.size.toLong()).toInt())
        for (i in a.indices) {
            into[i] = map.getOrPut(a[i].toLong() * bCount + b[i], count).also { if (it == count) count++ }
        }
    }
    return count
}

/**
 * A hash map of longs to ints, open addressing: no boxing.
 *
 * @author Luc Girardin
 */
internal class LongIntMap(capacity: Int = 16) {
    private var keys = LongArray(tableSize(capacity))
    private var values = IntArray(keys.size)
    private var used = BooleanArray(keys.size)
    var size = 0
        private set

    private fun tableSize(capacity: Int): Int {
        var n = 16
        while (n < capacity * 2) n = n shl 1
        return n
    }

    private fun slot(key: Long, mask: Int): Int {
        var h = key * -0x61c8864680b583ebL
        h = h xor (h ushr 32)
        return h.toInt() and mask
    }

    /** The value of the [key], [absent] if it has none. */
    fun get(key: Long, absent: Int = -1): Int {
        val mask = keys.size - 1
        var i = slot(key, mask)
        while (used[i]) {
            if (keys[i] == key) return values[i]
            i = (i + 1) and mask
        }
        return absent
    }

    /** The value of the [key], or [value] put for it if it has none. */
    fun getOrPut(key: Long, value: Int): Int {
        if ((size + 1) * 2 > keys.size) grow()
        val mask = keys.size - 1
        var i = slot(key, mask)
        while (used[i]) {
            if (keys[i] == key) return values[i]
            i = (i + 1) and mask
        }
        used[i] = true
        keys[i] = key
        values[i] = value
        size++
        return value
    }

    private fun grow() {
        val oldKeys = keys
        val oldValues = values
        val oldUsed = used
        keys = LongArray(oldKeys.size * 2)
        values = IntArray(keys.size)
        used = BooleanArray(keys.size)
        val mask = keys.size - 1
        for (j in oldKeys.indices) {
            if (!oldUsed[j]) continue
            var i = slot(oldKeys[j], mask)
            while (used[i]) i = (i + 1) and mask
            used[i] = true
            keys[i] = oldKeys[j]
            values[i] = oldValues[j]
        }
    }
}

/**
 * A growable array of ints.
 *
 * @author Luc Girardin
 */
internal class IntArrayList(capacity: Int = 16) {
    private var data = IntArray(maxOf(4, capacity))
    var size = 0
        private set

    fun add(value: Int) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = value
    }

    fun toIntArray(): IntArray = data.copyOf(size)

    operator fun get(index: Int): Int = data[index]

    operator fun set(index: Int, value: Int) {
        data[index] = value
    }

    fun clear() {
        size = 0
    }
}

/**
 * A growable array of doubles.
 *
 * @author Luc Girardin
 */
internal class DoubleArrayList(capacity: Int = 16) {
    private var data = DoubleArray(maxOf(4, capacity))
    var size = 0
        private set

    fun add(value: Double) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = value
    }

    fun toDoubleArray(): DoubleArray = data.copyOf(size)
}

// ---------------------------------------------------------------------------------------------------------------------
// Selection: the k-th smallest of doubles without sorting them all

/**
 * The value of rank [k] (from [from], counted in the whole array) of values[from until to] in the order of
 * Double.compareTo (NaN last, -0.0 before 0.0), as values.sort(from, to) would leave at [k]: an introselect (quickselect
 * with a median of three, falling back to a sort past 2·log2(n) partitions), the NaNs first moved to the end. Leaves
 * the range rearranged, the values before [k] none larger (under that order) than the one returned, those after it
 * none smaller; values[k] is that value but for the sign of a zero, which is given by the result.
 */
internal fun selectKth(values: DoubleArray, from: Int, to: Int, k: Int): Double {
    require(k in from until to) { "Rank $k out of $from until $to" }
    // the NaNs moved to the end: they are the largest
    var end = to
    var i = from
    while (i < end) {
        if (values[i].isNaN()) {
            end--
            val t = values[i]; values[i] = values[end]; values[end] = t
        } else i++
    }
    if (k >= end) return Double.NaN
    val v = introselect(values, from, end - 1, k)
    return if (v == 0.0) zeroOfRank(values, from, end, k) else v
}

/**
 * After [selectKth] of [k] (whose left part is then values[from until k]): the value of rank k - 1, the largest of the
 * left part. Not for k == from.
 */
internal fun largestBefore(values: DoubleArray, from: Int, to: Int, k: Int): Double {
    // the NaNs are past k (k is of a number), so the left part has none
    var best = values[from]
    for (i in from + 1 until k) if (values[i] > best) best = values[i]
    return if (best == 0.0) zeroOfRank(values, from, nanStart(values, from, to), k - 1) else best
}

/** After [selectKth] of [k]: the value of rank k + 1, the smallest of the right part. Not for k == to - 1. */
internal fun smallestAfter(values: DoubleArray, from: Int, to: Int, k: Int): Double {
    val end = nanStart(values, from, to)
    if (k + 1 >= end) return Double.NaN
    var best = values[k + 1]
    for (i in k + 2 until end) if (values[i] < best) best = values[i]
    return if (best == 0.0) zeroOfRank(values, from, end, k + 1) else best
}

/** Where the NaNs moved to the end by [selectKth] begin. */
private fun nanStart(values: DoubleArray, from: Int, to: Int): Int {
    var end = to
    while (end > from && values[end - 1].isNaN()) end--
    return end
}

/** The zero of rank [k] among the numbers values[from until end] (no NaN): -0.0 if the negatives and -0.0s reach past it. */
private fun zeroOfRank(values: DoubleArray, from: Int, end: Int, k: Int): Double {
    var below = 0
    for (i in from until end) {
        val v = values[i]
        if (v < 0.0 || (v == 0.0 && 1.0 / v < 0.0)) below++
    }
    return if (k - from < below) -0.0 else 0.0
}

/** The k-th of values[lo..hi] (no NaN, zeros of either sign alike), the range partitioned around it. */
private fun introselect(values: DoubleArray, lo0: Int, hi0: Int, k: Int): Double {
    var lo = lo0
    var hi = hi0
    var depth = 2 * (32 - (hi - lo + 1).countLeadingZeroBits())
    while (hi - lo >= 16) {
        if (depth-- == 0) {
            values.sort(lo, hi + 1)
            return values[k]
        }
        // the median of the first, middle and last as the pivot, put first
        val mid = (lo + hi) ushr 1
        if (values[mid] < values[lo]) swap(values, mid, lo)
        if (values[hi] < values[lo]) swap(values, hi, lo)
        if (values[hi] < values[mid]) swap(values, hi, mid)
        swap(values, lo, mid)
        // Hoare's partition, stopping on equal values (balanced when many are equal)
        val pivot = values[lo]
        var i = lo
        var j = hi + 1
        while (true) {
            while (values[++i] < pivot) if (i == hi) break
            while (pivot < values[--j]) if (j == lo) break
            if (i >= j) break
            swap(values, i, j)
        }
        swap(values, lo, j)
        if (j > k) hi = j - 1 else if (j < k) lo = j + 1 else return values[k]
    }
    // insertion sort of the few left
    for (a in lo + 1..hi) {
        val x = values[a]
        var b = a - 1
        while (b >= lo && values[b] > x) {
            values[b + 1] = values[b]
            b--
        }
        values[b + 1] = x
    }
    return values[k]
}

private fun swap(values: DoubleArray, a: Int, b: Int) {
    val t = values[a]; values[a] = values[b]; values[b] = t
}

/**
 * The median of values[from until to] (the mean of the two middle ones for an even count) in the order of
 * Double.compareTo, as of the sorted values, null if none; the range rearranged.
 */
internal fun medianOf(values: DoubleArray, from: Int = 0, to: Int = values.size): Double? {
    val n = to - from
    if (n <= 0) return null
    val m = from + n / 2
    if (n >= SAMPLED_SELECTION) sampledRanks(values, from, to, if (n % 2 == 1) m else m - 1, m)?.let { (low, high) ->
        return if (n % 2 == 1) high else (low + high) / 2
    }
    val upper = selectKth(values, from, to, m)
    return if (n % 2 == 1) upper else (largestBefore(values, from, to, m) + upper) / 2
}

/**
 * The [percentile] (0 to 100) of values[from until to], interpolated linearly as [percentileOfSorted] of the sorted
 * values, null if none; the range rearranged.
 */
internal fun percentileOf(values: DoubleArray, from: Int, to: Int, percentile: Double): Double? {
    val n = to - from
    if (n <= 0) return null
    val position = (n - 1) * percentile / 100.0
    val low = kotlin.math.floor(position).toInt()
    val high = minOf(low + 1, n - 1)
    if (n >= SAMPLED_SELECTION) sampledRanks(values, from, to, from + low, from + high)?.let { (lowValue, highValue) ->
        return lowValue + (highValue - lowValue) * (position - low)
    }
    val lowValue = selectKth(values, from, to, from + low)
    val highValue = if (high == low) lowValue else smallestAfter(values, from, to, from + low)
    return lowValue + (highValue - lowValue) * (position - low)
}

/** From this many values, [medianOf] and [percentileOf] select from a sample first ([sampledRanks]). */
private const val SAMPLED_SELECTION = 1 shl 15

/**
 * The values of ranks [k] and [k2] (k2 == k or k + 1) of values[from until to] as [selectKth] gives them, found as
 * Floyd and Rivest do: a sorted sample of about 8·sqrt(n) values gives two bounds that the ranks are almost surely
 * between, one pass counts the values below the lower bound and copies those between the bounds (without a branch to
 * mispredict), and the ranks are selected among those few. Null if the ranks were not between the bounds (then
 * [selectKth] on all of them); the NaNs moved to the end of the range.
 */
private fun sampledRanks(values: DoubleArray, from: Int, to: Int, k: Int, k2: Int): Pair<Double, Double>? {
    var end = to
    var i = from
    while (i < end) {
        if (values[i].isNaN()) {
            end--
            val t = values[i]; values[i] = values[end]; values[end] = t
        } else i++
    }
    if (k >= end) return Double.NaN to Double.NaN
    if (k2 >= end) return null
    return ranksWithoutNaN(values, from, end, k, k2)
}

/**
 * [sampledRanks] of values[from until end], which hold no NaN (null if one does), read only: the bounds from a sorted sample, then in chunks
 * (in parallel where [overChunks] is) the values below the lower bound counted and those between the bounds copied.
 */
internal fun ranksWithoutNaN(values: DoubleArray, from: Int, end: Int, k: Int, k2: Int): Pair<Double, Double>? {
    val n = end - from
    if (n < SAMPLED_SELECTION) return null
    val s = (8 * kotlin.math.sqrt(n.toDouble())).toInt()
    val sample = DoubleArray(s) { values[from + ((it.toLong() * n) / s).toInt()] }
    val r = ((k - from).toLong() * s / n).toInt()
    val d = 3 * kotlin.math.sqrt(s.toDouble()).toInt() + 2
    // the two of the sample selected, not the sample sorted: the second right of the first, the sample partitioned there
    val lo = if (r - d <= 0) Double.NEGATIVE_INFINITY else introselect(sample, 0, s - 1, r - d)
    val hi = if (r + d + 1 >= s) Double.POSITIVE_INFINITY else introselect(sample, maxOf(0, r - d), s - 1, r + d + 1)
    val capacity = (4L * n * (2 * d + 2) / s + 64).toInt().coerceAtMost(n)
    val chunks = if (ParallelGroups.worth(n)) ParallelGroups.chunks(n) else 1
    val parts = overChunks(n, chunks) { _, f, t -> valuesBetween(values, from + f, from + t, lo, hi, (capacity.toLong() * (t - f) / n).toInt() + 64) }
    var below = 0
    var count = 0
    for (part in parts) {
        if (part.values == null || part.nan) return null
        below += part.below
        count += part.count
    }
    if (count > capacity) return null
    val between = DoubleArray(count)
    var at = 0
    for (part in parts) { part.values!!.copyInto(between, at, 0, part.count); at += part.count }
    val a = k - from - below
    val b = k2 - from - below
    if (a < 0 || b >= count) return null
    // many between the bounds still: narrowed again as these were (their ranks among them), else selected
    val narrowed = if (count >= SAMPLED_SELECTION) ranksWithoutNaN(between, 0, count, a, b) else null
    var low = narrowed?.first ?: introselect(between, 0, count - 1, a)
    var high = narrowed?.second ?: if (b == a) low else {
        var best = between[a + 1]
        for (j in a + 2 until count) if (between[j] < best) best = between[j]
        best
    }
    if (low == 0.0) low = zeroOfRank(values, from, end, k)
    if (high == 0.0) high = zeroOfRank(values, from, end, k2)
    return low to high
}

/** Of values[from until to]: how many are below [lo], and those from [lo] to [hi] (null if more than [capacity]); whether one is NaN. */
private class ValuesBetween(val below: Int, val values: DoubleArray?, val count: Int, val nan: Boolean)

private fun valuesBetween(values: DoubleArray, from: Int, to: Int, lo: Double, hi: Double, capacity: Int): ValuesBetween {
    // one more than the capacity: each value is written at count, which grows by one for those kept only (no branch,
    // mispredicted for the values near the bounds: a third of the time of the pass)
    val between = DoubleArray(capacity + 1)
    var count = 0
    var below = 0
    // v below lo and above hi by the signs of v - lo and hi - v (+ 0.0: no -0.0, whose sign would count a zero below a
    // zero), not by comparisons, which the JVM compiles to branches mispredicted half the time (6 ms of a median of a
    // million values against 1); an infinite bound, whose difference with an infinity would be NaN, not tested
    val testLo = lo != Double.NEGATIVE_INFINITY
    val testHi = hi != Double.POSITIVE_INFINITY
    var nan = false
    for (j in from until to) {
        val v = values[j]
        val a = if (testLo) signOf(v - lo + 0.0) else 0
        val b = if (testHi) signOf(hi - v + 0.0) else 0
        below += a
        nan = nan or (v != v)
        between[count] = v
        count += 1 - (a or b)
        if (count > capacity) return ValuesBetween(below, null, count, nan)
    }
    return ValuesBetween(below, between, count, nan)
}

/** Whether values[from until to] hold a NaN, read in chunks (in parallel where [overChunks] is). */
internal fun hasNaN(values: DoubleArray, from: Int, to: Int): Boolean {
    val n = to - from
    val chunks = if (ParallelGroups.worth(n)) ParallelGroups.chunks(n) else 1
    return overChunks(n, chunks) { _, f, t ->
        var nan = false
        for (j in from + f until from + t) { val v = values[j]; nan = nan or (v != v) }
        nan
    }.any { it }
}

/** 1 if [d] is negative (-0.0 included), else 0 (NaN: either, by the platform): its sign bit, without a branch. */
@Suppress("NOTHING_TO_INLINE")
internal inline fun signOf(d: Double): Int = (d.toRawBits() ushr 63).toInt()

/** The indices of the [strings] in the order of String.compareTo (equal ones in their order): on several threads where there are. */
internal expect fun sortedByString(strings: List<String>): IntArray

/** From how many strings they are sorted by their first characters as numbers ([sortByCharacters]), fewer by comparing them. */
private const val MANY_STRINGS = 1024

/**
 * The indices of the [strings] in the order of String.compareTo, equal ones in their order: as [sortedByString], but many
 * of them by their characters packed in numbers and sorted as these, where a Long is not an object.
 */
internal fun sortedStrings(strings: List<String>): IntArray {
    if (longsAreObjects || strings.size < MANY_STRINGS) return sortedByString(strings)
    val order = ownRows(strings.size)
    sortByCharacters(strings.toTypedArray(), order, 0, order.size, 0)
    return order
}

/**
 * The [order] from [from] until [to] sorted by the [strings] it gives the indices of, stably, their first [offset]
 * characters the same: by the characters after those they all share, as many as a key of 64 bits holds; then those of the
 * same key by the characters that follow, on their own. The strings themselves are then read once for most, not at each
 * comparison.
 */
private fun sortByCharacters(strings: Array<String>, order: IntArray, from: Int, to: Int, offset: Int) {
    val n = to - from
    if (n < MANY_STRINGS) {
        val rows = order.copyOfRange(from, to)
        stableSort(rows, IntComparator { a, b -> strings[a].compareTo(strings[b]) })
        rows.copyInto(order, from)
        return
    }
    val chunks = doubleChunks(n)
    val first = strings[order[from]]
    val start = overBlocks(n, chunks) { _, f, t ->
        val shared = intArrayOf(first.length)
        inBlocks(from + f, from + t) { a, b -> if (shared[0] > offset) shared[0] = sharedCharacters(strings, order, a, b, first, offset, shared[0]) }
        maxOf(offset, shared[0])
    }.min()
    // 8 bits a character where they fit (0 the end of the string), else 17
    val keys = LongArray(n)
    var bits = 8
    val wide = overBlocks(n, chunks) { _, f, t ->
        val wide = BooleanArray(1)
        inBlocks(f, t) { a, b -> if (!wide[0] && !packCharacters(strings, order, from, a, b, start, 8, keys)) wide[0] = true }
        wide[0]
    }.any { it }
    if (wide) {
        bits = 17
        overRows(n, chunks) { f, t -> packCharacters(strings, order, from, f, t, start, 17, keys) }
    }
    val positions = ownRows(n)
    radixSort(positions, keys.copyOf())
    val rows = order.copyOfRange(from, to)
    overRows(n, chunks) { f, t -> for (j in f until t) order[from + j] = rows[positions[j]] }
    // the strings of the same key, unless they all end within it (equal then)
    val last = (1L shl bits) - 1
    val runs = IntArrayList()
    val begun = IntArray(1)
    inBlocks(1, n) { f, t ->
        var i = begun[0]
        var key = keys[positions[f - 1]]
        for (j in f until t) {
            val k = keys[positions[j]]
            if (k != key) {
                if (j - i > 1 && key and last != 0L) { runs.add(from + i); runs.add(from + j) }
                i = j
                key = k
            }
        }
        begun[0] = i
    }
    if (n - begun[0] > 1 && keys[positions[n - 1]] and last != 0L) { runs.add(from + begun[0]); runs.add(from + n) }
    val count = runs.size / 2
    if (count == 0) return
    val next = start + 64 / bits
    overChunks(count, minOf(count, chunks)) { _, f, t ->
        for (k in f until t) {
            val a = runs[2 * k]
            val b = runs[2 * k + 1]
            if (b - a > 16) sortByCharacters(strings, order, a, b, next)
            else for (x in a + 1 until b) {
                val row = order[x]
                var y = x - 1
                while (y >= a && strings[order[y]] > strings[row]) { order[y + 1] = order[y]; y-- }
                order[y + 1] = row
            }
        }
    }
}

/**
 * How many characters the strings of the [order] from [from] until [to] all share with the [first] one, at least
 * [offset] and at most [atMost].
 */
private fun sharedCharacters(strings: Array<String>, order: IntArray, from: Int, to: Int, first: String, offset: Int, atMost: Int): Int {
    var shared = atMost
    for (i in from until to) {
        val s = strings[order[i]]
        val most = minOf(shared, s.length)
        var k = minOf(offset, most)
        while (k < most && s[k] == first[k]) k++
        shared = k
        if (shared <= offset) return offset
    }
    return maxOf(offset, shared)
}

/**
 * The characters from [start] on of the strings of the [order], [bits] each, plus one (0 past the end), the first the
 * highest, in [keys] from [f] until [t] (those of order[from + f] on): false if one does not fit.
 */
private fun packCharacters(strings: Array<String>, order: IntArray, from: Int, f: Int, t: Int, start: Int, bits: Int, keys: LongArray): Boolean {
    val characters = 64 / bits
    val most = (1 shl bits) - 1
    for (i in f until t) {
        val s = strings[order[from + i]]
        var key = 0L
        for (k in start until start + characters) {
            val c = if (k < s.length) s[k].code + 1 else 0
            if (c > most) return false
            key = (key shl bits) or c.toLong()
        }
        keys[i] = key
    }
    return true
}
