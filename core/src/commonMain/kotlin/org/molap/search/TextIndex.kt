/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.search

import org.molap.dataframe.DataFrame
import org.molap.subset.SortedArraySetOperations

/**
 * A word-prefix index of the texts of some columns of a table, for a search box:
 * a query matches the rows that have, for each of its words, a word starting with it ("dell 27" matches "Dell
 * UltraSharp 27"), whatever their case and accents ([TextFolding]). Words are the runs of letters and digits; the words
 * of the query are those of its tokens (separated by spaces), so "e-mail" asks for a word starting with "e" and one
 * starting with "mail".
 *
 * Tokens that look like codes (ISIN, NDC, barcode, ticker: at least 4 letters and digits, one of them a digit, once
 * spaces, dashes and dots removed) also match a cell whose whole value is that code once its own spaces, dashes and
 * dots are removed (cells of at most 32 such characters, a digit at least for two letters): "978-3-16-148410-0" finds
 * "9783161484100" and the other way round; and the whole query too, if it has several tokens ("DE 000 1102" finds
 * "DE0001102").
 *
 * The rows are numbers from 0 to [rowCount] (the addresses of a data frame). The words are kept sorted in one array of
 * characters, each with the rows it occurs in (sorted, without boxing) and, per occurrence, whether it is in the first
 * of the [columns] (the title, ranked first by [matchesRanked]). Built by a [Builder] in steps (a caller in a browser
 * adds a few thousand rows per frame, then [Builder.prepare]s the index a part per frame), saved and read again by
 * [write] and [read]. Immutable: one index may be queried from several threads.
 *
 * @author Luc Girardin
 */
class TextIndex private constructor(
    /** The number of rows indexed; the rows matched are below it. */
    val rowCount: Int,
    /** The names of the columns indexed, the first one the title. */
    val columns: List<String>,
    private val words: Dictionary,
    private val codes: Dictionary,
) {
    /** The number of distinct words. */
    val wordCount: Int get() = words.size

    /** The number of (word, row) pairs: the size of the index, about 4 bytes each in memory. */
    val postingCount: Int get() = words.postings.size + codes.postings.size

    /** The rows matching [query], sorted; null when it has no word (no search: every row). */
    fun matches(query: String?): IntArray? {
        val q = Query.parse(query) ?: return null
        return evaluate(q, Bits(rowCount))
    }

    /**
     * At most [limit] rows matching [query], the most relevant first: those whose cell is the code asked for (or that
     * have it as a word: a code written without separators is a word only), then those with more of the words of the
     * query in the title column (the first one; a whole word counting more than a beginning), then in the order of the
     * rows. Null when the query has no word.
     */
    fun matchesRanked(query: String?, limit: Int = Int.MAX_VALUE): IntArray? {
        val q = Query.parse(query) ?: return null
        val bits = Bits(rowCount)
        val rows = evaluate(q, bits)
        if (rows.isEmpty() || limit <= 0) return IntArray(0)
        val scores = IntArray(rows.size)
        val wordsAsked = q.tokens.flatMap { it.words }.distinct()
        for (word in wordsAsked) {
            val lo = words.lowerBound(word)
            val hi = words.prefixEnd(word, lo)
            if (lo == hi) continue
            // Title occurrences: 2 for the word itself, 1 for a word starting with it
            val exact = if (words.equalsAt(lo, word)) lo else -1
            addTitleScores(rows, scores, bits, lo, hi, exact)
        }
        val codesAsked = q.codes()
        for (code in codesAsked) {
            // The cells that are the code with separators, and the words that are the code (cells without separators)
            val i = codes.exactIndex(code)
            if (i >= 0) bits.mark(codes.postings, codes.offsets[i], codes.offsets[i + 1])
            val w = words.exactIndex(code)
            if (w >= 0) bits.mark(words.postings, words.offsets[w], words.offsets[w + 1])
            if (i < 0 && w < 0) continue
            for (k in rows.indices) if (bits[rows[k]]) scores[k] += CODE_SCORE
            if (i >= 0) bits.unmark(codes.postings, codes.offsets[i], codes.offsets[i + 1])
            if (w >= 0) bits.unmark(words.postings, words.offsets[w], words.offsets[w + 1])
        }
        // A counting sort on the scores (small numbers), stable: the rows in their order within a score
        val max = scores.maxOrNull() ?: 0
        val counts = IntArray(max + 2)
        for (s in scores) counts[max - s + 1]++
        for (s in 1 until counts.size) counts[s] += counts[s - 1]
        val ordered = IntArray(rows.size)
        for (k in rows.indices) ordered[counts[max - scores[k]]++] = rows[k]
        return if (ordered.size > limit) ordered.copyOf(limit) else ordered
    }

    private fun addTitleScores(rows: IntArray, scores: IntArray, bits: Bits, lo: Int, hi: Int, exact: Int) {
        for (pass in 0..1) {
            val from = if (pass == 0) lo else exact
            val to = if (pass == 0) hi else exact + 1
            if (from < 0) continue
            val start = words.offsets[from]
            val end = words.offsets[to]
            for (p in start until end) if (words.isTitle(p)) bits.set(words.postings[p])
            for (k in rows.indices) if (bits[rows[k]]) scores[k]++
            for (p in start until end) bits.clear(words.postings[p])
        }
    }

    private fun evaluate(q: Query, bits: Bits): IntArray {
        // The cheapest token first: its rows are the candidates the others filter
        val tokens = q.tokens.sortedBy { cost(it) }
        var candidates: IntArray? = null
        for (token in tokens) {
            candidates = evaluate(token, candidates, bits)
            if (candidates.isEmpty()) break
        }
        var result = candidates ?: IntArray(0)
        if (q.whole != null) {
            result = SortedArraySetOperations.unionSortedArrays(result, code(q.whole, joined = true, null, bits))
        }
        return result
    }

    private fun cost(token: Token): Long =
        (token.words.minOfOrNull { words.cost(words.lowerBound(it), words.prefixEnd(it, words.lowerBound(it))) } ?: 0L) +
            (token.code?.let { codes.cost(it) } ?: 0L)

    /** The rows among [candidates] (all if null) matching [token]: all its words, or its code. */
    private fun evaluate(token: Token, candidates: IntArray?, bits: Bits): IntArray {
        var rows: IntArray? = candidates
        val ranges = token.words.map { w -> val lo = words.lowerBound(w); lo to words.prefixEnd(w, lo) }.sortedBy { words.cost(it.first, it.second) }
        var empty = token.words.isEmpty()
        for ((lo, hi) in ranges) {
            rows = words.rows(lo, hi, rows, bits)
            if (rows.isEmpty()) { empty = true; break }
        }
        var result = if (empty) IntArray(0) else rows ?: IntArray(0)
        if (token.code != null) {
            result = SortedArraySetOperations.unionSortedArrays(result, code(token.code, token.words.size > 1, candidates, bits))
        }
        return result
    }

    /** The rows among [candidates] whose cell is [code] (separators removed), or, if [joined], with a word starting with it. */
    private fun code(code: String, joined: Boolean, candidates: IntArray?, bits: Bits): IntArray {
        val i = codes.exactIndex(code)
        var result = if (i >= 0) codes.rows(i, i + 1, candidates, bits) else IntArray(0)
        if (joined) {
            val lo = words.lowerBound(code)
            val hi = words.prefixEnd(code, lo)
            if (hi > lo) result = SortedArraySetOperations.unionSortedArrays(result, words.rows(lo, hi, candidates, bits))
        }
        return result
    }

    /** The index as bytes: [read] gives it back. Little-endian, words front-coded, rows as varint deltas. */
    fun write(): ByteArray {
        val out = ByteWriter()
        for (b in MAGIC) out.byte(b.code)
        out.int32(VERSION)
        out.varint(rowCount.toLong())
        out.varint(columns.size.toLong())
        for (c in columns) out.string(c)
        words.write(out)
        codes.write(out)
        return out.toByteArray()
    }

    override fun toString(): String = "TextIndex(rows=$rowCount, columns=$columns, words=${words.size}, codes=${codes.size}, postings=$postingCount)"

    /**
     * Builds a [TextIndex] in steps: [add] the rows in their order, a range at a time (in a browser, a range per frame
     * keeps it responsive), then [build]. [value] gives the value of a row (0 until [rowCount]) in a column (0 until
     * the number of [columns]); its text is indexed (numbers without a needless ".0"); null is left out.
     */
    class Builder(val rowCount: Int, val columns: List<String>, private val value: (row: Int, column: Int) -> Any?) {
        private val words = Accumulator()
        private val codes = Accumulator()

        /** The next row to add: the rows before it are indexed. */
        var nextRow: Int = 0
            private set

        /** Whether every row is indexed. */
        val isComplete: Boolean get() = nextRow >= rowCount

        /** Indexes the rows from [fromRow] (at least the rows already added) until [toRow] (excluded). */
        fun add(fromRow: Int = nextRow, toRow: Int = rowCount): Builder {
            require(fromRow >= nextRow) { "Rows are added in their order: $fromRow is before $nextRow" }
            require(toRow <= rowCount) { "Row $toRow beyond $rowCount" }
            for (row in fromRow until toRow) {
                for (column in columns.indices) {
                    val text = text(value(row, column)) ?: continue
                    addText(row, column == 0, text)
                }
            }
            nextRow = maxOf(nextRow, toRow)
            return this
        }

        private fun addText(row: Int, title: Boolean, text: String) {
            val folded = TextFolding.fold(text)
            forEachWord(folded) { start, end -> words.add(folded.substring(start, end), row, title) }
            val code = strip(folded)
            if (code.length != folded.length && code.length <= MAX_CODE && isCode(code) && isCodeCell(code)) codes.add(code, row, title)
        }

        /**
         * Does a part of the work of [build] on the rows added (sorting the words, laying out the index), about [work]
         * comparisons or words; returns whether it is done, when [build] takes no time. A caller in a browser calls it
         * once per frame after the last [add], until it returns true. Rows added later start it again.
         */
        fun prepare(work: Int = 50_000): Boolean {
            val left = words.prepare(work)
            if (left > 0) codes.prepare(left)
            return words.isPrepared && codes.isPrepared
        }

        /** The index of the rows added (those not added match nothing), what [prepare] did not do done at once. */
        fun build(): TextIndex = TextIndex(rowCount, columns.toList(), words.build(), codes.build())
    }

    companion object {
        private val MAGIC = "MLTI"
        private const val VERSION = 1
        private const val MIN_CODE = 4
        private const val MAX_CODE = 32
        private const val CODE_SCORE = 1000

        /** The index of the rows `0 until rowCount`, at once. */
        fun build(rowCount: Int, columns: List<String>, value: (row: Int, column: Int) -> Any?): TextIndex =
            Builder(rowCount, columns, value).add().build()

        /** A builder of the index of [columns] of [dataFrame], its rows numbered by their addresses. */
        fun <R, C> builder(dataFrame: DataFrame<R, C, *>, columns: List<C>): Builder =
            Builder(dataFrame.rowCount, columns.map { it.toString() }) { row, column -> dataFrame.getValueAt(dataFrame.getRowKey(row), columns[column]) }

        /** The index of [columns] of [dataFrame], at once, its rows numbered by their addresses. */
        fun <R, C> of(dataFrame: DataFrame<R, C, *>, columns: List<C>): TextIndex = builder(dataFrame, columns).add().build()

        /** The index written by [write]; throws [IllegalArgumentException] if [bytes] are not one, or of another version. */
        fun read(bytes: ByteArray): TextIndex {
            val input = ByteReader(bytes)
            for (b in MAGIC) require(input.byte() == b.code) { "Not a text index" }
            val version = input.int32()
            require(version == VERSION) { "Text index of version $version, not $VERSION" }
            val rowCount = input.count(Int.MAX_VALUE)
            val columns = List(input.count(input.remaining)) { input.string() }
            val words = Dictionary.read(input, rowCount)
            val codes = Dictionary.read(input, rowCount)
            return TextIndex(rowCount, columns, words, codes)
        }

        /**
         * The parts of [text] that [query] matches, as ranges of its characters: the beginnings of its words that a
         * word of the query starts (the longest one), or the whole text (without spaces around) if it is the code asked.
         */
        fun highlights(text: String, query: String?): List<IntRange> {
            val q = Query.parse(query) ?: return emptyList()
            val folded = TextFolding.fold(text)
            val stripped = strip(folded)
            if (isCode(stripped) && stripped in q.codes()) {
                var start = 0
                var end = text.length
                while (start < end && isSeparator(folded[start])) start++
                while (end > start && isSeparator(folded[end - 1])) end--
                return listOf(start until end)
            }
            val asked = (q.tokens.flatMap { it.words } + q.tokens.filter { it.words.size > 1 }.mapNotNull { it.code } + listOfNotNull(q.whole)).distinct()
            val ranges = ArrayList<IntRange>()
            forEachWord(folded) { start, end ->
                var best = 0
                for (w in asked) if (w.length > best && w.length <= end - start && folded.startsWith(w, start)) best = w.length
                if (best > 0) ranges.add(start until start + best)
            }
            return ranges
        }

        /** The folded words of [text], as the index splits them. */
        fun words(text: String): List<String> {
            val folded = TextFolding.fold(text)
            val result = ArrayList<String>()
            forEachWord(folded) { start, end -> result.add(folded.substring(start, end)) }
            return result
        }

        internal fun text(value: Any?): String? = when (value) {
            null -> null
            is String -> value
            is Double -> if (value.isFinite() && value == kotlin.math.floor(value) && kotlin.math.abs(value) < 1e15) value.toLong().toString() else value.toString()
            // A Float widened to a Double would show digits it does not have (0.1f as 0.10000000149011612)
            is Float -> if (value.isFinite() && value == kotlin.math.floor(value) && kotlin.math.abs(value) < 1e15f) value.toLong().toString() else value.toString()
            else -> value.toString()
        }

        internal fun isWordChar(c: Char): Boolean =
            if (c.code < 0x80) c in 'a'..'z' || c in '0'..'9' || c in 'A'..'Z' else c.isLetterOrDigit()

        internal inline fun forEachWord(folded: String, action: (start: Int, end: Int) -> Unit) {
            var i = 0
            val n = folded.length
            while (i < n) {
                while (i < n && !isWordChar(folded[i])) i++
                if (i >= n) break
                val start = i
                while (i < n && isWordChar(folded[i])) i++
                action(start, i)
            }
        }

        internal fun isSeparator(c: Char): Boolean = c == '-' || c == '.' || c == '‐' || c == '‑' || c == '‒' || c == '–' || c == '—' || c.isWhitespace()

        /** [folded] without its spaces, dashes and dots. */
        internal fun strip(folded: String): String {
            if (folded.none { isSeparator(it) }) return folded
            val sb = StringBuilder(folded.length)
            for (c in folded) if (!isSeparator(c)) sb.append(c)
            return sb.toString()
        }

        /**
         * Whether the value of a cell, folded and stripped ([s], a code by [isCode]), is indexed as a code: at least a
         * digit for two letters (an ISIN, "AB-1234", "DE 0001 102"; not "Dell 27 Monitor", which only its words find).
         */
        internal fun isCodeCell(s: String): Boolean {
            var digits = 0
            for (c in s) if (c in '0'..'9' || (c.code >= 0x80 && c.isDigit())) digits++
            return digits * 2 >= s.length - digits
        }

        /** Whether [s] (folded, stripped) looks like a code: at least 4 letters and digits, one of them a digit. */
        internal fun isCode(s: String): Boolean {
            if (s.length < MIN_CODE) return false
            var digit = false
            for (c in s) {
                if (!isWordChar(c)) return false
                if (c in '0'..'9' || (c.code >= 0x80 && c.isDigit())) digit = true
            }
            return digit
        }
    }

    /** A token of a query: its folded words, and the code it may be. */
    private class Token(val words: List<String>, val code: String?)

    /** A query: its tokens, and the whole of it as a code if it has several tokens and looks like one. */
    private class Query(val tokens: List<Token>, val whole: String?) {
        fun codes(): List<String> = tokens.mapNotNull { it.code } + listOfNotNull(whole)

        companion object {
            fun parse(query: String?): Query? {
                if (query == null) return null
                val folded = TextFolding.fold(query)
                val tokens = ArrayList<Token>()
                var i = 0
                val n = folded.length
                while (i < n) {
                    while (i < n && folded[i].isWhitespace()) i++
                    if (i >= n) break
                    val start = i
                    while (i < n && !folded[i].isWhitespace()) i++
                    val part = folded.substring(start, i)
                    val words = ArrayList<String>()
                    forEachWord(part) { s, e -> words.add(part.substring(s, e)) }
                    val code = strip(part).takeIf { isCode(it) }
                    if (words.isNotEmpty() || code != null) tokens.add(Token(words, code))
                }
                if (tokens.isEmpty()) return null
                val whole = if (tokens.size > 1) strip(folded).takeIf { isCode(it) } else null
                return Query(tokens, whole)
            }
        }
    }

    /** A set of rows as bits, cleared after each use (by unmarking what was marked). */
    internal class Bits(rowCount: Int) {
        private val bits = IntArray((rowCount + 31) ushr 5)

        operator fun get(row: Int): Boolean = (bits[row ushr 5] ushr (row and 31)) and 1 != 0
        fun set(row: Int) { bits[row ushr 5] = bits[row ushr 5] or (1 shl (row and 31)) }
        fun clear(row: Int) { bits[row ushr 5] = bits[row ushr 5] and (1 shl (row and 31)).inv() }

        fun mark(rows: IntArray, from: Int, to: Int) { for (p in from until to) set(rows[p]) }
        fun unmark(rows: IntArray, from: Int, to: Int) { for (p in from until to) bits[rows[p] ushr 5] = 0 }

        /**
         * The rows marked by [mark] of rows[from until to], sorted, the bits cleared: a pass over all the bits when the
         * rows are many, else over the words of bits of those rows, sorted.
         */
        fun drain(rows: IntArray, from: Int, to: Int): IntArray {
            if (to - from >= bits.size) {
                var count = 0
                for (v in bits) count += v.countOneBits()
                val result = IntArray(count)
                var n = 0
                for (w in bits.indices) {
                    var v = bits[w]
                    if (v == 0) continue
                    bits[w] = 0
                    while (v != 0) {
                        result[n++] = (w shl 5) + v.countTrailingZeroBits()
                        v = v and (v - 1)
                    }
                }
                return result
            }
            // The words of bits set, each once (cleared when taken), with their bits: sorted by word
            val taken = LongArray(to - from)
            var t = 0
            var count = 0
            for (p in from until to) {
                val w = rows[p] ushr 5
                val v = bits[w]
                if (v != 0) {
                    taken[t++] = (w.toLong() shl 32) or (v.toLong() and 0xFFFFFFFFL)
                    count += v.countOneBits()
                    bits[w] = 0
                }
            }
            taken.sort(0, t)
            val result = IntArray(count)
            var n = 0
            for (k in 0 until t) {
                val w = (taken[k] ushr 32).toInt()
                var v = taken[k].toInt()
                while (v != 0) {
                    result[n++] = (w shl 5) + v.countTrailingZeroBits()
                    v = v and (v - 1)
                }
            }
            return result
        }
    }

    /**
     * Sorted words, one after the other in [chars] (word i from starts[i] until starts[i + 1]), the rows of word i at
     * postings[offsets[i] until offsets[i + 1]], sorted, and a bit per posting in [titles]: whether the word occurs in
     * the title column of that row.
     */
    internal class Dictionary(
        val chars: CharArray,
        val starts: IntArray,
        val offsets: IntArray,
        val postings: IntArray,
        val titles: IntArray,
    ) {
        val size: Int get() = starts.size - 1

        fun isTitle(p: Int): Boolean = (titles[p ushr 5] ushr (p and 31)) and 1 != 0

        /** The number of postings of the words from [lo] until [hi]: the work of their rows. */
        fun cost(lo: Int, hi: Int): Long = (offsets[hi] - offsets[lo]).toLong()

        fun cost(word: String): Long = exactIndex(word).let { if (it < 0) 0L else cost(it, it + 1) }

        /** The comparison of word [i] with [key], on the first characters of the word only if [prefix]. */
        private fun compare(i: Int, key: String, prefix: Boolean): Int {
            val start = starts[i]
            val length = starts[i + 1] - start
            val n = minOf(length, key.length)
            for (k in 0 until n) {
                val d = chars[start + k].compareTo(key[k])
                if (d != 0) return d
            }
            return if (prefix && length >= key.length) 0 else length - key.length
        }

        fun equalsAt(i: Int, key: String): Boolean = i < size && compare(i, key, false) == 0

        /** The first word not before [key]. */
        fun lowerBound(key: String): Int {
            var lo = 0
            var hi = size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (compare(mid, key, false) < 0) lo = mid + 1 else hi = mid
            }
            return lo
        }

        /** The first word from [from] (the [lowerBound] of [prefix]) that does not start with [prefix]. */
        fun prefixEnd(prefix: String, from: Int): Int {
            var lo = from
            var hi = size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (compare(mid, prefix, true) <= 0) lo = mid + 1 else hi = mid
            }
            return lo
        }

        fun exactIndex(key: String): Int {
            val i = lowerBound(key)
            return if (equalsAt(i, key)) i else -1
        }

        /** The rows of the words from [lo] until [hi], among [candidates] if not null; sorted. */
        fun rows(lo: Int, hi: Int, candidates: IntArray?, bits: Bits): IntArray {
            if (lo >= hi) return IntArray(0)
            val from = offsets[lo]
            val to = offsets[hi]
            if (candidates != null) {
                bits.mark(postings, from, to)
                var count = 0
                for (r in candidates) if (bits[r]) count++
                val result = IntArray(count)
                var n = 0
                for (r in candidates) if (bits[r]) result[n++] = r
                bits.unmark(postings, from, to)
                return result
            }
            if (hi - lo == 1) return postings.copyOfRange(from, to)
            bits.mark(postings, from, to)
            return bits.drain(postings, from, to)
        }

        fun write(out: ByteWriter) {
            out.varint(size.toLong())
            var previous = 0
            var previousLength = 0
            for (i in 0 until size) {
                val start = starts[i]
                val length = starts[i + 1] - start
                var shared = 0
                val max = minOf(length, previousLength)
                while (shared < max && chars[start + shared] == chars[previous + shared]) shared++
                out.varint(shared.toLong())
                out.varint((length - shared).toLong())
                for (k in shared until length) out.varint(chars[start + k].code.toLong())
                previous = start
                previousLength = length
            }
            for (i in 0 until size) {
                val from = offsets[i]
                val to = offsets[i + 1]
                out.varint((to - from).toLong())
                var last = -1
                for (p in from until to) {
                    val row = postings[p]
                    out.varint(((row - last - 1).toLong() shl 1) or (if (isTitle(p)) 1L else 0L))
                    last = row
                }
            }
        }

        companion object {
            fun read(input: ByteReader, rowCount: Int): Dictionary {
                // Bounded by the bytes left (two at least per word, one per row), so that corrupted counts fail
                // as such rather than by allocating gigabytes
                val size = input.count(input.remaining / 2)
                val starts = IntArray(size + 1)
                var chars = CharArray(maxOf(16, minOf(size.toLong() * 6, input.remaining.toLong()).toInt()))
                var length = 0
                var previous = 0
                for (i in 0 until size) {
                    val shared = input.count(Int.MAX_VALUE)
                    val suffix = input.count(input.remaining)
                    require(shared <= length - previous) { "Corrupted text index" }
                    if (length + shared + suffix > chars.size) chars = chars.copyOf(maxOf(chars.size * 2, length + shared + suffix))
                    chars.copyInto(chars, length, previous, previous + shared)
                    for (k in 0 until suffix) chars[length + shared + k] = input.varint().toInt().toChar()
                    starts[i] = length
                    previous = length
                    length += shared + suffix
                    starts[i + 1] = length
                }
                val offsets = IntArray(size + 1)
                var postings = IntArray(maxOf(16, minOf(size.toLong() * 2, input.remaining.toLong()).toInt()))
                var titles = IntArray(postings.size / 32 + 1)
                var n = 0
                for (i in 0 until size) {
                    val count = input.count(input.remaining)
                    if (n + count > postings.size) {
                        postings = postings.copyOf(maxOf(postings.size * 2, n + count))
                        titles = titles.copyOf(postings.size / 32 + 1)
                    }
                    var last = -1
                    for (k in 0 until count) {
                        val v = input.varint()
                        val row = last + 1 + (v ushr 1).toInt()
                        require(row in 0 until rowCount) { "Corrupted text index" }
                        postings[n] = row
                        if (v and 1L != 0L) titles[n ushr 5] = titles[n ushr 5] or (1 shl (n and 31))
                        n++
                        last = row
                    }
                    offsets[i + 1] = n
                }
                return Dictionary(chars.copyOf(length), starts, offsets, postings.copyOf(n), titles.copyOf((n + 31) ushr 5))
            }
        }
    }

    /**
     * The (word, row) pairs of a [Builder], without boxing but for the map of the distinct words; then the [Dictionary]
     * made from them in steps ([prepare]): the words sorted (a merge sort that can stop anywhere), laid out one after
     * the other, the pairs counted per word and put in place.
     */
    private class Accumulator {
        private var ids = HashMap<String, Int>()
        private var list = ArrayList<String>()
        private var totalChars = 0
        private var lastRow = IntArray(256)
        private var lastPair = IntArray(256)
        private var pairWords = IntArray(1024)
        private var pairRows = IntArray(1024)
        private var pairs = 0

        // The preparation of the dictionary: its phase (ADDING until the first call of prepare), where it is in it
        private var phase = ADDING
        private var cursor = 0
        private var sort: MergeSort? = null
        private var rank = IntArray(0)
        private var chars = CharArray(0)
        private var starts = IntArray(0)
        private var offsets = IntArray(0)
        private var fill = IntArray(0)
        private var postings = IntArray(0)
        private var titles = IntArray(0)
        private var dictionary: Dictionary? = null

        val isPrepared: Boolean get() = phase == DONE

        fun add(word: String, row: Int, title: Boolean) {
            if (phase != ADDING) restart()
            var id = ids[word]
            if (id == null) {
                id = list.size
                ids[word] = id
                list.add(word)
                totalChars += word.length
                if (id == lastRow.size) { lastRow = lastRow.copyOf(id * 2); lastPair = lastPair.copyOf(id * 2) }
                lastRow[id] = -1
            }
            if (lastRow[id] == row) {
                // Once per row, in the title if one of its occurrences is
                if (title) pairRows[lastPair[id]] = pairRows[lastPair[id]] or 1
                return
            }
            if (pairs == pairWords.size) { pairWords = pairWords.copyOf(pairs * 2); pairRows = pairRows.copyOf(pairs * 2) }
            pairWords[pairs] = id
            pairRows[pairs] = (row shl 1) or (if (title) 1 else 0)
            lastRow[id] = row
            lastPair[id] = pairs
            pairs++
        }

        /** Rows added after a preparation began: it starts again. */
        private fun restart() {
            phase = ADDING
            sort = null
            dictionary = null
        }

        /** Does about [work] units of the preparation (comparisons, words, pairs); returns those left. */
        fun prepare(work: Int): Int {
            var left = work
            val n = list.size
            while (left > 0 && phase != DONE) {
                when (phase) {
                    ADDING -> {
                        val words = list
                        sort = MergeSort(n) { a, b -> words[a].compareTo(words[b]) }
                        phase = SORTING
                    }
                    SORTING -> {
                        left = sort!!.step(left)
                        if (sort!!.isDone) {
                            rank = IntArray(n)
                            chars = CharArray(totalChars)
                            starts = IntArray(n + 1)
                            cursor = 0
                            phase = LAYING_OUT
                        }
                    }
                    LAYING_OUT -> {
                        val sorted = sort!!.sorted
                        val to = minOf(n, cursor + left)
                        for (i in cursor until to) {
                            val w = list[sorted[i]]
                            rank[sorted[i]] = i
                            val c = starts[i]
                            for (k in w.indices) chars[c + k] = w[k]
                            starts[i + 1] = c + w.length
                        }
                        left -= to - cursor
                        cursor = to
                        if (cursor >= n) {
                            offsets = IntArray(n + 1)
                            cursor = 0
                            phase = COUNTING
                        }
                    }
                    COUNTING -> {
                        val to = minOf(pairs, cursor + left)
                        for (p in cursor until to) offsets[rank[pairWords[p]] + 1]++
                        left -= to - cursor
                        cursor = to
                        if (cursor >= pairs) {
                            for (i in 0 until n) offsets[i + 1] += offsets[i]
                            fill = offsets.copyOf(n)
                            postings = IntArray(pairs)
                            titles = IntArray((pairs + 31) ushr 5)
                            cursor = 0
                            phase = PLACING
                        }
                    }
                    PLACING -> {
                        // In the order of the pairs: the rows of each word stay sorted
                        val to = minOf(pairs, cursor + left)
                        for (p in cursor until to) {
                            val at = fill[rank[pairWords[p]]]++
                            postings[at] = pairRows[p] ushr 1
                            if (pairRows[p] and 1 != 0) titles[at ushr 5] = titles[at ushr 5] or (1 shl (at and 31))
                        }
                        left -= to - cursor
                        cursor = to
                        if (cursor >= pairs) {
                            dictionary = Dictionary(chars, starts, offsets, postings, titles)
                            fill = IntArray(0)
                            phase = DONE
                        }
                    }
                }
            }
            return left
        }

        fun build(): Dictionary {
            while (phase != DONE) prepare(Int.MAX_VALUE)
            return dictionary!!
        }

        companion object {
            const val ADDING = 0
            const val SORTING = 1
            const val LAYING_OUT = 2
            const val COUNTING = 3
            const val PLACING = 4
            const val DONE = 5
        }
    }

    /**
     * A bottom-up merge sort of the numbers `0 until n` by [compare], that does a given number of comparisons at a time
     * ([step]) and goes on from there at the next call.
     */
    private class MergeSort(private val n: Int, private val compare: (Int, Int) -> Int) {
        private var a = IntArray(n) { it }
        private var b = IntArray(n)
        private var width = 1
        private var lo = 0
        private var merging = false
        private var i = 0
        private var iEnd = 0
        private var j = 0
        private var jEnd = 0
        private var k = 0

        val isDone: Boolean get() = width >= n

        /** The numbers sorted, once [isDone]. */
        val sorted: IntArray get() = a

        /** Does about [work] comparisons (or moves); returns those left. */
        fun step(work: Int): Int {
            var left = work
            while (left > 0 && width < n) {
                if (!merging) {
                    if (lo >= n) {
                        val t = a; a = b; b = t
                        width = if (width > n / 2) n else width * 2
                        lo = 0
                        continue
                    }
                    i = lo
                    iEnd = minOf(lo + width, n)
                    j = iEnd
                    jEnd = minOf(iEnd + width, n)
                    k = lo
                    merging = true
                }
                while (left > 0 && i < iEnd && j < jEnd) {
                    if (compare(a[j], a[i]) < 0) b[k++] = a[j++] else b[k++] = a[i++]
                    left--
                }
                if (i >= iEnd || j >= jEnd) {
                    left -= (iEnd - i + jEnd - j) / 16
                    while (i < iEnd) b[k++] = a[i++]
                    while (j < jEnd) b[k++] = a[j++]
                    merging = false
                    lo = jEnd
                }
            }
            return left
        }
    }

    /** Writes an index as bytes. */
    internal class ByteWriter {
        private var bytes = ByteArray(1024)
        private var size = 0

        fun byte(b: Int) {
            if (size == bytes.size) bytes = bytes.copyOf(size * 2)
            bytes[size++] = b.toByte()
        }

        fun int32(v: Int) { for (k in 0 until 4) byte((v ushr (8 * k)) and 0xFF) }

        fun varint(value: Long) {
            var v = value
            while (v and 0x7FL.inv() != 0L) {
                byte(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
            byte(v.toInt())
        }

        fun string(s: String) {
            val b = s.encodeToByteArray()
            varint(b.size.toLong())
            for (x in b) byte(x.toInt())
        }

        fun toByteArray(): ByteArray = bytes.copyOf(size)
    }

    /** Reads the bytes that a [ByteWriter] wrote; fails if they end too early. */
    internal class ByteReader(private val bytes: ByteArray) {
        private var position = 0

        fun byte(): Int {
            require(position < bytes.size) { "Truncated text index" }
            return bytes[position++].toInt() and 0xFF
        }

        fun int32(): Int {
            var v = 0
            for (k in 0 until 4) v = v or (byte() shl (8 * k))
            return v
        }

        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = byte()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                require(shift < 64) { "Corrupted text index" }
            }
        }

        /** The bytes not read yet. */
        val remaining: Int get() = bytes.size - position

        /** A varint that counts something: from 0 to [max] (the bytes left for what it counts, say). */
        fun count(max: Int): Int {
            val v = varint()
            require(v in 0..max.toLong()) { "Corrupted text index" }
            return v.toInt()
        }

        fun string(): String {
            val n = count(Int.MAX_VALUE)
            require(n <= remaining) { "Truncated text index" }
            val s = bytes.decodeToString(position, position + n)
            position += n
            return s
        }
    }
}
