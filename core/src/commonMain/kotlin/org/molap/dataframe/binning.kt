/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.math.floor

/*
 * Numbers binned and clipped, after Polars' cut, qcut and clip: views whose column is computed whole on primitive
 * arrays when first read, again after any change of the data frame. The bins are a dictionary column of their labels.
 */

/**
 * A column [into] (the [column] itself by default) added or replaced with the bin of the number of the [column] among
 * those the [breaks] (increasing) bound, as Polars' `cut`: a dictionary column of the labels of the bins (all of them,
 * in order, used or not), [labels] if given (one more than the breaks), else as Polars writes them: "(-inf, 1]",
 * "(1, 2]", "(2, inf]", or "[-inf, 1)", "[1, 2)", "[2, inf)" if [leftClosed]. Bins of the same label are one value. Null where
 * the number is null or NaN.
 */
fun <R, C> DataFrame<R, C, *>.cut(column: C, breaks: DoubleArray, labels: List<String>? = null, into: C = column, leftClosed: Boolean = false): DataFrame<R, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    for (i in 1 until breaks.size) require(breaks[i] > breaks[i - 1]) { "The breaks do not increase: ${breaks.toList()}" }
    val names = labels?.also { require(it.size == breaks.size + 1) { "${it.size} labels for ${breaks.size + 1} bins" } } ?: binLabels(breaks, leftClosed)
    val copy = breaks.copyOf()
    return withComputedColumn(into, String::class) { df -> binned(df, column, copy, names, leftClosed) }
}

/**
 * A column [into] (the [column] itself by default) added or replaced with the bin of the number of the [column] among
 * the [quantiles] (from 0 to 1, increasing) of the numbers of the column, as Polars' `qcut`: the breaks are those
 * quantiles (interpolated linearly), the bins labelled as [cut] does. Breaks equal to one another fail unless
 * [allowDuplicates], which keeps one of them. Computed again, quantiles included, when the data frame changes.
 */
fun <R, C> DataFrame<R, C, *>.qcut(
    column: C,
    quantiles: DoubleArray,
    labels: List<String>? = null,
    into: C = column,
    leftClosed: Boolean = false,
    allowDuplicates: Boolean = false,
): DataFrame<R, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    for (q in quantiles) require(q in 0.0..1.0) { "A quantile is from 0 to 1: $q" }
    for (i in 1 until quantiles.size) require(quantiles[i] > quantiles[i - 1]) { "The quantiles do not increase: ${quantiles.toList()}" }
    val qs = quantiles.copyOf()
    return withComputedColumn(into, String::class) { df ->
        val numbers = df.numbersOf(column).filter { !it.isNaN() }.toDoubleArray().also { it.sort() }
        var breaks = if (numbers.isEmpty()) DoubleArray(0) else DoubleArray(qs.size) { quantileOfSorted(numbers, 0, numbers.size, qs[it], Interpolation.LINEAR) }
        if (breaks.toSet().size < breaks.size) {
            require(allowDuplicates) { "Quantiles of $column equal to one another: ${breaks.toList()} (allowDuplicates keeps one of them)" }
            breaks = breaks.distinct().toDoubleArray()
        }
        val names = labels?.also { require(it.size == breaks.size + 1) { "${it.size} labels for ${breaks.size + 1} bins" } } ?: binLabels(breaks, leftClosed)
        binned(df, column, breaks, names, leftClosed)
    }
}

/** [qcut] into [bins] bins of as many numbers, the quantiles 1/bins, 2/bins… (as Polars' `qcut` of a number). */
fun <R, C> DataFrame<R, C, *>.qcut(
    column: C,
    bins: Int,
    labels: List<String>? = null,
    into: C = column,
    leftClosed: Boolean = false,
    allowDuplicates: Boolean = false,
): DataFrame<R, C, Any?> {
    require(bins >= 1) { "At least one bin: $bins" }
    return qcut(column, DoubleArray(bins - 1) { (it + 1).toDouble() / bins }, labels, into, leftClosed, allowDuplicates)
}

private fun <C> binned(df: DataFrame<*, C, *>, column: C, breaks: DoubleArray, labels: List<String>, leftClosed: Boolean): DataColumn<*> {
    val (values, nulls) = df.doublesOf(column)
    // a label given to several bins once in the dictionary: its rows are one group
    val distinct = labels.distinct()
    val codeOf = if (distinct.size == labels.size) null else IntArray(labels.size) { distinct.indexOf(labels[it]) }
    val codes = IntArray(values.size) { i ->
        val v = values[i]
        if ((nulls != null && nulls[i]) || v.isNaN()) -1 else {
            // the number of breaks below the value (at or below if left closed): its bin
            var lo = 0
            var hi = breaks.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (if (leftClosed) breaks[mid] <= v else breaks[mid] < v) lo = mid + 1 else hi = mid
            }
            if (codeOf == null) lo else codeOf[lo]
        }
    }
    return DictionaryColumn(codes, distinct, String::class)
}

/** The labels of the bins of the [breaks], as Polars writes them. */
private fun binLabels(breaks: DoubleArray, leftClosed: Boolean): List<String> {
    val bounds = listOf(Double.NEGATIVE_INFINITY) + breaks.toList() + Double.POSITIVE_INFINITY
    return (0 until bounds.size - 1).map { i ->
        if (leftClosed) "[${formatBreak(bounds[i])}, ${formatBreak(bounds[i + 1])})" else "(${formatBreak(bounds[i])}, ${formatBreak(bounds[i + 1])}]"
    }
}

/** A break as Polars writes it: "inf", "-inf", whole numbers without decimals (1, not 1.0), no exponent (0.00001). */
internal fun formatBreak(x: Double): String = when {
    x == Double.POSITIVE_INFINITY -> "inf"
    x == Double.NEGATIVE_INFINITY -> "-inf"
    x == floor(x) && kotlin.math.abs(x) < 1e15 -> x.toLong().toString()
    else -> plainDecimal(x.toString())
}

/** The decimal [text] of a number ("1.0E-5", "1e-7", "1.5E20") without its exponent ("0.00001"). */
private fun plainDecimal(text: String): String {
    val e = text.indexOfFirst { it == 'E' || it == 'e' }
    if (e < 0) return text
    val negative = text.startsWith("-")
    val mantissa = text.substring(if (negative) 1 else 0, e)
    val exponent = text.substring(e + 1).removePrefix("+").toInt()
    val point = mantissa.indexOf('.').let { if (it < 0) mantissa.length else it }
    val digits = mantissa.replace(".", "")
    val position = point + exponent // the digits before the point
    val plain = when {
        position <= 0 -> "0." + "0".repeat(-position) + digits
        position >= digits.length -> digits + "0".repeat(position - digits.length)
        else -> digits.substring(0, position) + "." + digits.substring(position)
    }
    val trimmed = if (plain.contains('.')) plain.trimEnd('0').trimEnd('.') else plain
    val leading = trimmed.trimStart('0').let { if (it.startsWith(".") || it.isEmpty()) "0$it" else it }
    return if (negative) "-$leading" else leading
}

/**
 * A column [into] (the [column] itself by default) added or replaced with the numbers of the [column] limited to
 * [lower] and [upper] (either may be null: no limit), as Polars' `clip`: nulls and NaN kept. A column of Int or Long
 * keeps its class, its bounds converted to it as Polars casts them (toward zero); others give Doubles. Distinct from
 * the geometric clip(column, mask).
 */
fun <R, C> DataFrame<R, C, *>.clip(column: C, lower: Double? = null, upper: Double? = null, into: C = column): DataFrame<R, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    require(lower == null || upper == null || lower <= upper) { "The lower bound $lower is above the upper $upper" }
    val type = getColumnClass(column)
    val integral = type == Int::class || type == Long::class
    return withComputedColumn(into, if (integral) type else Double::class) { df ->
        val integers = if (integral) df.readIntegers(column) else null
        if (integers != null) {
            val (longs, nulls) = integers
            val lo = lower?.let { if (type == Int::class) it.toInt().toLong() else it.toLong() } ?: Long.MIN_VALUE
            val hi = upper?.let { if (type == Int::class) it.toInt().toLong() else it.toLong() } ?: Long.MAX_VALUE
            val mask = nulls?.let { flags -> flagMask(flags) }
            if (type == Int::class) IntColumn(IntArray(longs.size) { longs[it].coerceIn(lo, hi).toInt() }, mask)
            else LongColumn(LongArray(longs.size) { longs[it].coerceIn(lo, hi) }, mask)
        } else {
            val (values, nulls) = df.doublesOf(column)
            val lo = if (integral) lower?.let { it.toLong().toDouble() } else lower
            val hi = if (integral) upper?.let { it.toLong().toDouble() } else upper
            val clipped = DoubleArray(values.size) { i ->
                val v = values[i]
                if (v.isNaN()) v else if (lo != null && v < lo) lo else if (hi != null && v > hi) hi else v
            }
            val result = DoubleColumn(clipped, nulls?.let { flags -> flagMask(flags) })
            if (integral) DataColumnBuilder(type, values.size, lenient = true).addAll(result.toList()).build() else result
        }
    }
}
