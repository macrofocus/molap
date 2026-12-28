/*
 * Copyright (c) 2021 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import org.molap.dataframe.DataFrame
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DateFormat
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.*


/**
 * The base of the writers of the JVM: writes the dates in a time zone (UTC unless another is set), without their time
 * if no value of the column has one.
 *
 * @author Luc Girardin
 */
abstract class AbstractDataFrameWriter : DataFrameWriter {
    private var timeZone = TimeZone.getTimeZone("UTC")
    /** The answers of [hasTime] for the columns of [containsTimeOf], by time zone: a writer may write several data frames. */
    private val containsTime: MutableMap<Pair<Any?, TimeZone?>, Boolean> = HashMap()
    private var containsTimeOf: DataFrame<*, *, *>? = null

    @Throws(IOException::class)
    override fun start() {
    }

    /** Sets the time zone that the dates are written in. */
    fun setTimeZone(timeZone: TimeZone) {
        this.timeZone = timeZone
    }

    /**
     * The text of a [date] of the [column] in the time zone set, without its time if no value of the column has one.
     */
    fun <Row,Column,Value> dateToString(dataFrame: DataFrame<Row,Column,Value>, column: Column, date: Date?): String {
        return dateToString(dataFrame, column, date, timeZone)
    }

    /** The text of a [date] of the [column] in the [timeZone], without its time if no value of the column has one. */
    fun <Row,Column,Value> dateToString(dataFrame: DataFrame<Row,Column,Value>, column: Column, date: Date?, timeZone: TimeZone): String {
        val dateFormat = getDateFormat(dataFrame, column, timeZone)
        return dateFormat.format(date)
    }

    private fun <Row,Column,Value> getDateFormat(dataFrame: DataFrame<Row,Column,Value>, column: Column, timeZone: TimeZone): DateFormat {
        val dateFormat: DateFormat
        dateFormat = if (hasTime(dataFrame, column, timeZone)) {
            SimpleDateFormat("dd.MM.yyyy HH:mm:ss")
        } else {
            SimpleDateFormat("yyyy-MM-dd")
        }
        dateFormat.setTimeZone(timeZone)
        return dateFormat
    }

    /**
     * Whether a date of the [column] has a time in the [timeZone]; its values of other types are passed over, and those
     * that cannot be read, which are left out of the export alone ([DelimitedDataFrameExport]). The rows are read once for a column.
     */
    protected fun <Row,Column,Value> hasTime(dataFrame: DataFrame<Row,Column,Value>, column: Column, timeZone: TimeZone?): Boolean {
        if (containsTimeOf !== dataFrame) {
            containsTime.clear()
            containsTimeOf = dataFrame
        }
        val key = Pair(column, timeZone)
        if (!containsTime.containsKey(key)) {
            var containsTime = false
            for (row in dataFrame.rows()) {
                val value = try {
                    dataFrame.getValueAt(row, column) as? Date
                } catch (e: Exception) {
                    null
                }
                if (value != null) {
                    val calendar = Calendar.getInstance(timeZone)
                    calendar.time = value
                    if (calendar[Calendar.HOUR_OF_DAY] != 0 || calendar[Calendar.MINUTE] != 0 || calendar[Calendar.SECOND] != 0) {
                        containsTime = true
                    }
                }
            }
            this.containsTime[key] = containsTime
        }
        return containsTime[key]!!
    }

    companion object {
        private val decimalFormat = DecimalFormat("#################0.#################", DecimalFormatSymbols(Locale.ENGLISH))
        /** The text of a number, without an exponent; empty for null. */
        fun numberToString(value: Number?): String {
            if (value == null) {
                return ""
            }
            return if (value is Double) {
                val v = value
                if (java.lang.Double.isNaN(v) || java.lang.Double.isInfinite(v)) {
                    decimalFormat.format(value)
                } else BigDecimal(v, MathContext(15, RoundingMode.HALF_EVEN)).stripTrailingZeros().toPlainString()
            } else if (value is Float) {
                val v = value
                if (java.lang.Float.isNaN(v) || java.lang.Float.isInfinite(v)) {
                    decimalFormat.format(value)
                } else BigDecimal(v.toDouble(), MathContext(6, RoundingMode.HALF_EVEN)).stripTrailingZeros().toPlainString()
            } else if (value is Long) {
                val v = value
                java.lang.Long.toString(v)
            } else if (value is Int) {
                val v = value
                Integer.toString(v)
            } else if (value is Byte) {
                val v = value
                java.lang.Byte.toString(v)
            } else if (value is Short) {
                val v = value
                java.lang.Short.toString(v)
            } else if (value is BigDecimal) {
                value.toPlainString()
            } else {
                value.toString()
            }
        }
    }
}
