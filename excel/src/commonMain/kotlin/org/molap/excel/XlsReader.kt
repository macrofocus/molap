/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.molap.io.LittleEndian

/**
 * The streams of a compound file (Microsoft's Compound File Binary format, OLE2), the container of the workbooks of
 * Excel 97-2004: sectors chained by a file allocation table, the small streams in a mini stream of their own.
 *
 * @author Luc Girardin
 */
internal class CompoundFile(private val bytes: ByteArray) {
    private class Entry(val name: String, val type: Int, val start: Int, val size: Long)

    private val sectorSize = 1 shl short(0x1E)
    private val miniSectorSize = 1 shl short(0x20)
    private val miniStreamCutoff = int(0x38)
    private val fat: IntArray
    private val miniFat: IntArray
    private val entries: List<Entry>
    private val miniStream: ByteArray

    init {
        require(isCompoundFile(bytes) && sectorSize in 128..65536 && miniSectorSize in 16..sectorSize) { "Not a compound file" }
        // The sectors of the allocation table: 109 listed in the header, the others in a chain of sectors of their own
        val fatSectors = ArrayList<Int>()
        for (i in 0 until 109) {
            val id = int(0x4C + 4 * i)
            if (id >= 0) fatSectors.add(id)
        }
        var difat = int(0x44)
        var difatCount = int(0x48)
        val perSector = sectorSize / 4
        while (difat >= 0 && difatCount-- > 0 && offset(difat) + sectorSize <= bytes.size) {
            val at = offset(difat)
            for (i in 0 until perSector - 1) {
                val id = int(at + 4 * i)
                if (id >= 0) fatSectors.add(id)
            }
            difat = int(at + sectorSize - 4)
        }
        fat = IntArray(fatSectors.size * perSector) { FREE }
        for ((k, sector) in fatSectors.withIndex()) {
            val at = offset(sector)
            for (i in 0 until perSector) {
                if (at + 4 * i + 4 <= bytes.size) fat[k * perSector + i] = int(at + 4 * i)
            }
        }
        val directory = read(int(0x30), Long.MAX_VALUE)
        entries = (0 until directory.size / 128).map { i ->
            val at = i * 128
            val nameLength = LittleEndian.short(directory, at + 0x40)
            val chars = CharArray(maxOf(0, minOf(32, nameLength / 2 - 1))) { LittleEndian.short(directory, at + 2 * it).toChar() }
            // The high half of the size is only used by files of 4096-byte sectors
            val size = LittleEndian.uint(directory, at + 0x78) or (if (sectorSize == 512) 0L else LittleEndian.uint(directory, at + 0x7C) shl 32)
            Entry(chars.concatToString(), directory[at + 0x42].toInt(), LittleEndian.int(directory, at + 0x74), size)
        }
        val miniFatBytes = read(int(0x3C), Long.MAX_VALUE)
        miniFat = IntArray(miniFatBytes.size / 4) { LittleEndian.int(miniFatBytes, 4 * it) }
        val root = entries.firstOrNull { it.type == ROOT }
        miniStream = if (root == null) ByteArray(0) else read(root.start, root.size)
    }

    /** Whether there is a stream of that name (ignoring case, as the format does). */
    fun hasStream(name: String): Boolean = entries.any { it.type == STREAM && it.name.equals(name, ignoreCase = true) }

    /** The content of the stream of that name, null if there is none. */
    fun stream(name: String): ByteArray? {
        val entry = entries.firstOrNull { it.type == STREAM && it.name.equals(name, ignoreCase = true) } ?: return null
        return if (entry.size < miniStreamCutoff) readMini(entry.start, entry.size.toInt()) else read(entry.start, entry.size)
    }

    private fun offset(sector: Int): Int = (sector + 1) * sectorSize

    /** The chain of sectors from [start], at most [size] bytes of it (a truncated last sector is read as far as it goes). */
    private fun read(start: Int, size: Long): ByteArray {
        val out = ArrayList<ByteArray>()
        var total = 0L
        var sector = start
        var steps = 0
        while (sector >= 0 && sector < fat.size && total < size && steps++ <= fat.size) {
            val at = offset(sector)
            if (at >= bytes.size) break
            val length = minOf(sectorSize.toLong(), size - total, (bytes.size - at).toLong()).toInt()
            out.add(bytes.copyOfRange(at, at + length))
            total += length
            sector = fat[sector]
        }
        val result = ByteArray(total.toInt())
        var at = 0
        for (part in out) {
            part.copyInto(result, at)
            at += part.size
        }
        return result
    }

    private fun readMini(start: Int, size: Int): ByteArray {
        val result = ByteArray(size)
        var total = 0
        var sector = start
        var steps = 0
        while (sector >= 0 && sector < miniFat.size && total < size && steps++ <= miniFat.size) {
            val at = sector * miniSectorSize
            if (at >= miniStream.size) break
            val length = minOf(miniSectorSize, size - total, miniStream.size - at)
            miniStream.copyInto(result, total, at, at + length)
            total += length
            sector = miniFat[sector]
        }
        return if (total == size) result else result.copyOf(total)
    }

    private fun short(at: Int): Int = LittleEndian.short(bytes, at)

    private fun int(at: Int): Int = LittleEndian.int(bytes, at)

    companion object {
        private const val FREE = -1
        private const val STREAM = 2
        private const val ROOT = 5

        private val SIGNATURE = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())

        fun isCompoundFile(bytes: ByteArray): Boolean = bytes.size >= 512 && SIGNATURE.indices.all { bytes[it] == SIGNATURE[it] }
    }
}

/**
 * Reads the workbooks of Excel 97-2004 (.xls): the BIFF8 records of the Workbook stream of a [CompoundFile], those of the
 * workbook (its worksheets, shared strings, number formats, cell styles and date system), then those of the cells of
 * each worksheet (numbers, text, booleans, errors, the cached results of formulas), the records of the charts in a
 * worksheet skipped. The workbooks of Excel 5.0/95 (BIFF5) and those protected by a password are not read.
 *
 * @author Luc Girardin
 */
internal object XlsReader {
    private const val BOF = 0x0809
    private const val EOF = 0x000A
    private const val CONTINUE = 0x003C
    private const val BOUNDSHEET = 0x0085
    private const val SST = 0x00FC
    private const val FORMAT = 0x041E
    private const val XF = 0x00E0
    private const val DATEMODE = 0x0022
    private const val FILEPASS = 0x002F
    private const val ROW = 0x0208
    private const val NUMBER = 0x0203
    private const val RK = 0x027E
    private const val MULRK = 0x00BD
    private const val LABELSST = 0x00FD
    private const val LABEL = 0x0204
    private const val RSTRING = 0x00D6
    private const val BLANK = 0x0201
    private const val MULBLANK = 0x00BE
    private const val BOOLERR = 0x0205
    private const val FORMULA = 0x0006
    private const val STRING = 0x0207
    private const val WINDOW2 = 0x023E

    fun read(bytes: ByteArray): ExcelWorkbook {
        val file = CompoundFile(bytes)
        if (file.hasStream("EncryptedPackage")) throw IllegalArgumentException("The workbook is protected by a password")
        val stream = file.stream("Workbook")
            ?: if (file.hasStream("Book")) {
                throw IllegalArgumentException("Workbooks of Excel 5.0/95 are not supported: save it in a later format")
            } else {
                throw IllegalArgumentException("Not an Excel workbook")
            }
        return Biff(stream).workbook()
    }

    private class BoundSheet(val position: Int, val hidden: Boolean, val name: String)

    private class Biff(private val stream: ByteArray) {
        private var strings: Array<String> = emptyArray()
        private val formatCodes = HashMap<Int, String>()
        private val styleFormats = ArrayList<Int>()
        private val formats = HashMap<Int, ExcelNumberFormat>()

        private fun u8(at: Int): Int = stream[at].toInt() and 0xff

        private fun u16(at: Int): Int = LittleEndian.short(stream, at)

        private fun i32(at: Int): Int = LittleEndian.int(stream, at)

        private fun f64(at: Int): Double = Double.fromBits(LittleEndian.long(stream, at))

        fun workbook(): ExcelWorkbook {
            val boundSheets = ArrayList<BoundSheet>()
            var date1904 = false
            var at = 0
            require(stream.size >= 4 && u16(0) == BOF) { "Not an Excel workbook" }
            while (at + 4 <= stream.size) {
                val type = u16(at)
                val length = u16(at + 2)
                val data = at + 4
                if (data + length > stream.size) break
                when (type) {
                    BOUNDSHEET -> {
                        val state = u8(data + 4)
                        val (name, _) = string(data + 7, u8(data + 6))
                        boundSheets.add(BoundSheet(i32(data), state != 0, name))
                    }
                    SST -> strings = sharedStrings(segments(at))
                    FORMAT -> formatCodes[u16(data)] = string(data + 4, u16(data + 2)).first
                    XF -> styleFormats.add(u16(data + 2))
                    DATEMODE -> date1904 = u16(data) == 1
                    FILEPASS -> throw IllegalArgumentException("The workbook is protected by a password")
                    EOF -> break
                }
                at = data + length
            }
            val sheets = boundSheets.map { XlsSheet(it.name, it.hidden, it.position) }
            return ExcelWorkbook(sheets, date1904)
        }

        /**
         * The string of [count] characters whose option byte is at [options] (the characters following it), as UTF-16 or
         * compressed to one byte each; with where it ends.
         */
        private fun string(options: Int, count: Int): Pair<String, Int> {
            val wide = u8(options) and 1 != 0
            val from = options + 1
            val end = minOf(stream.size, from + count * (if (wide) 2 else 1))
            val chars = if (wide) {
                CharArray((end - from) / 2) { LittleEndian.short(stream, from + 2 * it).toChar() }
            } else {
                CharArray(end - from) { (stream[from + it].toInt() and 0xff).toChar() }
            }
            return chars.concatToString() to end
        }

        /** The data of the record at [at] and of the CONTINUE records following it, as [from, to) ranges of the stream. */
        private fun segments(at: Int): List<IntRange> {
            val segments = ArrayList<IntRange>()
            var record = at
            do {
                val length = u16(record + 2)
                val data = record + 4
                segments.add(data until minOf(stream.size, data + length))
                record = data + length
            } while (record + 4 <= stream.size && u16(record) == CONTINUE)
            return segments
        }

        /** Reads across the segments of a record continued: a string continued starts again with its option byte. */
        private inner class Segments(private val segments: List<IntRange>) {
            private var segment = 0
            private var at = segments.firstOrNull()?.first ?: 0

            private fun available(): Int = if (segment < segments.size) segments[segment].last + 1 - at else 0

            /** Moves to the next segment if this one is read. */
            private fun advance(): Boolean {
                while (segment < segments.size && available() <= 0) {
                    segment++
                    if (segment < segments.size) at = segments[segment].first
                }
                return segment < segments.size
            }

            fun u8(): Int {
                if (!advance()) return 0
                return stream[at++].toInt() and 0xff
            }

            fun u16(): Int = u8() or (u8() shl 8)

            fun i32(): Int = u16() or (u16() shl 16)

            fun skip(count: Int) {
                var remaining = count
                while (remaining > 0 && advance()) {
                    val n = minOf(remaining, available())
                    at += n
                    remaining -= n
                }
            }

            /** [count] characters, as UTF-16 if [wide], a continuation of the record giving their form again. */
            fun chars(count: Int, wide: Boolean): String {
                val out = StringBuilder(count)
                var high = wide
                var remaining = count
                while (remaining > 0) {
                    if (available() <= 0) {
                        if (!advance()) break
                        high = (stream[at++].toInt() and 1) != 0
                        continue
                    }
                    val n = minOf(remaining, if (high) available() / 2 else available())
                    if (n == 0) {
                        // Half a character at the end of a record: not written by Excel
                        at += available()
                        continue
                    }
                    for (i in 0 until n) {
                        out.append(
                            if (high) LittleEndian.short(stream, at + 2 * i).toChar() else (stream[at + i].toInt() and 0xff).toChar(),
                        )
                    }
                    at += n * (if (high) 2 else 1)
                    remaining -= n
                }
                return out.toString()
            }
        }

        /** The shared strings of the SST record and its continuations: the text of each, without its runs and phonetics. */
        private fun sharedStrings(segments: List<IntRange>): Array<String> {
            val reader = Segments(segments)
            reader.i32()
            val count = reader.i32()
            if (count <= 0) return emptyArray()
            val strings = ArrayList<String>(minOf(count, 1 shl 20))
            for (i in 0 until count) {
                val length = reader.u16()
                val options = reader.u8()
                val runs = if (options and 0x08 != 0) reader.u16() else 0
                val phonetic = if (options and 0x04 != 0) reader.i32() else 0
                strings.add(reader.chars(length, options and 0x01 != 0))
                reader.skip(4 * runs + phonetic)
            }
            return strings.toTypedArray()
        }

        /** The number format of the cell style [xf]. */
        private fun format(xf: Int): ExcelNumberFormat {
            val index = styleFormats.getOrNull(xf) ?: return ExcelNumberFormat.GENERAL
            return formats.getOrPut(index) { ExcelNumberFormat.of(index, formatCodes[index]) }
        }

        /** The number of an RK value: an integer or the high half of a double, possibly divided by 100. */
        private fun rk(value: Int): Double {
            val number = if (value and 0x02 != 0) (value shr 2).toDouble() else Double.fromBits((value and 0x03.inv()).toLong() shl 32)
            return if (value and 0x01 != 0) number / 100 else number
        }

        private inner class XlsSheet(name: String, hidden: Boolean, private val position: Int) : ExcelSheet(name, hidden) {
            private var scanned = false
            private var scannedSelected = false
            private var scannedSpan = 0

            override val selected: Boolean
                get() {
                    scan()
                    return scannedSelected
                }

            override val rowSpan: Int
                get() {
                    scan()
                    return scannedSpan
                }

            /** Calls [record] with the type, data and length of each record of the worksheet, not those of its charts. */
            private inline fun records(record: (type: Int, data: Int, length: Int, at: Int) -> Unit) {
                if (position < 0 || position + 4 > stream.size || u16(position) != BOF) return
                var at = position
                var depth = 0
                while (at + 4 <= stream.size) {
                    val type = u16(at)
                    val length = u16(at + 2)
                    val data = at + 4
                    if (data + length > stream.size) break
                    when (type) {
                        BOF -> depth++
                        EOF -> if (--depth == 0) break
                        else -> if (depth == 1) record(type, data, length, at)
                    }
                    at = data + length
                }
            }

            /** Reads whether the worksheet is selected and where its rows are, from the records of its rows and cells. */
            private fun scan() {
                if (scanned) return
                scanned = true
                var first = Int.MAX_VALUE
                var last = -1
                records { type, data, _, _ ->
                    when (type) {
                        WINDOW2 -> scannedSelected = u16(data) and 0x0200 != 0
                        ROW, NUMBER, RK, MULRK, LABELSST, LABEL, RSTRING, BLANK, MULBLANK, BOOLERR, FORMULA -> {
                            val row = u16(data)
                            if (row < first) first = row
                            if (row > last) last = row
                        }
                    }
                }
                scannedSpan = if (last < 0) 0 else last - first
            }

            override fun rows(): List<ExcelRow> {
                val rows = HashMap<Int, ArrayList<ExcelCell>>()
                fun add(row: Int, cell: ExcelCell) {
                    rows.getOrPut(row) { ArrayList() }.add(cell)
                }
                // The formula whose text result is in the STRING record that follows it
                var pendingRow = -1
                var pendingColumn = 0
                var pendingXf = 0
                records { type, data, length, at ->
                    if (type != STRING && pendingRow >= 0 && (type == ROW || type == NUMBER || type == RK || type == MULRK || type == LABELSST || type == LABEL || type == BLANK || type == MULBLANK || type == BOOLERR || type == FORMULA)) {
                        add(pendingRow, ExcelCell(pendingColumn, ExcelCell.STRING, 0.0, "", format(pendingXf), true))
                        pendingRow = -1
                    }
                    when (type) {
                        ROW -> {
                            val _ = rows.getOrPut(u16(data)) { ArrayList() }
                        }
                        NUMBER -> add(u16(data), ExcelCell(u16(data + 2), ExcelCell.NUMBER, f64(data + 6), null, format(u16(data + 4)), false))
                        RK -> add(u16(data), ExcelCell(u16(data + 2), ExcelCell.NUMBER, rk(i32(data + 6)), null, format(u16(data + 4)), false))
                        MULRK -> {
                            val row = u16(data)
                            val first = u16(data + 2)
                            for (i in 0 until (length - 6) / 6) {
                                val cell = data + 4 + 6 * i
                                add(row, ExcelCell(first + i, ExcelCell.NUMBER, rk(i32(cell + 2)), null, format(u16(cell)), false))
                            }
                        }
                        LABELSST -> add(u16(data), ExcelCell(u16(data + 2), ExcelCell.STRING, 0.0, strings.getOrNull(i32(data + 6)) ?: "", format(u16(data + 4)), false))
                        LABEL, RSTRING -> add(u16(data), ExcelCell(u16(data + 2), ExcelCell.STRING, 0.0, string(data + 8, u16(data + 6)).first, format(u16(data + 4)), false))
                        BLANK -> add(u16(data), ExcelCell(u16(data + 2), ExcelCell.BLANK, 0.0, null, format(u16(data + 4)), false))
                        MULBLANK -> {
                            val row = u16(data)
                            val first = u16(data + 2)
                            for (i in 0 until (length - 6) / 2) {
                                add(row, ExcelCell(first + i, ExcelCell.BLANK, 0.0, null, format(u16(data + 4 + 2 * i)), false))
                            }
                        }
                        BOOLERR -> {
                            val value = u8(data + 6)
                            add(
                                u16(data),
                                if (u8(data + 7) != 0) {
                                    ExcelCell(u16(data + 2), ExcelCell.ERROR, 0.0, ExcelCell.errorText(value), format(u16(data + 4)), false)
                                } else {
                                    ExcelCell(u16(data + 2), ExcelCell.BOOLEAN, if (value != 0) 1.0 else 0.0, null, format(u16(data + 4)), false)
                                },
                            )
                        }
                        FORMULA -> {
                            val row = u16(data)
                            val column = u16(data + 2)
                            val xf = u16(data + 4)
                            if (u16(data + 12) != 0xFFFF) {
                                add(row, ExcelCell(column, ExcelCell.NUMBER, f64(data + 6), null, format(xf), true))
                            } else {
                                when (u8(data + 6)) {
                                    0 -> {
                                        pendingRow = row
                                        pendingColumn = column
                                        pendingXf = xf
                                    }
                                    1 -> add(row, ExcelCell(column, ExcelCell.BOOLEAN, if (u8(data + 8) != 0) 1.0 else 0.0, null, format(xf), true))
                                    2 -> add(row, ExcelCell(column, ExcelCell.ERROR, 0.0, ExcelCell.errorText(u8(data + 8)), format(xf), true))
                                    else -> add(row, ExcelCell(column, ExcelCell.STRING, 0.0, "", format(xf), true))
                                }
                            }
                        }
                        STRING -> if (pendingRow >= 0) {
                            val reader = Segments(segments(at))
                            val count = reader.u16()
                            val text = reader.chars(count, reader.u8() and 0x01 != 0)
                            add(pendingRow, ExcelCell(pendingColumn, ExcelCell.STRING, 0.0, text, format(pendingXf), true))
                            pendingRow = -1
                        }
                    }
                }
                if (pendingRow >= 0) add(pendingRow, ExcelCell(pendingColumn, ExcelCell.STRING, 0.0, "", format(pendingXf), true))
                return rows.keys.sorted().map { index ->
                    val cells = rows.getValue(index)
                    // In order of column, the last record of a cell winning
                    val sorted = if (cells.zipWithNext().all { (a, b) -> a.column < b.column }) cells else cells.sortedBy { it.column }.asReversed().distinctBy { it.column }.asReversed()
                    ExcelRow(index, sorted)
                }
            }
        }
    }
}
