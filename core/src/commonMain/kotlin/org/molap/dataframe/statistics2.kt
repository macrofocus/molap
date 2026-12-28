/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.IntegerRangeUniqueIndex
import kotlin.math.E
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sqrt

/*
 * More statistics of columns, after Polars: skew, kurtosis, cov, mode, entropy, product, Spearman's correlation, and
 * quantiles interpolated as the methods of Polars and NumPy; with the aggregations of groups that GroupAggregations
 * names (last, nUnique, skew, kurtosis, quantile, product). The numbers are read unboxed (doublesOf), nulls left out.
 */

/**
 * How a quantile falls between two numbers, at the position (n - 1) * q of the n numbers sorted (as Polars' and
 * NumPy's methods): [LINEAR] interpolated between the two, [LOWER] the one below, [HIGHER] the one above, [NEAREST]
 * the nearest (the one above at halfway, as Polars), [MIDPOINT] their mean.
 *
 * @author Luc Girardin
 */
enum class Interpolation { LINEAR, LOWER, HIGHER, NEAREST, MIDPOINT }

/**
 * How [corr] measures a correlation: Pearson's of the values, or Spearman's (Pearson's of their average ranks).
 *
 * @author Luc Girardin
 */
enum class CorrelationMethod { PEARSON, SPEARMAN }

/**
 * The [percentile] (from 0 to 100) of the numbers of the [column], interpolated as [method] says; null if none. NaN
 * counts as the largest number. The numbers selected (quickselect), not sorted.
 */
fun <C> DataFrame<*, C, *>.percentile(column: C, percentile: Double, method: Interpolation): Double? {
    require(percentile in 0.0..100.0) { "A percentile is from 0 to 100: $percentile" }
    return quantile(column, percentile / 100.0, method)
}

/**
 * The [quantile] (from 0 to 1) of the numbers of the [column], interpolated as [method] says, as Polars' `quantile`;
 * null if none. NaN counts as the largest number. The numbers selected (quickselect), not sorted.
 */
fun <C> DataFrame<*, C, *>.quantile(column: C, quantile: Double, method: Interpolation = Interpolation.LINEAR): Double? {
    require(quantile in 0.0..1.0) { "A quantile is from 0 to 1: $quantile" }
    require(columnIndex.contains(column)) { "No column $column" }
    val numbers = numbersOf(column)
    if (numbers.isEmpty()) return null
    // NaN moved to the end: the largest
    var n = numbers.size
    var i = 0
    while (i < n) {
        if (numbers[i].isNaN()) { numbers[i] = numbers[n - 1]; numbers[n - 1] = Double.NaN; n-- } else i++
    }
    val position = (numbers.size - 1) * quantile
    val low = floor(position).toInt()
    fun at(k: Int): Double {
        if (k >= n) return Double.NaN
        select(numbers, 0, n, k)
        return numbers[k]
    }
    fun next(k: Int): Double {
        // after select(k): the (k + 1)-th is the smallest on the right of k
        if (k + 1 >= numbers.size) return at(k)
        if (k + 1 >= n) return Double.NaN
        var m = numbers[k + 1]
        for (j in k + 2 until n) if (numbers[j] < m) m = numbers[j]
        return m
    }
    val fraction = position - low
    return when (method) {
        Interpolation.LOWER -> at(low)
        Interpolation.HIGHER -> if (fraction == 0.0) at(low) else { at(low); next(low) }
        Interpolation.NEAREST -> at(if (fraction >= 0.5) low + 1 else low)
        Interpolation.MIDPOINT -> if (fraction == 0.0) at(low) else { val a = at(low); (a + next(low)) / 2 }
        Interpolation.LINEAR -> if (fraction == 0.0) at(low) else { val a = at(low); a + (next(low) - a) * fraction }
    }
}

/** The quantile [q] of the numbers sorted in [sorted] from [from] until [to] (not empty), as [method] says. */
internal fun quantileOfSorted(sorted: DoubleArray, from: Int, to: Int, q: Double, method: Interpolation): Double {
    val position = (to - from - 1) * q
    val low = floor(position).toInt()
    val fraction = position - low
    val high = minOf(low + 1, to - from - 1)
    val a = sorted[from + low]
    val b = sorted[from + high]
    return when (method) {
        Interpolation.LOWER -> a
        Interpolation.HIGHER -> if (fraction == 0.0) a else b
        Interpolation.NEAREST -> if (fraction >= 0.5) b else a
        Interpolation.MIDPOINT -> if (fraction == 0.0) a else (a + b) / 2
        Interpolation.LINEAR -> if (fraction == 0.0) a else a + (b - a) * fraction
    }
}

/**
 * Places in [values] at [k] the number that a sort of [from] until [to] would put there, the smaller ones before it and
 * the larger after (no NaN among them): a quickselect, median of three, a sort past a depth of 2 log2 n.
 */
internal fun select(values: DoubleArray, from: Int, to: Int, k: Int) {
    var lo = from
    var hi = to - 1
    var depth = 2 * (32 - (to - from).countLeadingZeroBits())
    while (hi > lo) {
        if (depth-- == 0) { values.sort(lo, hi + 1); return }
        val mid = (lo + hi) ushr 1
        // the median of three as pivot
        if (values[mid] < values[lo]) swap(values, mid, lo)
        if (values[hi] < values[lo]) swap(values, hi, lo)
        if (values[hi] < values[mid]) swap(values, hi, mid)
        val pivot = values[mid]
        var i = lo
        var j = hi
        while (i <= j) {
            while (values[i] < pivot) i++
            while (values[j] > pivot) j--
            if (i <= j) { swap(values, i, j); i++; j-- }
        }
        if (k <= j) hi = j else if (k >= i) lo = i else return
    }
}

private fun swap(values: DoubleArray, a: Int, b: Int) {
    val t = values[a]; values[a] = values[b]; values[b] = t
}

/** The numbers of the [column], nulls left out (NaN kept), in a new array. */
internal fun <C> DataFrame<*, C, *>.numbersOf(column: C): DoubleArray {
    val (values, nulls) = doublesOf(column)
    if (nulls == null) return values
    var n = 0
    for (i in values.indices) if (!nulls[i]) values[n++] = values[i]
    return values.copyOf(n)
}

/**
 * The skewness of the numbers of the [column] (nulls left out), as Polars' `skew`: biased by default (the moments
 * m3 / m2^1.5), else adjusted (Fisher-Pearson's, as pandas' `skew`); null if none or, adjusted, fewer than three; NaN
 * if all are equal.
 */
fun <C> DataFrame<*, C, *>.skew(column: C, bias: Boolean = true): Double? {
    require(columnIndex.contains(column)) { "No column $column" }
    val numbers = numbersOf(column)
    return skewOf(numbers, 0, numbers.size, bias)
}

/**
 * The kurtosis of the numbers of the [column] (nulls left out), as Polars' `kurtosis`: Fisher's (a normal
 * distribution 0) unless not [fisher] (Pearson's, 3), biased unless not [bias] (then as pandas' `kurt`, null for fewer
 * than four); null if none.
 */
fun <C> DataFrame<*, C, *>.kurtosis(column: C, fisher: Boolean = true, bias: Boolean = true): Double? {
    require(columnIndex.contains(column)) { "No column $column" }
    val numbers = numbersOf(column)
    return kurtosisOf(numbers, 0, numbers.size, fisher, bias)
}

/** The central moments m2, m3, m4 (divided by n) of the numbers from [from] until [to]: two passes. */
private fun moments(values: DoubleArray, from: Int, to: Int): DoubleArray {
    val n = to - from
    var mean = 0.0
    for (i in from until to) mean += values[i]
    mean /= n
    var m2 = 0.0; var m3 = 0.0; var m4 = 0.0
    for (i in from until to) {
        val d = values[i] - mean
        val d2 = d * d
        m2 += d2; m3 += d2 * d; m4 += d2 * d2
    }
    return doubleArrayOf(m2 / n, m3 / n, m4 / n)
}

internal fun skewOf(values: DoubleArray, from: Int, to: Int, bias: Boolean): Double? {
    val n = to - from
    if (n == 0 || (!bias && n < 3)) return null
    val (m2, m3) = moments(values, from, to)
    val g1 = m3 / (m2 * sqrt(m2))
    return if (bias) g1 else g1 * sqrt(n.toDouble() * (n - 1)) / (n - 2)
}

internal fun kurtosisOf(values: DoubleArray, from: Int, to: Int, fisher: Boolean, bias: Boolean): Double? {
    val n = to - from
    if (n == 0 || (!bias && n < 4)) return null
    val m = moments(values, from, to)
    val g2 = m[2] / (m[0] * m[0]) - 3
    val excess = if (bias) g2 else ((n + 1) * g2 + 6) * (n - 1) / ((n - 2).toDouble() * (n - 3))
    return if (fisher) excess else excess + 3
}

/**
 * The covariance of the numbers of the columns [a] and [b] over the rows where both have one, their products of
 * deviations divided by n - [ddof] (of a sample by default, as Polars' and pandas' `cov`); NaN for [ddof] rows or fewer.
 */
fun <C> DataFrame<*, C, *>.cov(a: C, b: C, ddof: Int = 1): Double {
    require(columnIndex.contains(a)) { "No column $a" }
    require(columnIndex.contains(b)) { "No column $b" }
    return covariance(doublesOf(a, share = true), doublesOf(b, share = true), ddof)
}

/**
 * The covariances of the numeric [columns] (all numeric ones if none), pair by pair over the rows where both have a
 * number (as pandas' `cov`): a row and a column per column, the first column, "column", naming the row (as [corr]).
 */
fun <C> DataFrame<*, C, *>.cov(vararg columns: C, ddof: Int = 1): ColumnStoreDataFrame<Int, Any?> {
    val chosen = numericColumns(columns)
    val data = chosen.map { doublesOf(it, share = true) }
    return matrix(chosen) { x, y -> covariance(data[x], data[y], ddof) }
}

private fun covariance(x: Pair<DoubleArray, BooleanArray?>, y: Pair<DoubleArray, BooleanArray?>, ddof: Int): Double {
    val (xs, xn) = x
    val (ys, yn) = y
    var n = 0
    var mx = 0.0; var my = 0.0
    for (i in xs.indices) {
        if ((xn != null && xn[i]) || (yn != null && yn[i])) continue
        n++; mx += xs[i]; my += ys[i]
    }
    if (n <= ddof) return Double.NaN
    mx /= n; my /= n
    var s = 0.0
    for (i in xs.indices) {
        if ((xn != null && xn[i]) || (yn != null && yn[i])) continue
        s += (xs[i] - mx) * (ys[i] - my)
    }
    return s / (n - ddof)
}

/**
 * The correlations of the numeric [columns] (all numeric ones if none) by [method], pair by pair over the rows where
 * both have a number: Pearson's as [corr] of columns, or Spearman's (Pearson's of the average ranks of those rows, as
 * Polars' and pandas' `corr(method="spearman")`). A row and a column per column, the first column, "column", naming the row.
 */
fun <C> DataFrame<*, C, *>.corr(vararg columns: C, method: CorrelationMethod): ColumnStoreDataFrame<Int, Any?> {
    if (method == CorrelationMethod.PEARSON) return corr(*columns)
    val chosen = numericColumns(columns)
    val data = chosen.map { doublesOf(it) }
    return matrix(chosen) { a, b ->
        val (x, xn) = data[a]
        val (y, yn) = data[b]
        val rows = IntArrayList(x.size)
        for (i in x.indices) if ((xn == null || !xn[i]) && (yn == null || !yn[i])) rows.add(i)
        val rx = averageRanks(DoubleArray(rows.size) { x[rows[it]] })
        val ry = averageRanks(DoubleArray(rows.size) { y[rows[it]] })
        pearson(rx, ry)
    }
}

private fun <C> DataFrame<*, C, *>.numericColumns(columns: Array<out C>): List<C> {
    for (c in columns) require(columnIndex.contains(c)) { "No column $c" }
    return if (columns.isEmpty()) columns().filter { getColumnClass(it) in ColumnSlice.NUMERIC } else columns.asList()
}

private fun <C> DataFrame<*, C, *>.matrix(chosen: List<C>, value: (Int, Int) -> Double): ColumnStoreDataFrame<Int, Any?> {
    val k = chosen.size
    val result: List<Pair<Any?, DataColumn<*>>> =
        listOf<Pair<Any?, DataColumn<*>>>("column" to dataColumnOf(String::class, chosen.map { getColumnName(it) ?: it.toString() })) +
            chosen.indices.map { b -> (chosen[b] as Any?) to DoubleColumn(DoubleArray(k) { a -> value(a, b) }) }
    return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, k - 1), result)
}

private fun pearson(x: DoubleArray, y: DoubleArray): Double {
    val n = x.size
    if (n == 0) return Double.NaN
    val mx = x.average()
    val my = y.average()
    var sxy = 0.0; var sxx = 0.0; var syy = 0.0
    for (i in 0 until n) {
        val dx = x[i] - mx
        val dy = y[i] - my
        sxy += dx * dy; sxx += dx * dx; syy += dy * dy
    }
    return sxy / sqrt(sxx * syy)
}

/** The ranks of the [values] from 1, equal values given the mean of their ranks, NaN the largest. */
internal fun averageRanks(values: DoubleArray): DoubleArray {
    val n = values.size
    val order = ownRows(n)
    radixSort(order, LongArray(n) { sortableBits(values[it]) })
    val ranks = DoubleArray(n)
    var i = 0
    while (i < n) {
        var j = i
        while (j + 1 < n && values[order[j + 1]].compareTo(values[order[i]]) == 0) j++
        val rank = (i + j) / 2.0 + 1
        for (k in i..j) ranks[order[k]] = rank
        i = j + 1
    }
    return ranks
}

/**
 * The most frequent values of the [column] (all of them when several are as frequent), in the order they first appear;
 * null counts as a value unless [dropNull], as Polars' `mode`. Empty if the data frame has no row.
 */
fun <C> DataFrame<*, C, *>.mode(column: C, dropNull: Boolean = false): List<Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    val groups = groups(listOf(column))
    val firsts = columnAt(column, groups.firsts)
    val counts = rowCounts(groups)
    var best = 0
    for (g in 0 until groups.count) if (counts[g] > best && !(dropNull && firsts.isNull(g))) best = counts[g]
    return (0 until groups.count).filter { counts[it] == best && best > 0 && !(dropNull && firsts.isNull(it)) }.map { firsts[it] }
}

/**
 * The entropy of the numbers of the [column] taken as the weights of a distribution, as Polars' `entropy`: -Σ p ln p
 * over the probabilities p = x / Σx if [normalize] (else the numbers themselves), in the [base] (e by default); nulls
 * left out, zeros adding nothing. The entropy of the frequencies of the values is that of `valueCounts(column)`'s counts.
 */
fun <C> DataFrame<*, C, *>.entropy(column: C, base: Double = E, normalize: Boolean = true): Double {
    require(columnIndex.contains(column)) { "No column $column" }
    val numbers = numbersOf(column)
    val sum = if (normalize) numbers.sum() else 1.0
    var h = 0.0
    for (x in numbers) {
        val p = x / sum
        if (p != 0.0) h -= p * ln(p)
    }
    return h / ln(base)
}

/** The product of the numbers of the [column] (nulls left out), 1 if none, as Polars' `product`. */
fun <C> DataFrame<*, C, *>.product(column: C): Double {
    require(columnIndex.contains(column)) { "No column $column" }
    var p = 1.0
    for (x in numbersOf(column)) p *= x
    return p
}

/** The number of distinct values of the [column], null one of them, as Polars' `n_unique`. */
fun <C> DataFrame<*, C, *>.nUnique(column: C): Int {
    require(columnIndex.contains(column)) { "No column $column" }
    return groups(listOf(column)).count
}

// ---------------------------------------------------------------------------------------------------------------------
// Aggregations of groups

/**
 * The numbers of each of [k] groups (by [codes]) one after the other: group g from [offsets] g until [offsets] g + 1.
 *
 * @author Luc Girardin
 */
internal class GroupedNumbers(val offsets: IntArray, val values: DoubleArray)

internal fun <C> DataFrame<*, C, *>.groupedNumbers(column: C, codes: IntArray, k: Int): GroupedNumbers {
    val (values, nulls) = doublesOf(column)
    val offsets = IntArray(k + 1)
    for (i in values.indices) if (nulls == null || !nulls[i]) offsets[codes[i] + 1]++
    for (g in 1..k) offsets[g] += offsets[g - 1]
    val fill = offsets.copyOf()
    val grouped = DoubleArray(offsets[k])
    for (i in values.indices) if (nulls == null || !nulls[i]) grouped[fill[codes[i]]++] = values[i]
    return GroupedNumbers(offsets, grouped)
}

private val INTEGRAL = setOf(Int::class, Long::class, Short::class, Byte::class)

/** The aggregations of groups added after the first ones (see [GroupAggregations]). */
internal fun <C> moreAggregations(source: DataFrame<*, C, *>, groups: Groups, a: GroupAggregation<C>): DataColumn<*> {
    val k = groups.count
    val codes = groups.codes
    val column = a.column!!
    return when (a.kind) {
        GroupAggregation.Kind.LAST -> {
            val lasts = IntArray(k)
            for (i in codes.indices) lasts[codes[i]] = i
            source.columnAt(column, lasts)
        }
        GroupAggregation.Kind.N_UNIQUE -> {
            val values = source.groups(listOf(column))
            val pairs = LongIntMap()
            val counts = IntArray(k)
            for (i in codes.indices) {
                val size = pairs.size
                pairs.getOrPut(codes[i].toLong() * values.count + values.codes[i], size)
                if (pairs.size > size) counts[codes[i]]++
            }
            IntColumn(counts)
        }
        GroupAggregation.Kind.SKEW, GroupAggregation.Kind.KURTOSIS -> {
            val numbers = source.groupedNumbers(column, codes, k)
            val result = arrayOfNulls<Double>(k)
            for (g in 0 until k) {
                val from = numbers.offsets[g]
                val to = numbers.offsets[g + 1]
                result[g] = if (a.kind == GroupAggregation.Kind.SKEW) skewOf(numbers.values, from, to, a.bias)
                else kurtosisOf(numbers.values, from, to, a.fisher, a.bias)
            }
            DoubleColumn(DoubleArray(k) { result[it] ?: 0.0 }, NullMask.of(k) { result[it] == null })
        }
        GroupAggregation.Kind.QUANTILE -> {
            val numbers = source.groupedNumbers(column, codes, k)
            val result = DoubleArray(k)
            for (g in 0 until k) {
                val from = numbers.offsets[g]
                val to = numbers.offsets[g + 1]
                if (to == from) continue
                numbers.values.sort(from, to)
                result[g] = quantileOfSorted(numbers.values, from, to, a.percentile, a.method)
            }
            DoubleColumn(result, NullMask.of(k) { numbers.offsets[it + 1] == numbers.offsets[it] })
        }
        GroupAggregation.Kind.PRODUCT -> {
            if (source.getColumnClass(column) in INTEGRAL) {
                val products = LongArray(k) { 1L }
                val values = source.readIntegers(column)
                if (values != null) {
                    val (longs, nulls) = values
                    for (i in codes.indices) if (nulls == null || !nulls[i]) products[codes[i]] *= longs[i]
                } else {
                    val all = source.readValues(column)
                    for (i in all.indices) (all[i] as? Number)?.let { products[codes[i]] *= it.toLong() }
                }
                LongColumn(products)
            } else {
                val products = DoubleArray(k) { 1.0 }
                val (values, nulls) = source.doublesOf(column)
                for (i in values.indices) if (nulls == null || !nulls[i]) products[codes[i]] *= values[i]
                DoubleColumn(products)
            }
        }
        GroupAggregation.Kind.CORR -> {
            val (xs, xn) = source.doublesOf(column)
            val (ys, yn) = source.doublesOf(a.other!!)
            // two passes, as pearson: the means of the rows where both have a number, then the sums of the products
            val counts = IntArray(k)
            val mx = DoubleArray(k)
            val my = DoubleArray(k)
            for (i in codes.indices) {
                if ((xn != null && xn[i]) || (yn != null && yn[i])) continue
                val g = codes[i]
                counts[g]++; mx[g] += xs[i]; my[g] += ys[i]
            }
            for (g in 0 until k) if (counts[g] > 0) { mx[g] /= counts[g]; my[g] /= counts[g] }
            val sxy = DoubleArray(k)
            val sxx = DoubleArray(k)
            val syy = DoubleArray(k)
            for (i in codes.indices) {
                if ((xn != null && xn[i]) || (yn != null && yn[i])) continue
                val g = codes[i]
                val dx = xs[i] - mx[g]
                val dy = ys[i] - my[g]
                sxy[g] += dx * dy; sxx[g] += dx * dx; syy[g] += dy * dy
            }
            DoubleColumn(DoubleArray(k) { g -> if (counts[g] < 2) Double.NaN else sxy[g] / sqrt(sxx[g] * syy[g]) })
        }
        else -> throw IllegalStateException("Not one of the further aggregations: ${a.kind}")
    }
}

/**
 * The integers of the [column] as longs (0 where null) and where they are null, read unboxed from a column of Int or
 * Long; null if the column is not held so.
 */
internal fun <C> DataFrame<*, C, *>.readIntegers(column: C): Pair<LongArray, BooleanArray?>? {
    val slice = columnSlice(column) ?: return null
    // in chunks where there are many
    return integersOf(slice)
}
