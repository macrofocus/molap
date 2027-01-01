/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

import kotlin.math.ceil
import kotlin.math.pow

/**
 * What to read of a dataset of N-dimensional arrays (an [ArrayDataset]: a group of a Zarr store): the group (its path
 * in the store, "" for the root), the variables, a slice of each dimension (all of a dimension not named), and the
 * dimensions [spread] into columns (the bands of a GeoTIFF: [ArrayDataset.toDataFrame]). Written after the location as
 * a fragment, so that reopening it reads the same: `data.zarr#group=era5;vars=t2m,tp;time=0:24;lat=0:721:4;level=3`,
 * `dem.tif#vars=dem;spread=band`.
 *
 * @author Luc Girardin
 */
data class ArraySelection(
    val group: String,
    val variables: List<String>,
    val slices: Map<String, ArraySlice> = emptyMap(),
    val spread: List<String> = emptyList(),
) {
    /** The selection as the fragment of a location (without its "#"), read back by [parse]. */
    fun fragment(): String = buildList {
        if (group.isNotEmpty()) add("group=$group")
        add("vars=" + variables.joinToString(","))
        if (spread.isNotEmpty()) add("spread=" + spread.joinToString(","))
        for ((dim, s) in slices) add("$dim=" + if (s.count == 1) "${s.start}" else "${s.start}:${s.stop}" + if (s.step != 1) ":${s.step}" else "")
    }.joinToString(";")

    companion object {
        /**
         * The slices proposed for [variables] of [dataset]: all of every dimension when that makes at most [limit] rows;
         * else the leading dimensions (time, level...) at their first index, one after the other, until it does; then, if
         * the remaining grid is still too large, every n-th element of its dimensions. The dimensions [spread] into
         * columns make no rows: all of them kept.
         */
        fun defaultSlices(dataset: ArrayDataset, variables: List<String>, limit: Long, spread: List<String> = emptyList()): Map<String, ArraySlice> {
            val dims = dataset.dimensionsOf(variables).filter { it !in spread }
            val slices = LinkedHashMap<String, ArraySlice>()
            fun rows() = dataset.rowCount(variables, slices, spread)
            for (d in dims.dropLast(2)) {
                if (rows() <= limit) break
                slices[d] = ArraySlice.index(0)
            }
            if (rows() > limit) {
                val rest = dims.filter { it !in slices }
                val step = ceil((rows().toDouble() / limit).pow(1.0 / maxOf(1, rest.size))).toInt()
                for (d in rest) slices[d] = ArraySlice(0, dataset.dimensions.getValue(d), step)
            }
            return slices
        }

        /**
         * The columns of [ArrayDataset.toDataFrame] for [variables] of [dataset]: a column per dimension not [spread],
         * and per variable a column per combination of the indices of its dimensions spread ([slices] of them).
         */
        fun columnCount(dataset: ArrayDataset, variables: List<String>, slices: Map<String, ArraySlice>, spread: List<String>): Int {
            val dims = dataset.dimensionsOf(variables)
            fun count(d: String) = (slices[d] ?: ArraySlice.all(dataset.dimensions.getValue(d))).count
            return dims.count { it !in spread } + variables.sumOf { v ->
                dataset[v]?.dimensions.orEmpty().filter { it in spread }.fold(1) { n, d -> n * count(d) }
            }
        }

        /** The selection of a fragment, null when it names no variables. */
        fun parse(fragment: String): ArraySelection? {
            var group = ""
            var variables: List<String>? = null
            var spread: List<String> = emptyList()
            val slices = LinkedHashMap<String, ArraySlice>()
            for (part in fragment.split(';', '&').map { decodePercent(it) }.filter { it.isNotBlank() }) {
                val key = part.substringBefore('=').trim()
                val value = part.substringAfter('=', "").trim()
                when (key) {
                    "group" -> group = value.trim('/')
                    "vars", "variables" -> variables = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    "spread" -> spread = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    else -> {
                        val numbers = value.split(':').map { it.trim().toIntOrNull() }
                        slices[key] = when (numbers.size) {
                            1 -> ArraySlice.index(numbers[0] ?: 0)
                            else -> ArraySlice(numbers[0] ?: 0, numbers[1] ?: Int.MAX_VALUE, numbers.getOrNull(2) ?: 1)
                        }
                    }
                }
            }
            return variables?.let { ArraySelection(group, it, slices, spread) }
        }

        /** [text] with its %XX escapes (of UTF-8 bytes) decoded and its "+" as spaces, as in a URL; a broken escape kept. */
        internal fun decodePercent(text: String): String {
            if ('%' !in text && '+' !in text) return text
            fun hex(c: Char): Int = when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> -1
            }
            val bytes = ArrayList<Byte>(text.length)
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '%' && i + 2 < text.length && hex(text[i + 1]) >= 0 && hex(text[i + 2]) >= 0) {
                    bytes.add((hex(text[i + 1]) * 16 + hex(text[i + 2])).toByte())
                    i += 3
                } else if (c == '+') {
                    bytes.add(' '.code.toByte())
                    i++
                } else {
                    val end = if (c.isHighSurrogate() && i + 1 < text.length) i + 2 else i + 1
                    text.substring(i, end).encodeToByteArray().forEach { bytes.add(it) }
                    i = end
                }
            }
            return bytes.toByteArray().decodeToString()
        }
    }
}
