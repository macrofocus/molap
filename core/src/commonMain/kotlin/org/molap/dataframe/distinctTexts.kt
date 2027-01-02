/*
 * Copyright (c) 2027 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * The distinct texts of a part of a column, coded in the order they first appear in it: hashed and compared where they
 * are (the characters of a CSV, the bytes of a Parquet page), made strings only once those of all parts are joined
 * ([joinTexts]).
 *
 * @author Luc Girardin
 */
@InternalMolapApi
abstract class DistinctTexts {
    /** The number of distinct texts. */
    var size = 0
        private set

    /** The hash of each text, by code. */
    var hashes = IntArray(16)
        private set

    // the code + 1 of the text in each slot, 0 if free
    private var table = IntArray(64)

    /** The text of the [code]. */
    abstract fun text(code: Int): String

    /** Whether the text of the [code] is that of [otherCode] in [other], of the same class, their hashes being equal. */
    abstract fun isSame(code: Int, other: DistinctTexts, otherCode: Int): Boolean

    /** The code of the text of the [hash] that [matches] the one of a code, or a new one, given to [added]. */
    protected inline fun code(hash: Int, matches: (code: Int) -> Boolean, added: (code: Int) -> Unit): Int {
        var slot = firstSlot(hash)
        while (true) {
            val code = codeAt(slot)
            if (code < 0) break
            if (hashes[code] == hash && matches(code)) return code
            slot = nextSlot(slot)
        }
        return add(hash, slot).also(added)
    }

    @PublishedApi
    internal fun firstSlot(hash: Int): Int = mixed(hash) and (table.size - 1)

    @PublishedApi
    internal fun nextSlot(slot: Int): Int = (slot + 1) and (table.size - 1)

    @PublishedApi
    internal fun codeAt(slot: Int): Int = table[slot] - 1

    @PublishedApi
    internal fun add(hash: Int, slot: Int): Int {
        val code = size
        if (code == hashes.size) hashes = hashes.copyOf(code * 2)
        hashes[code] = hash
        table[slot] = code + 1
        size = code + 1
        if (size * 2 > table.size) table = slotsOf(hashes, size, table.size * 2)
        return code
    }
}

private fun mixed(hash: Int): Int = (hash * -0x61c88647).let { it xor (it ushr 16) }

/** The slots, [length] of them, of the codes until [size] by their [hashes]: the code + 1 in each, 0 if free. */
private fun slotsOf(hashes: IntArray, size: Int, length: Int): IntArray {
    val table = IntArray(length)
    val mask = length - 1
    for (code in 0 until size) {
        var slot = mixed(hashes[code]) and mask
        while (table[slot] != 0) slot = (slot + 1) and mask
        table[slot] = code + 1
    }
    return table
}

/**
 * The distinct [texts] of the parts of a column, in the order they first appear: in the first part, then in the next.
 *
 * @author Luc Girardin
 */
@InternalMolapApi
class JoinedTexts(val texts: List<String>, /** For each part, the code in [texts] of each of its codes. */ val codes: List<IntArray>)

/** The distinct texts one thread takes at least, where the parts are joined by several. */
private const val TEXTS_PER_THREAD = 1 shl 12

/**
 * The texts of the [parts] (all of one class) joined, null if there are more than [limit]. In parallel where
 * [mapInParallel] is: each thread joins the texts whose hash falls to it, in the order of the parts, and marks where each
 * first appears; the texts are then numbered from these marks.
 */
@InternalMolapApi
fun joinTexts(parts: List<DistinctTexts>, limit: Int = Int.MAX_VALUE): JoinedTexts? {
    val total = parts.sumOf { it.size.toLong() }
    if (parts.size == 1) return if (total > limit) null else JoinedTexts(textsOf(parts[0]), listOf(IntArray(parts[0].size) { it }))
    var shift = 32
    if (parallelProcessors > 1 || ParallelGroups.forced) {
        while (shift > 26 && (1 shl (32 - shift)) < parallelProcessors && (total ushr (32 - shift)) >= 2 * TEXTS_PER_THREAD) shift--
        if (ParallelGroups.forced) shift = minOf(shift, 30)
    }
    val shares = List(1 shl (32 - shift)) { it }
    // for each text of each part, its code among those of its share, and whether it is the first of its kind
    val codes = parts.map { IntArray(it.size) }
    val first = parts.map { BooleanArray(it.size) }
    val sizes = shares.mapInParallel { share -> joinShare(parts, share, shift, codes, first) }
    val distinct = sizes.sumOf { it.toLong() }
    if (distinct > limit) return null
    val indices = parts.indices.toList()
    val starts = indices.mapInParallel { k -> val flags = first[k]; var n = 0; for (i in flags.indices) if (flags[i]) n++; n }
        .runningFold(0) { sum, n -> sum + n }
    val numbers = shares.map { IntArray(sizes[it]) }
    val texts = arrayOfNulls<String>(distinct.toInt())
    indices.mapInParallel { k ->
        val part = parts[k]
        var n = starts[k]
        for (i in 0 until part.size) if (first[k][i]) {
            numbers[shareOf(part.hashes[i], shift)][codes[k][i]] = n
            texts[n++] = part.text(i)
        }
    }
    indices.mapInParallel { k ->
        val hashes = parts[k].hashes
        val own = codes[k]
        for (i in own.indices) own[i] = numbers[shareOf(hashes[i], shift)][own[i]]
    }
    @Suppress("UNCHECKED_CAST")
    return JoinedTexts((texts as Array<String>).asList(), codes)
}

/** The texts of one part, a large one made strings in parallel. */
@OptIn(InternalMolapApi::class)
private fun textsOf(part: DistinctTexts): List<String> {
    if (part.size < 2 * TEXTS_PER_THREAD) return List(part.size) { part.text(it) }
    return (0 until part.size step TEXTS_PER_THREAD).toList()
        .mapInParallel { from -> List(minOf(TEXTS_PER_THREAD, part.size - from)) { part.text(from + it) } }.flatten()
}

/** The share of the texts a hash falls to: by its upper bits, the slots being given by the lower ones. */
private fun shareOf(hash: Int, shift: Int): Int = if (shift == 32) 0 else mixed(hash) ushr shift

/** Joins the texts of the [parts] that fall to the [share], their [codes] in it and the [first] of each kind noted; how many there are. */
@OptIn(InternalMolapApi::class)
private fun joinShare(parts: List<DistinctTexts>, share: Int, shift: Int, codes: List<IntArray>, first: List<BooleanArray>): Int {
    var size = 0
    var hashes = IntArray(64)
    // where the text of each code first appears
    var partOf = IntArray(64)
    var codeIn = IntArray(64)
    var table = IntArray(256)
    for (k in parts.indices) {
        val part = parts[k]
        val own = part.hashes
        inBlocks(0, part.size) { from, to ->
            for (i in from until to) {
                val hash = own[i]
                if (shareOf(hash, shift) != share) continue
                var slot = mixed(hash) and (table.size - 1)
                var code: Int
                while (true) {
                    code = table[slot] - 1
                    if (code < 0 || (hashes[code] == hash && parts[partOf[code]].isSame(codeIn[code], part, i))) break
                    slot = (slot + 1) and (table.size - 1)
                }
                if (code < 0) {
                    code = size
                    if (code == hashes.size) {
                        hashes = hashes.copyOf(code * 2)
                        partOf = partOf.copyOf(code * 2)
                        codeIn = codeIn.copyOf(code * 2)
                    }
                    hashes[code] = hash
                    partOf[code] = k
                    codeIn[code] = i
                    table[slot] = code + 1
                    size = code + 1
                    if (size * 2 > table.size) table = slotsOf(hashes, size, table.size * 2)
                    first[k][i] = true
                }
                codes[k][i] = code
            }
        }
    }
    return size
}
