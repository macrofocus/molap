/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * What the filter of a dimension keeps, as a condition on its column (a clause of UW Mosaic's selections):
 * the rows kept as a set is what [SubsetDataFrame] computes; the clause says which, to show them as text
 * ([text]), to give them to an assistant, and as an [expression] of [org.molap.expression.ExpressionParser]'s language
 * that `DataFrame.filter(expression)` evaluates to the same rows.
 *
 * @author Luc Girardin
 */
sealed class Clause {
    /** The column of the dimension (null for rows chosen one by one). */
    abstract val column: Any?

    /** The clause in words, e.g. `Distance between 500 and 1000`, `Carrier is AA or DL`. */
    abstract val text: String

    /**
     * The clause in the language of [org.molap.expression.ExpressionParser], e.g. `[Distance] >= 500 AND [Distance] <=
     * 1000`, keeping the same rows; null where the language cannot say it (rows chosen one by one, values without a
     * literal such as dates or null).
     */
    abstract val expression: String?

    override fun toString(): String = text

    /**
     * The rows whose value lies from [from] to [to] (both included), or outside ([to], [from]) when [from] is greater
     * ([inverted]): a range filter, as dragging the handles of an axis sets it. Rows without a value (null, NaN) are
     * left out. Inverted with [from] and [to] the same, the rows with any other value ([OrdinalDimension.filterOut]).
     */
    class Interval(override val column: Any?, from: Any, val to: Any) : Clause() {
        /** Whether the range is the outside of the two limits. */
        val inverted: Boolean = RangeOrder.compare(from, to) > 0

        /** The limit that the range starts from, above [to] when it is [inverted]. */
        val from: Any = if (from is RangeOrder.JustAbove) from.value else from

        /** Whether the range leaves out one value only. */
        private val leavesOutOne: Boolean get() = inverted && RangeOrder.compare(from, to) == 0

        override val text: String
            get() = when {
                leavesOutOne -> "$column is not ${display(to)}"
                inverted -> "$column not between ${display(to)} and ${display(from)}"
                else -> "$column between ${display(from)} and ${display(to)}"
            }

        override val expression: String?
            get() {
                val f = limit(from) ?: return null
                val t = limit(to) ?: return null
                val c = field(column)
                // Null is below every value for the comparisons, so in no range but outside of them: ruled out. NaN, above every
                // number, too: ISNAN fails for a null, and NaN does not compare with a text
                val hasValue = if (from is Number && to is Number) " AND NOT ISNAN($c)" else " AND $c IS NOT NULL"
                return when {
                    inverted -> "$c NOT BETWEEN $t AND $f$hasValue"
                    from is Number -> "$c BETWEEN $f AND $t"
                    else -> "$c BETWEEN $f AND $t AND $c IS NOT NULL"
                }
            }
    }

    /**
     * The rows whose number lies in one of the [ranges]: the bins of a histogram chosen, those next to each other
     * joined. Only finite numbers are kept (those the bins count).
     */
    class Ranges(override val column: Any?, val ranges: List<Range>) : Clause() {
        /** From [start] (null: no lower bound) to [end] (null: no upper bound), each included or not. */
        class Range(val start: Double?, val startIncluded: Boolean, val end: Double?, val endIncluded: Boolean)

        override val text: String
            get() = if (ranges.isEmpty()) "$column has no value kept" else "$column " + ranges.joinToString(" or ") { r ->
                when {
                    r.start == null && r.end == null -> "is any number"
                    r.start == null -> (if (r.endIncluded) "at most " else "below ") + display(r.end!!)
                    r.end == null -> (if (r.startIncluded) "at least " else "above ") + display(r.start)
                    else -> "from ${display(r.start)}${if (r.startIncluded) "" else " (excluded)"} to ${display(r.end)}" + if (r.endIncluded) "" else " (excluded)"
                }
            }

        override val expression: String?
            get() {
                if (ranges.isEmpty()) return "FALSE"
                val c = field(column)
                val terms = ranges.map { r ->
                    val parts = ArrayList<String>()
                    if (r.start != null) parts += "$c ${if (r.startIncluded) ">=" else ">"} ${literal(r.start)}"
                    if (r.end != null) parts += "$c ${if (r.endIncluded) "<=" else "<"} ${literal(r.end)}"
                    // The bins hold finite numbers only: neither NaN nor the infinities beyond the open bounds
                    if (r.start == null) parts.add(0, "$c >= ${literal(-Double.MAX_VALUE)}")
                    if (r.end == null) parts += "$c <= ${literal(Double.MAX_VALUE)}"
                    parts.joinToString(" AND ")
                }
                return if (terms.size == 1) terms[0] else terms.joinToString(" OR ") { "($it)" }
            }
    }

    /** The rows whose value is one of the [values] (none of them if [excluded]): the categories chosen. */
    class Values(override val column: Any?, val values: List<Any?>, val excluded: Boolean = false) : Clause() {
        override val text: String
            get() = when {
                values.isEmpty() -> if (excluded) "$column is anything" else "$column is nothing"
                excluded -> "$column is not " + words.joinToString(" nor ")
                else -> "$column is " + words.joinToString(" or ")
            }

        /** Once those that read the same, as 1 and 1.0. */
        private val words: List<String> get() = values.map { display(it) }.distinct()

        override val expression: String?
            get() {
                if (values.isEmpty()) return if (excluded) "TRUE" else "FALSE"
                val c = field(column)
                val hasNull = values.any { it == null }
                val literals = values.filterNotNull().map { literal(it) ?: return null }
                // IN fails a null (as in SQL): IS NULL says whether it is kept
                return if (!excluded) {
                    val inValues = if (literals.isEmpty()) null else if (literals.size == 1) "$c = ${literals[0]}" else "$c IN (${literals.joinToString(", ")})"
                    when {
                        inValues == null -> "$c IS NULL"
                        hasNull -> "($c IS NULL OR $inValues)"
                        else -> inValues
                    }
                } else {
                    val notIn = if (literals.isEmpty()) null else if (literals.size == 1) "$c != ${literals[0]}" else "$c NOT IN (${literals.joinToString(", ")})"
                    when {
                        notIn == null -> "$c IS NOT NULL"
                        // NOT IN fails a null, != of a text does not
                        hasNull -> "$c NOT IN (${literals.joinToString(", ")})"
                        else -> "($c IS NULL OR $notIn)"
                    }
                }
            }
    }

    /**
     * The rows in the chosen [bins] of a binning whose bins are not values of the column (a strategy of the caller):
     * in words only.
     */
    class Bins(override val column: Any?, val bins: List<Any?>, val excluded: Boolean = false) : Clause() {
        override val text: String get() = "$column ${if (excluded) "not " else ""}in the bins " + bins.joinToString(", ") { display(it) }
        override val expression: String? get() = null
    }

    /**
     * The rows chosen one by one ([count] of them), as a lasso or a click of a view does, or the filter of an assistant; in the
     * words of the [description] if there is one ([RowsDimension]).
     */
    class Rows(val count: Int, val description: String? = null) : Clause() {
        override val column: Any? get() = null
        override val text: String get() = description ?: "$count rows chosen"
        override val expression: String? get() = null
    }

    /**
     * The rows that the search [query] matches in the [columns] of a [org.molap.search.TextIndex] (a search box:
     * [SearchDimension]), each of its words starting a word of the row, case and accents aside. In words only: the
     * language has no folding of accents nor match of word beginnings.
     */
    class Search(val query: String, val columns: List<Any?>) : Clause() {
        override val column: Any? get() = null
        override val text: String get() = "Search: \"$query\""
        override val expression: String? get() = null
    }

    companion object {
        /** A column of the language: quoted between brackets, which it cannot contain. */
        internal fun field(column: Any?): String = "[$column]"

        /**
         * A limit of a range as a literal: a Long from 2^53 on as a Double, since a range compares the numbers as such, the
         * language two Longs exactly.
         */
        private fun limit(value: Any): String? =
            literal(if (value is Long && (value >= 9007199254740992L || value <= -9007199254740992L)) value.toDouble() else value)

        /** A value as a literal of the language: numbers, strings, booleans; null for the others. */
        internal fun literal(value: Any?): String? = when (value) {
            is Double -> if (value.isFinite()) double(value) else null
            is Float -> if (value.isFinite()) double(value.toDouble()) else null
            // The language reads the digits without the sign: those of the lowest Int are a Long, of the lowest Long nothing
            is Int, is Short, is Byte -> literal((value as Number).toLong())
            is Long -> if (value > Int.MIN_VALUE && value <= Int.MAX_VALUE) value.toString() else if (value > Long.MIN_VALUE) "${value}L" else null
            is Boolean -> if (value) "TRUE" else "FALSE"
            is String -> "'" + value.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "\\r") + "'"
            else -> null
        }

        /**
         * A double with a decimal point, its exponent as `E` (Kotlin/JS writes `7`, `1e+21` and `0` where the JVM writes `7.0`,
         * `1.0E21` and `-0.0`).
         */
        private fun double(value: Double): String {
            if (value == 0.0 && 1.0 / value < 0.0) return "-0.0"
            val text = value.toString().replace("e+", "E").replace('e', 'E')
            val e = text.indexOf('E')
            val mantissa = if (e < 0) text else text.substring(0, e)
            return (if (mantissa.contains('.')) mantissa else "$mantissa.0") + (if (e < 0) "" else text.substring(e))
        }

        internal fun display(value: Any?): String = when (value) {
            null -> "missing"
            is Double -> if (value == kotlin.math.floor(value) && kotlin.math.abs(value) < 1e15) value.toLong().toString() else value.toString()
            // An array by its elements
            else -> RangeOrder.textOf(value)
        }
    }
}
