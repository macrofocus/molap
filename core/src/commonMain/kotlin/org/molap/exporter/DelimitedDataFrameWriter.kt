/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import org.molap.units.Quantity
import org.molap.dataframe.DataFrame
import org.molap.datetime.DateTimeTz
import org.molap.subset.ListText
import org.molap.subset.elementsOf
import kotlin.reflect.KClass

/**
 * Writes delimited text such as CSV; the values that contain the delimiter, a quote or a line break are quoted.
 *
 * @author Luc Girardin
 */
class DelimitedDataFrameWriter(
    private val output: DataFrameOutput,
    private val delimiter: String,
    private val newLine: String
) :
    DataFrameWriter {
    private var row = 0
    private var column = 0

//    static val decimalFormat: java.text.DecimalFormat = java.text.DecimalFormat(
//        "#################0.#################",
//        java.text.DecimalFormatSymbols(java.util.Locale.ENGLISH)
//    )

    override fun start() {
    }

//    fun setTimeZone(timeZone: TimeZone?) {
//    }

    override fun writeColumnName(value: String?, hasMore: Boolean) {
        var value = value
        if (value != null) {
            if (value.contains(delimiter) || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
                value = "\"" + value.replace("\"".toRegex(), "\"\"") + "\""
            }
            output.write(value)
        }
        nextColumn(hasMore)
    }

    override fun includeType(): Boolean {
        return false
    }

    override fun writeType(cl: KClass<*>, hasMore: Boolean) {
    }

    override fun <R, C, V> writeCell(value: Any?, dataFrame: DataFrame<R, C, V>, rowKey: R, columnKey: C) {
        if (value != null) {
            var str: String
//            if (value is Array<String>) {
//                val array = value
//                str = ""
//                for (i in array.indices) {
//                    val s = array[i]
//                    str += s
//                    if (i < array.size - 1) {
//                        str += "."
//                    }
//                }
//            } else {
                str = if (value is Number) {
                    numberToString(value as Number?)
                } else if(value is Quantity<*>) {
                    numberToString(value.amount as Number?)
                } else if(value is DateTimeTz) {
                    value.toISOString()
                } else {
                    valueToString(value)
                }
                if (str.contains(delimiter) || str.contains("\"") || str.contains("\n") || str.contains("\r")) {
                    str = "\"" + str.replace("\"".toRegex(), "\"\"") + "\""
                }
//            }
            output.write(str)
        }
    }

    override fun nextColumn(hasMore: Boolean) {
        column++
        if (hasMore) {
            output.write(delimiter)
        }
    }

    override fun nextRow() {
        column = 0
        row++
        output.write(newLine)
    }

    override fun close() {
        output.close()
    }

    companion object {
        /**
         * The text of a [value] that is not a number: an array by its elements, all of them, as a list reads ("[1, 2]"), also
         * within a list or a map; bytes in hexadecimal; an object of a JSON tree by its JSON; any other by its own.
         */
        fun valueToString(value: Any): String = when (value) {
            is String, is Number, is Boolean -> value.toString()
            is ByteArray -> value.toHexString()
            is Map<*, *> if ListText.holdsArray(value) -> value.entries.joinToString(prefix = "{", postfix = "}") { "${it.key}=${held(it.value)}" }
            is Collection<*> if elementsOf(value) == null && ListText.holdsArray(value) -> value.joinToString(prefix = "[", postfix = "]") { held(it) }
            is Map<*, *> -> value.toString()
            else -> elementsOf(value)?.joinToString(prefix = "[", postfix = "]") { held(it) } ?: ListText.text(value)
        }

        private fun held(element: Any?): String = if (element == null) "null" else valueToString(element)

        //    private static DecimalFormat decimalFormat = new DecimalFormat("#################0.#################", new DecimalFormatSymbols(Locale.ENGLISH));
        /** The text of a number, without an exponent; empty for null. */
        fun numberToString(value: Number?): String {
            if (value == null) {
                return ""
            }

            if (value is Double) {
                val v = value

                if (v.isNaN() || v.isInfinite()) {
//                    return decimalFormat.format(value)
                    return v.toString()
                }
                return toPlainDecimal(v, 15)
            } else if (value is Float) {
                val v = value
                if (v.isNaN() || v.isInfinite()) {
//                    return decimalFormat.format(value)
                    return v.toString()
                }
                return toPlainDecimal(v.toDouble(), 6)
            } else if (value is Long) {
                val v = value
                return v.toString()
            } else if (value is Int) {
                val v = value
                return v.toString()
            } else if (value is Byte) {
                val v = value
                return v.toString()
            } else if (value is Short) {
                val v = value
                return v.toString()
            } else {
                return value.toString()
            }
        }
    }
}
