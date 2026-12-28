/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.molap.dataframe.DataFrame
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.dataFrameOf
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.zip.ZipInputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamReader
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Reads a sheet of an OpenDocument spreadsheet (.ods: LibreOffice, OpenOffice, Google Sheets, Numbers), as the ODF data
 * source of the Java applications and as [readExcel] reads a workbook:
 * - the sheet is [sheetName] if given and present, else the only one with data, else the one returned by
 *   [chooseSheet] (given their names; null cancels the reading with a [CancellationException]), else the first;
 * - the first row that is not empty holds the column names (the columns without a name are left out);
 * - numbers (also percentages and currencies) become doubles (integers for a column of whole numbers), dates
 *   [Instant]s (at midnight UTC for a date alone), booleans booleans, text its paragraphs joined by line breaks; a
 *   column mixing types becomes text;
 * - empty rows are skipped.
 */
fun DataFrame.Companion.readOds(
    input: InputStream,
    sheetName: String? = null,
    chooseSheet: ((names: List<String>) -> String?)? = null,
): DataFrame<Int, String, Any?> {
    val sheets = odsSheets(input).filter { (_, rows) -> rows.any { row -> row.any { it != null } } }
    require(sheets.isNotEmpty()) { "The spreadsheet has no sheet with data" }
    val rows = sheets.firstOrNull { it.first == sheetName }?.second ?: when {
        sheets.size == 1 || chooseSheet == null -> sheets.first().second
        else -> {
            val name = chooseSheet(sheets.map { it.first }) ?: throw CancellationException("No sheet chosen")
            sheets.first { it.first == name }.second
        }
    }
    val nonEmpty = rows.filter { row -> row.any { it != null } }
    val header = nonEmpty.first()
    val columns = header.indices.filter { header[it]?.toString()?.isNotBlank() == true }
    val names = uniqueNames(columns.map { header[it].toString().trim() })
    val data = nonEmpty.drop(1)
    // A column mixing types (numbers and text) becomes text
    val values = columns.map { c -> data.map { it.getOrNull(c) } }.map { column ->
        val classes = column.filterNotNull().map { it::class }.toSet()
        if (classes.size > 1) column.map { it?.toString() } else column
    }
    val flattened = arrayOfNulls<Any?>(data.size * columns.size)
    for (r in data.indices) {
        for (c in columns.indices) flattened[r * columns.size + c] = values[c][r]
    }
    // Editable, as the workbooks read
    return MutableColumnStoreDataFrame(dataFrameOf(*names.toTypedArray())(*flattened))
}

/** The names, those repeated made unique by a number ("Value", "Value 2"). */
private fun uniqueNames(names: List<String>): List<String> {
    val seen = mutableMapOf<String, Int>()
    return names.map { name ->
        val count = (seen[name] ?: 0) + 1
        seen[name] = count
        if (count == 1) name else "$name $count"
    }
}

/** The sheets of an OpenDocument spreadsheet by name, with the values of their cells row by row. */
fun odsSheets(input: InputStream): List<Pair<String, List<List<Any?>>>> {
    ZipInputStream(input).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.name == "content.xml") return readContent(zip)
        }
    }
    throw IllegalArgumentException("Not an OpenDocument spreadsheet: no content.xml")
}

private const val TABLE = "urn:oasis:names:tc:opendocument:xmlns:table:1.0"
private const val OFFICE = "urn:oasis:names:tc:opendocument:xmlns:office:1.0"
private const val TEXT = "urn:oasis:names:tc:opendocument:xmlns:text:1.0"

/** The repeated rows and cells beyond the data (the rest of a sheet, 1,048,576 rows) are not expanded. */
private const val MAXIMUM_REPEAT = 10_000

private fun readContent(input: InputStream): List<Pair<String, List<List<Any?>>>> {
    val factory = XMLInputFactory.newInstance().apply {
        setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true)
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
    }
    val reader = factory.createXMLStreamReader(input)
    val sheets = ArrayList<Pair<String, List<List<Any?>>>>()
    var rows: MutableList<List<Any?>>? = null
    var name = ""
    while (reader.hasNext()) {
        when (reader.next()) {
            XMLStreamConstants.START_ELEMENT -> when {
                reader.namespaceURI == TABLE && reader.localName == "table" -> {
                    name = reader.getAttributeValue(TABLE, "name") ?: "Sheet${sheets.size + 1}"
                    rows = ArrayList()
                }
                reader.namespaceURI == TABLE && reader.localName == "table-row" && rows != null -> {
                    val repeat = reader.getAttributeValue(TABLE, "number-rows-repeated")?.toIntOrNull() ?: 1
                    val row = readRow(reader)
                    // The empty rows repeated to the end of the sheet are left out
                    val times = if (row.all { it == null }) minOf(repeat, MAXIMUM_REPEAT) else repeat
                    repeat(times) { rows.add(row) }
                }
            }
            XMLStreamConstants.END_ELEMENT -> if (reader.namespaceURI == TABLE && reader.localName == "table") {
                rows?.let { sheets += name to it.dropLastWhile { row -> row.all { cell -> cell == null } } }
                rows = null
            }
        }
    }
    return sheets
}

/** The values of the cells of the row at [reader] (on its start), up to its end; trailing empty cells left out. */
private fun readRow(reader: XMLStreamReader): List<Any?> {
    val cells = ArrayList<Any?>()
    while (reader.hasNext()) {
        when (reader.next()) {
            XMLStreamConstants.START_ELEMENT -> if (reader.namespaceURI == TABLE && (reader.localName == "table-cell" || reader.localName == "covered-table-cell")) {
                val repeat = reader.getAttributeValue(TABLE, "number-columns-repeated")?.toIntOrNull() ?: 1
                val value = readCell(reader)
                repeat(if (value == null) minOf(repeat, MAXIMUM_REPEAT) else repeat) { cells.add(value) }
            }
            XMLStreamConstants.END_ELEMENT -> if (reader.namespaceURI == TABLE && reader.localName == "table-row") {
                return cells.dropLastWhile { it == null }
            }
        }
    }
    return cells.dropLastWhile { it == null }
}

/** The value of the cell at [reader] (on its start), by its value type, up to its end. */
@OptIn(ExperimentalTime::class)
private fun readCell(reader: XMLStreamReader): Any? {
    val type = reader.getAttributeValue(OFFICE, "value-type")
    val value = when (type) {
        "float", "percentage", "currency" -> reader.getAttributeValue(OFFICE, "value")?.toDoubleOrNull()
        "boolean" -> reader.getAttributeValue(OFFICE, "boolean-value")?.toBooleanStrictOrNull()
        "date" -> reader.getAttributeValue(OFFICE, "date-value")?.let(::parseDate)
        else -> null
    }
    val text = StringBuilder()
    var paragraphs = 0
    val element = reader.localName
    while (reader.hasNext()) {
        when (reader.next()) {
            XMLStreamConstants.START_ELEMENT -> if (reader.namespaceURI == TEXT) when (reader.localName) {
                "p" -> if (paragraphs++ > 0) text.append('\n')
                "s" -> repeat(reader.getAttributeValue(TEXT, "c")?.toIntOrNull() ?: 1) { text.append(' ') }
                "tab" -> text.append('\t')
                "line-break" -> text.append('\n')
            }
            XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> text.append(reader.text)
            XMLStreamConstants.END_ELEMENT -> if (reader.namespaceURI == TABLE && reader.localName == element) {
                if (value != null) return value
                return if (type == null && paragraphs == 0) null else text.toString().trim().ifEmpty { null }
            }
        }
    }
    return value
}

/** A date ("2024-01-15") or date and time ("2024-01-15T10:30:00") of a cell, as an [Instant] in UTC. */
@OptIn(ExperimentalTime::class)
private fun parseDate(text: String): Instant? = runCatching {
    val dateTime = if ('T' in text) LocalDateTime.parse(text.substringBefore('Z').substringBefore('+')) else LocalDate.parse(text).atStartOfDay()
    Instant.fromEpochMilliseconds(dateTime.toInstant(ZoneOffset.UTC).toEpochMilli())
}.getOrNull()
