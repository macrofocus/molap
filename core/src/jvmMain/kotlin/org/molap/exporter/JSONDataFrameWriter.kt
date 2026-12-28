/*
 * Copyright (c) 2021 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import org.molap.units.Quantity
import org.molap.dataframe.DataFrame
import org.molap.datetime.DateTimeTz
import org.molap.json.tree.JsonValue
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.file.Path
import java.time.Instant
import java.util.*
import kotlin.reflect.KClass


/**
 * Writes the rows of a data frame as JSON objects, in an array that is a member ("data" unless named otherwise) of an
 * object.
 *
 * @author Luc Girardin
 */
class JSONDataFrameWriter(private val output: DataFrameOutput, newLine: String) : AbstractDataFrameWriter() {
    private val columnNames: MutableMap<Int, String>
    private val newLine: String
    private var row = 0
    private var column = 0
    private var first = true
    private var inRecord = false
    @Throws(IOException::class)
    override fun start() {
        start("data")
    }

    /** Starts an array of rows, the member [name] of the object. */
    @Throws(IOException::class)
    fun start(name: String) {
        if (!first) {
            output.write(",")
            output.write(newLine)
        } else {
            first = false
        }
        output.write("\t\"" + quote(name) + "\": [")
    }


    @Throws(IOException::class)
    override fun writeColumnName(name: String?, hasMore: Boolean) {
        columnNames[column] = name!!
        column++
    }

    override fun includeType(): Boolean {
        return false
    }

    @Throws(IOException::class)
    override fun writeType(name: KClass<*>, hasMore: Boolean) {
    }

    @Throws(IOException::class)
    override fun <Row,Column,Value> writeCell(value: Any?, dataFrame: DataFrame<Row,Column,Value>, rowKey: Row, columnKey: Column) {
        // First of all, so that nothing is written of a value that fails
        val str = if (value is Date) {
            "\"" + dateToString(dataFrame, columnKey, value as Date?) + "\""
        } else {
            toJson(value)
        }
        if (inRecord) {
            output.write(", ")
        } else {
            startRecord()
        }
        output.write("\"" + quote(columnNames[column]) + "\": ")
        output.write(str)
    }

    @Throws(IOException::class)
    private fun startRecord() {
        // The first row is that of the names of the columns
        if (row > 1) {
            output.write(",")
        }
        output.write(newLine)
        output.write("\t\t{")
        inRecord = true
    }

    @Throws(IOException::class)
    private fun endRecord() {
        output.write("}")
        inRecord = false
    }

    /**
     * A value by its type, as the toJson of a data frame: the JSON that a reader left in a cell as it is, arrays and
     * lists as arrays, maps as objects, anything else as its text. The numbers have a format of their own, that of the
     * other exports ([numberToString]).
     */
    @OptIn(ExperimentalStdlibApi::class)
    private fun toJson(value: Any?): String {
        return when (value) {
            null -> "null"
            is JsonValue -> value.toJson() ?: "null"
            is Number -> toJson(value)
            is Quantity<*> -> toJson(value.amount)
            is DateTimeTz -> "\"" + value.toISOString() + "\""
            is Boolean -> value.toString()
            // In UTC: its text depends on the time zone of the computer
            is Date -> "\"" + Instant.ofEpochMilli(value.time) + "\""
            is ByteArray -> "\"" + value.toHexString(format = HexFormat { number.prefix = "0x" }) + "\""
            is Array<*> -> elementsToJson(value.asList())
            is BooleanArray -> elementsToJson(value.asList())
            is CharArray -> elementsToJson(value.asList())
            is ShortArray -> elementsToJson(value.asList())
            is IntArray -> elementsToJson(value.asList())
            is LongArray -> elementsToJson(value.asList())
            is FloatArray -> elementsToJson(value.asList())
            is DoubleArray -> elementsToJson(value.asList())
            // An Iterable of paths, each of which has itself as its only element
            is Path -> "\"" + quote(value.toString()) + "\""
            is Iterable<*> -> elementsToJson(value)
            is Map<*, *> -> value.entries.associate { it.key.toString() to toJson(it.value) }
                .entries.joinToString(", ", "{", "}") { (name, json) -> "\"" + quote(name) + "\": " + json }
            else -> "\"" + quote(value.toString()) + "\""
        }
    }

    private fun elementsToJson(elements: Iterable<*>): String = elements.joinToString(", ", "[", "]") { toJson(it) }

    /** JSON has neither NaN nor the infinities; a big number beyond the range of Double is none of them. */
    private fun toJson(value: Number): String {
        return if (value.toDouble().isFinite() || value is BigDecimal || value is BigInteger) numberToString(value) else "null"
    }

    @Throws(IOException::class)
    override fun nextColumn(hasMore: Boolean) {
        column++
    }

    @Throws(IOException::class)
    override fun nextRow() {
        if (row > 0) {
            // A record without fields for a row without cells
            if (!inRecord) {
                startRecord()
            }
            endRecord()
        }
        column = 0
        row++
    }

    /** Ends the array of rows; another can be started. */
    @Throws(IOException::class)
    fun end() {
        if (inRecord) {
            endRecord()
        }
        output.write(newLine)
        output.write("\t]")
        row = 0
        column = 0
    }

    @Throws(IOException::class)
    override fun close() {
        end()
        terminate()
    }

    /** Ends the object and closes the output. */
    @Throws(IOException::class)
    fun terminate() {
        output.write(newLine)
        output.write("}")
        output.close()
    }

    companion object {
        /** The text to put between the quotes of a JSON string, its special characters escaped. */
        fun quote(string: String?): String {
            if (string == null || string.length == 0) {
                return ""
            }
            var c = 0.toChar()
            var i: Int
            val len = string.length
            val sb = StringBuilder(len + 4)
            var t: String
            i = 0
            while (i < len) {
                c = string[i]
                when (c) {
                    '\\', '"' -> {
                        sb.append('\\')
                        sb.append(c)
                    }
                    '/' -> {
                        //                if (b == '<') {
                        sb.append('\\')
                        //                }
                        sb.append(c)
                    }
                    '\b' -> sb.append("\\b")
                    '\t' -> sb.append("\\t")
                    '\n' -> sb.append("\\n")
//                    '\f' -> sb.append("\\f")
                    '\r' -> sb.append("\\r")
                    else -> if (c < ' ') {
                        t = "000" + Integer.toHexString(c.code)
                        sb.append("\\u" + t.substring(t.length - 4))
                    } else {
                        sb.append(c)
                    }
                }
                i += 1
            }
            return sb.toString()
        }
    }

    init {
        columnNames = HashMap()
        this.newLine = newLine
        output.write("{")
        output.write(newLine)
    }
}
