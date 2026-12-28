/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlin.reflect.KClass
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * The dates and times without a time zone (the kotlinx.datetime [LocalDate] and [LocalDateTime] of the DATE and
 * TIMESTAMP columns of Parquet files, and of the d.M.yyyy dates of CSV files) as the [Instant]s that an application
 * takes as dates: on time axes, for the date filters, colour maps and formats.
 *
 * One time-zone policy, that of molap ([org.molap.convert.ToInstantTypeConverter], the Parquet TIMESTAMP columns
 * without adjustment to UTC, resample and offsets): **UTC**. A [LocalDate] is the instant of its midnight in UTC, a
 * [LocalDateTime] the instant of its date and time in UTC, so that the axes and formats showing instants in UTC
 * show the dates and times read, wherever the application runs, and
 * that writing them back (a Parquet TIMESTAMP adjusted to UTC) keeps them.
 *
 * @author Luc Girardin
 */
object TemporalColumns {
    /** Whether the values of [type] are dates or times without a time zone, turned into instants by [toInstant]. */
    fun isLocalTemporalType(type: KClass<*>?): Boolean = type == LocalDate::class || type == LocalDateTime::class

    /** The instant of a date (its midnight in UTC), of a date and time (in UTC), an instant itself, else null. */
    fun toInstant(value: Any?): Instant? = when (value) {
        is Instant -> value
        is LocalDateTime -> value.toInstant(TimeZone.UTC)
        is LocalDate -> value.atStartOfDayIn(TimeZone.UTC)
        else -> null
    }

    /** The milliseconds since the epoch of a date, date and time or instant ([toInstant]), else NaN. */
    fun epochMillis(value: Any?): Double = toInstant(value)?.toEpochMilliseconds()?.toDouble() ?: Double.NaN

    /**
     * [dataFrame] with its columns of dates and times without a time zone ([isLocalTemporalType]) as columns of
     * [Instant]s ([toInstant]) of the same name and place, converted when read; [dataFrame] itself if it has none.
     * The result is a [WrappedDataFrame] of all the columns, which the documents of the applications use as theirs.
     */
    fun <R, C> toInstants(dataFrame: DataFrame<R, C, Any?>): DataFrame<R, C, Any?> {
        val columns = dataFrame.columns().toList()
        if (columns.none { isLocalTemporalType(dataFrame.getColumnClass(it)) }) return dataFrame
        val wrapped = WrappedDataFrame(dataFrame)
        for (column in columns) {
            if (isLocalTemporalType(dataFrame.getColumnClass(column))) {
                wrapped.addDerivedColumn(InstantColumn(column))
            } else {
                wrapped.addOriginalColumn(column)
            }
        }
        return wrapped
    }

    /** The instants of the column [key] of the data frame wrapped, all at once when that one gives its values at once. */
    private class InstantColumn<R, C>(override val key: C) : WrappedDataFrame.ComputedColumn<R, C, Any?> {
        override val columnName: String
            get() = key.toString()

        override val computedFrom: Collection<C> get() = listOf(key)

        override fun getType(dataFrame: WrappedDataFrame<R, C, Any?>): KClass<*> = Instant::class

        override fun getValue(dataFrame: WrappedDataFrame<R, C, Any?>, r: R): Any? =
            toInstant(dataFrame.originalDataFrame.getValueAt(r, key))

        override fun computeColumn(dataFrame: WrappedDataFrame<R, C, Any?>): DataColumn<*>? {
            val original = dataFrame.originalDataFrame
            if (original.rowCount != dataFrame.rowCount) return null
            val slice = original.columnSlice(key) ?: return null
            val builder = DataColumnBuilder(Instant::class, slice.size)
            for (i in 0 until slice.size) builder.add(toInstant(slice[i]))
            return builder.build()
        }

        override fun addColumnListener(listener: WrappedDataFrame.ColumnListener<R, C, Any?>) {}

        override fun removeColumnListener(listener: WrappedDataFrame.ColumnListener<R, C, Any?>) {}
    }
}

/**
 * The [value] as a value of the temporal class [type] ([Instant], [LocalDateTime], [LocalDate] or [LocalTime]), the
 * dates and times without a time zone taken as in the time zone [zone] (see [Convert.toInstant]); null kept null.
 */
internal fun convertTemporal(value: Any?, type: KClass<*>, zone: TimeZone, column: Any?): Any? {
    if (value == null || type.isInstance(value)) return value
    fun fail(): Nothing = throw IllegalArgumentException("Cannot convert ${value::class.simpleName} ($value) of column $column to ${type.simpleName}")
    val v: Any = if (value is String) parseTemporal(value.trim()) ?: fail() else value
    if (type.isInstance(v)) return v
    // the instant it is, for a value that is one
    val instant: Instant? = when (v) {
        is Instant -> v
        is Number -> Instant.fromEpochMilliseconds(v.toLong())
        else -> null
    }
    return when (type) {
        Instant::class -> when (v) {
            is LocalDateTime -> v.toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
            is LocalDate -> v.atStartOfDayIn(zone)
            else -> instant
        }
        LocalDateTime::class -> if (v is LocalDate) v.atTime(0, 0) else instant?.toLocalDateTime(zone)
        LocalDate::class -> if (v is LocalDateTime) v.date else instant?.toLocalDateTime(zone)?.date
        LocalTime::class -> if (v is LocalDateTime) v.time else instant?.toLocalDateTime(zone)?.time
        else -> null
    } ?: fail()
}

/** A date or time in ISO 8601: an instant (with an offset), else a date and time, a date or a time; null if none. */
private fun parseTemporal(text: String): Any? {
    for (parse in TEMPORAL_PARSERS) {
        try {
            return parse(text)
        } catch (_: IllegalArgumentException) {
        }
    }
    return null
}

private val TEMPORAL_PARSERS: List<(String) -> Any> = listOf(
    { Instant.parse(it) },
    { LocalDateTime.parse(it) },
    { LocalDate.parse(it) },
    { LocalTime.parse(it) },
)
