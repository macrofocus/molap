/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.search

import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The search of [TextIndex]: folding of case and accents ([TextFolding]), each word of the query starting a word of the
 * row, codes with and without separators, highlights, ranking, the index built in steps, written and read again, and
 * against a scan of the texts over random rows.
 */
class TextIndexTest {
    private val names = listOf(
        "Dell UltraSharp 27 Monitor",            // 0
        "Crème brûlée à l'ancienne",              // 1
        "Œuvres complètes de Müller",             // 2
        "Straße und Ærø",                         // 3
        "Apple iPhone 15 Pro",                    // 4
        "dell latitude 5440",                     // 5
        null,                                     // 6
        "Ελληνικά ΆΡΤΟΣ",                         // 7
        "Phở bò Hà Nội",                          // 8
        "LG 27\" UltraGear",                      // 9
    )
    private val codes = listOf(
        "US0378331005", "978-3-16-148410-0", "DE 0001 102", "4006381333931", "AAPL", "0002-1433", null, "12.345.678", "ab", "X1",
    )
    private val brands = listOf("Dell", "Nestlé", "Gallimard", "", "Apple", "Dell", "None", "Άρτος", "Phở", "LG")

    private fun index(): TextIndex = TextIndex.build(names.size, listOf("name", "code", "brand")) { row, column ->
        when (column) { 0 -> names[row]; 1 -> codes[row]; else -> brands[row] }
    }

    private fun rows(index: TextIndex, query: String) = index.matches(query)?.toList()

    @Test
    fun folding() {
        assertEquals("creme brulee a l'ancienne", TextFolding.fold("Crème brûlée à l'ancienne"))
        assertEquals("ouvre", TextFolding.fold("ŒUVRE"))
        assertEquals("strase und aro", TextFolding.fold("Straße und Ærø"))
        assertEquals("łodz".length, TextFolding.fold("Łódź").length)
        assertEquals("lodz", TextFolding.fold("Łódź"))
        assertEquals("pho bo ha noi", TextFolding.fold("Phở bò Hà Nội"))
        assertEquals("αρτοσ", TextFolding.fold("ΆΡΤΟΣ"))
        assertEquals("ёлка".replace('ё', 'е'), TextFolding.fold("Ёлка"))
        assertEquals("fsh", TextFolding.fold("ﬁsh"))
        assertEquals("istanbul", TextFolding.fold("İstanbul"))
        assertEquals("× ÷ 1/2", TextFolding.fold("× ÷ 1/2"))
        // A letter stays a letter, anything else stays as it is, one character for one
        for (c in 0xC0 until 0x2000) {
            val ch = c.toChar()
            val f = TextFolding.fold(ch)
            assertEquals(ch.isLetterOrDigit(), f.isLetterOrDigit(), "U+${c.toString(16)}")
            if (!ch.isLetter()) assertEquals(ch, f, "U+${c.toString(16)}")
        }
        val text = "Ça coûte 27 €"
        assertEquals(text.length, TextFolding.fold(text).length)
    }

    @Test
    fun prefixAnd() {
        val index = index()
        assertNull(index.matches(null))
        assertNull(index.matches(""))
        assertNull(index.matches("  -- "))
        assertEquals(listOf(0, 5), rows(index, "dell"))
        assertEquals(listOf(0, 5), rows(index, "DEL"))
        assertEquals(listOf(0), rows(index, "dell 27"))
        assertEquals(listOf(0, 9), rows(index, "27"))
        assertEquals(listOf(0, 9), rows(index, "ultra"))
        assertEquals(listOf(0), rows(index, "ultra dell"))
        assertEquals(listOf<Int>(), rows(index, "dell iphone"))
        assertEquals(listOf(1), rows(index, "creme brulee"))
        assertEquals(listOf(1), rows(index, "Crème Brû"))
        assertEquals(listOf(2), rows(index, "muller"))
        assertEquals(listOf(2), rows(index, "müll"))
        assertEquals(listOf(3), rows(index, "strasse".substring(0, 4)))
        assertEquals(listOf(7), rows(index, "αρτ"))
        assertEquals(listOf(7), rows(index, "ΑΡΤΟΣ"))
        assertEquals(listOf(8), rows(index, "pho noi"))
        // Word beginnings only, not inside words
        assertEquals(listOf<Int>(), rows(index, "sharp"))
        assertEquals(listOf<Int>(), rows(index, "zzz"))
        // Several columns: the brand and the name
        assertEquals(listOf(1), rows(index, "nestle creme"))
        // Punctuation of the query splits it into words
        assertEquals(listOf(1), rows(index, "l'anc"))
        assertEquals(listOf(4), rows(index, "iphone,pro"))
        assertEquals(TextIndex.words("Crème-brûlée l'ancienne"), listOf("creme", "brulee", "l", "ancienne"))
    }

    @Test
    fun codes() {
        val index = index()
        assertEquals(listOf(0), rows(index, "US0378331005"))
        assertEquals(listOf(0), rows(index, "us0378"))
        // With separators in the cell, none in the query
        assertEquals(listOf(1), rows(index, "9783161484100"))
        // With separators in the query, none in the cell
        assertEquals(listOf(3), rows(index, "400-638-133-3931"))
        assertEquals(listOf(3), rows(index, "4006.3813"))
        // The whole query as a code, its tokens separated by spaces
        assertEquals(listOf(2), rows(index, "DE0001102"))
        assertEquals(listOf(2), rows(index, "de 0001 102"))
        assertEquals(listOf(0), rows(index, "US 0378 331005"))
        assertEquals(listOf(5), rows(index, "00021433"))
        assertEquals(listOf(7), rows(index, "12345678"))
        // Codes are matched whole: a part of the code with separators matches nothing
        assertEquals(listOf<Int>(), rows(index, "978316"))
        // Texts with a digit are not codes: their words only
        val texts = TextIndex.build(2, listOf("name")) { r, _ -> listOf("Dell 27 Monitor", "AB-12 CD") [r] }
        assertEquals(listOf<Int>(), rows(texts, "dell27monitor"))
        assertEquals(listOf(1), rows(texts, "ab12cd"))
        // Words: AAPL is a word, not a code (no digit)
        assertEquals(listOf(4), rows(index, "aap"))
    }

    @Test
    fun highlights() {
        assertEquals(listOf(0..3, 16..17), TextIndex.highlights("Dell UltraSharp 27 Monitor", "dell 27"))
        assertEquals(listOf(5..9), TextIndex.highlights("Dell UltraSharp 27 Monitor", "ultra"))
        assertEquals(listOf(0..4, 6..8), TextIndex.highlights("Crème brûlée", "creme bru"))
        // The longest word of the query that starts the word
        assertEquals(listOf(0..4), TextIndex.highlights("Ultrasonic", "ul ultra"))
        assertEquals(listOf(1..17), TextIndex.highlights(" 978-3-16-148410-0 ", "9783161484100"))
        assertEquals(listOf(0..12), TextIndex.highlights("4006381333931", "400-638-133-3931"))
        assertEquals(listOf<IntRange>(), TextIndex.highlights("Dell", ""))
        assertEquals(listOf<IntRange>(), TextIndex.highlights("Dell", "apple"))
        // Œ folded to one letter, o: "oe" does not start "ouvres"
        assertEquals(listOf(7..9), TextIndex.highlights("Œuvres complètes", "oe com"))
    }

    @Test
    fun ranked() {
        val rows = 6
        val titles = listOf("Monitor stand", "Dell monitor", "Cable", "Monitors", "Dell", "Desk")
        val descriptions = listOf("for a Dell", "27 inch", "for a monitor", "Dell, several", "a monitor", "for a monitor by Dell")
        val ids = listOf("A-1001", "A-1002", "A-1003", "A-1004", "A-1005", "A-1006")
        val index = TextIndex.build(rows, listOf("title", "description", "id")) { r, c -> listOf(titles, descriptions, ids)[c][r] }
        assertEquals(listOf(0, 1, 2, 3, 4, 5), index.matches("monitor")!!.toList())
        // The word itself in the title (0, 1), then a word starting with it there (3), then the others
        assertEquals(listOf(0, 1, 3, 2, 4, 5), index.matchesRanked("monitor")!!.toList())
        assertEquals(listOf(1, 0, 4, 3, 5), index.matchesRanked("dell monitor")!!.toList())
        assertEquals(listOf(1, 0), index.matchesRanked("dell monitor", 2)!!.toList())
        // The code asked first
        assertEquals(listOf(3), index.matchesRanked("A1004")!!.toList())
        // Also when the cell has no separator (a word only), above the words starting with it and the title
        val skus = TextIndex.build(4, listOf("title", "sku")) { r, c -> listOf(listOf("SKU12345 kit", "Cable", "Adapter", "Cable"), listOf("SKU123456", "SKU12345", "SKU1234567", "sku-12345"))[c][r] }
        assertEquals(listOf(0, 1, 2, 3), skus.matches("sku12345")!!.toList())
        assertEquals(listOf(0, 1, 3, 2), skus.matchesRanked("sku12345")!!.toList())
        assertNull(index.matchesRanked(" "))
        assertEquals(listOf<Int>(), index.matchesRanked("zebra")!!.toList())
    }

    @Test
    fun builtInSteps() {
        val whole = index()
        val builder = TextIndex.Builder(names.size, listOf("name", "code", "brand")) { row, column ->
            when (column) { 0 -> names[row]; 1 -> codes[row]; else -> brands[row] }
        }
        builder.add(0, 3).add(3, 4).add(4, 4).add(4, 7)
        // A preparation begun, then rows added: it starts again
        builder.prepare(5)
        builder.add(7, 10)
        assertTrue(builder.isComplete)
        var steps = 0
        while (!builder.prepare(3)) steps++
        assertTrue(steps > 10, "$steps steps")
        val stepped = builder.build()
        for (q in listOf("dell", "27", "creme", "9783161484100", "de 0001 102", "u", "a", "ab", "x1")) {
            assertEquals(rows(whole, q), rows(stepped, q), q)
        }
        assertContentEquals(whole.write(), stepped.write())
        assertFailsWith<IllegalArgumentException> { TextIndex.Builder(3, listOf("x")) { _, _ -> "a" }.add(1, 2).add(0, 1) }
        // Rows not added match nothing
        val partial = TextIndex.Builder(names.size, listOf("name")) { row, _ -> names[row] }.add(0, 2).build()
        assertEquals(listOf(0), rows(partial, "dell"))
    }

    @Test
    fun ofDataFrame() {
        val frame = columnStoreOf(
            "name" to dataColumnOf(String::class, listOf("Dell 27", "Apple", null)),
            "price" to dataColumnOf(Double::class, listOf(199.0, 1299.5, 3.0)),
        )
        val index = TextIndex.of(frame, listOf("name", "price"))
        assertEquals(listOf("name", "price"), index.columns)
        assertEquals(listOf(0), rows(index, "199"))
        assertEquals(listOf(1), rows(index, "1299"))
        assertEquals(listOf(2), rows(index, "3"))
        // Floats as they are written, not widened to a double (0.1f is not 0.10000000149011612)
        val floats = TextIndex.build(3, listOf("f")) { r, _ -> listOf(0.1f, 2.0f, 2.5f)[r] }
        assertEquals(listOf(0), rows(floats, "0.1"))
        assertEquals(listOf<Int>(), rows(floats, "10000000149"))
        assertEquals(listOf(1, 2), rows(floats, "2"))
        assertEquals(listOf(2), rows(floats, "2.5"))
    }

    @Test
    fun writtenAndRead() {
        val index = index()
        val bytes = index.write()
        assertEquals('M'.code.toByte(), bytes[0])
        val read = TextIndex.read(bytes)
        assertEquals(index.rowCount, read.rowCount)
        assertEquals(index.columns, read.columns)
        assertEquals(index.wordCount, read.wordCount)
        assertEquals(index.postingCount, read.postingCount)
        for (q in listOf("dell", "27", "creme bru", "9783161484100", "de 0001 102", "u", "a", "αρτ", "pho", "zz")) {
            assertEquals(rows(index, q), rows(read, q), q)
            assertEquals(index.matchesRanked(q)?.toList(), read.matchesRanked(q)?.toList(), q)
        }
        assertContentEquals(bytes, read.write())
        assertFailsWith<IllegalArgumentException> { TextIndex.read(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)) }
        val otherVersion = bytes.copyOf().also { it[4] = 99 }
        assertFailsWith<IllegalArgumentException> { TextIndex.read(otherVersion) }
        assertFailsWith<IllegalArgumentException> { TextIndex.read(bytes.copyOf(bytes.size / 2)) }
        // Counts beyond the bytes (a corrupted header): refused, not allocated
        val header = bytes.copyOf(8)
        fun varint(v: Long): List<Byte> { var x = v; val out = ArrayList<Byte>(); while (x and 0x7FL.inv() != 0L) { out.add(((x and 0x7F) or 0x80).toByte()); x = x ushr 7 }; out.add(x.toByte()); return out }
        for (corrupted in listOf(
            header + varint(10).toByteArray() + varint(1L shl 40).toByteArray(),
            header + varint(10).toByteArray() + varint(0).toByteArray() + varint(Int.MAX_VALUE.toLong()).toByteArray() + ByteArray(16),
            header + varint(10).toByteArray() + varint(1).toByteArray() + varint(1_000_000).toByteArray() + ByteArray(16),
            header + varint(-1L).toByteArray(),
        )) assertFailsWith<IllegalArgumentException> { TextIndex.read(corrupted) }
        val empty = TextIndex.build(0, listOf()) { _, _ -> null }
        assertEquals(listOf<Int>(), rows(TextIndex.read(empty.write()), "x"))
    }

    /** Against a scan of the words of each row, over random texts of few letters (many shared beginnings). */
    @Test
    fun sameAsScan() {
        val random = Random(7)
        val alphabet = "abcdeé"
        fun word() = CharArray(random.nextInt(1, 5)) { alphabet[random.nextInt(alphabet.length)] }.concatToString()
        val rowCount = 3000
        val texts = List(rowCount) { List(2) { if (random.nextInt(10) == 0) null else List(random.nextInt(0, 4)) { word() }.joinToString(" ") } }
        val index = TextIndex.Builder(rowCount, listOf("a", "b")) { r, c -> texts[r][c] }.apply {
            var r = 0
            while (r < rowCount) { val to = minOf(rowCount, r + random.nextInt(1, 500)); add(r, to); r = to }
            while (!prepare(random.nextInt(1, 2000))) { }
        }.build()
        val read = TextIndex.read(index.write())
        repeat(300) {
            val query = List(random.nextInt(1, 4)) { word().take(random.nextInt(1, 3)) }.joinToString(" ")
            val asked = TextIndex.words(query)
            val expected = (0 until rowCount).filter { r ->
                val words = texts[r].filterNotNull().flatMap { TextIndex.words(it) }
                asked.all { a -> words.any { it.startsWith(a) } }
            }
            assertEquals(expected, index.matches(query)!!.toList(), query)
            assertEquals(expected, read.matches(query)!!.toList(), query)
            assertEquals(expected.toSet(), index.matchesRanked(query)!!.toSet(), query)
        }
    }
}
