/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import kotlinx.datetime.toKotlinLocalDate
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKBReader
import kotlinx.datetime.toKotlinLocalTime
import java.sql.Blob
import java.sql.Clob
import java.sql.ResultSet
import java.sql.ResultSetMetaData
import java.sql.SQLException
import java.sql.Types
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import kotlin.reflect.KClass
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * How a column of a result is read: the class of its values in the data frame, as the readers of files give them
 * (Int, Long, Double, Boolean, String, ByteArray, [Instant], kotlinx.datetime LocalDate and LocalTime), and how each
 * value is read. [Any] for a column whose values have no declared type (the class is then that of the values read).
 * A reader is used for one result: it may learn that the driver cannot read a type the way it first tried.
 *
 * @author Luc Girardin
 */
abstract class ColumnReader(val type: KClass<*>) {
    /** The value of the column at [index] of the current row of [rs], null when null. */
    abstract fun read(rs: ResultSet, index: Int): Any?

    companion object {
        /** A reader of [type] reading with [get] (its null values by [ResultSet.wasNull]). */
        fun of(type: KClass<*>, get: (ResultSet, Int) -> Any?): ColumnReader = object : ColumnReader(type) {
            override fun read(rs: ResultSet, index: Int): Any? = get(rs, index).takeUnless { rs.wasNull() }
        }
    }
}

/**
 * The readers of the standard JDBC types, and the conversions of the values drivers give to those of the readers.
 *
 * @author Luc Girardin
 */
@OptIn(ExperimentalTime::class)
object ColumnReaders {
    /** Reads integers of 32 bits. */
    val INT: ColumnReader = ColumnReader.of(Int::class) { rs, i -> rs.getInt(i) }
    /** Reads integers of 64 bits. */
    val LONG: ColumnReader = ColumnReader.of(Long::class) { rs, i -> rs.getLong(i) }
    /** Reads doubles. */
    val DOUBLE: ColumnReader = ColumnReader.of(Double::class) { rs, i -> rs.getDouble(i) }
    /** Reads booleans. */
    val BOOLEAN: ColumnReader = ColumnReader.of(Boolean::class) { rs, i -> rs.getBoolean(i) }
    /** Reads texts. */
    val STRING: ColumnReader = ColumnReader.of(String::class) { rs, i -> rs.getString(i) }
    /** Reads bytes, also those that the driver only gives as an object. */
    val BYTES: ColumnReader = object : ColumnReader(ByteArray::class) {
        override fun read(rs: ResultSet, index: Int): Any? = try {
            rs.getBytes(index)
        } catch (e: SQLException) {
            bytes(rs.getObject(index))
        }
    }

    /** The values as the driver gives them, converted to the classes of the readers. */
    val ANY: ColumnReader = object : ColumnReader(Any::class) {
        override fun read(rs: ResultSet, index: Int): Any? = value(rs.getObject(index))
    }

    /** The reader of the column [column] of a result by its type in [metaData]. */
    fun of(metaData: ResultSetMetaData, column: Int): ColumnReader = of(
        sqlType = metaData.getColumnType(column),
        typeName = runCatching { metaData.getColumnTypeName(column) }.getOrNull().orEmpty(),
        precision = runCatching { metaData.getPrecision(column) }.getOrDefault(0),
        scale = runCatching { metaData.getScale(column) }.getOrDefault(0),
    )

    /** The reader of a column of the JDBC type [sqlType] ([Types]), named [typeName] by the database. */
    fun of(sqlType: Int, typeName: String, precision: Int, scale: Int): ColumnReader {
        val name = typeName.lowercase()
        if (isGeometry(name)) return GEOMETRY
        if (isZoned(sqlType, name)) return if (sqlType == Types.TIME_WITH_TIMEZONE || name == "timetz") time() else instant(zoned = true)
        return when (sqlType) {
            Types.TINYINT, Types.SMALLINT, Types.INTEGER -> INT
            Types.BIGINT -> LONG
            // Integers declared as NUMBER(10) by Oracle, NUMERIC(18) and DECIMAL(9,0) elsewhere
            Types.DECIMAL, Types.NUMERIC -> when {
                scale == 0 && precision in 1..9 -> INT
                scale == 0 && precision in 10..18 -> LONG
                else -> DOUBLE
            }
            Types.REAL, Types.FLOAT, Types.DOUBLE -> DOUBLE
            Types.BOOLEAN -> BOOLEAN
            Types.BIT -> if (precision <= 1) BOOLEAN else STRING
            Types.DATE -> date()
            Types.TIME -> time()
            Types.TIMESTAMP -> instant(zoned = false)
            Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR, Types.CLOB, Types.NCLOB,
            Types.SQLXML -> STRING
            Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> BYTES
            Types.NULL -> ANY
            // uuid, json, intervals, arrays, enums, geometries until their vendors read them
            else -> STRING
        }
    }

    /** The names of the types of geometries: PostGIS, MySQL and MariaDB, H2, GeoPackage, SpatiaLite. */
    private val GEOMETRY_TYPES = setOf(
        "geometry", "geography", "point", "linestring", "polygon", "multipoint", "multilinestring", "multipolygon",
        "geometrycollection", "geomcollection",
    )

    /** Whether the type named [name] (lower case) is that of geometries. */
    fun isGeometry(name: String): Boolean = name.substringBefore('(').trim().substringAfterLast('.') in GEOMETRY_TYPES

    /**
     * Geometries, as KTS (JTS) geometries: the WKB or EWKB of the databases, as bytes or as hexadecimal text (PostGIS),
     * or after the header of GeoPackage (those of MySQL and MariaDB: [geometryAfter]). Null for a value of another form (the binaries of
     * SQL Server and Oracle: their `STAsBinary()`, `SDO_UTIL.TO_WKBGEOMETRY` in a query).
     */
    val GEOMETRY: ColumnReader = object : ColumnReader(Geometry::class) {
        override fun read(rs: ResultSet, index: Int): Any? {
            val value = try {
                rs.getBytes(index)
            } catch (e: SQLException) {
                rs.getObject(index)
            } ?: return null
            return geometry(value)
        }
    }

    /** Geometries stored after a header of [skip] bytes: the SRID of MySQL and MariaDB (4), before their WKB. */
    fun geometryAfter(skip: Int): ColumnReader = object : ColumnReader(Geometry::class) {
        override fun read(rs: ResultSet, index: Int): Any? {
            val bytes = rs.getBytes(index) ?: return null
            return if (bytes.size > skip) wkb(bytes.copyOfRange(skip, bytes.size)) else null
        }
    }

    /** [value] read as a geometry; null when it is not one. */
    fun geometry(value: Any?): Geometry? = when (value) {
        null -> null
        is Geometry -> value
        is ByteArray -> wkb(value)
        else -> value.toString().trim().let { text -> hex(text)?.let { wkb(it) } }
    }

    private fun wkb(bytes: ByteArray): Geometry? {
        val wkb = when {
            bytes.isEmpty() -> return null
            // GeoPackage: "GP", version, flags (the size of the envelope in bits 1 to 3), SRID, envelope, then WKB
            bytes.size > 8 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'P'.code.toByte() -> {
                val envelope = when ((bytes[3].toInt() shr 1) and 0x07) {
                    1 -> 32
                    2, 3 -> 48
                    4 -> 64
                    else -> 0
                }
                bytes.copyOfRange(8 + envelope, bytes.size)
            }
            bytes[0] == 0.toByte() || bytes[0] == 1.toByte() -> bytes
            // Hexadecimal text as bytes (PostGIS read with getBytes)
            else -> return hex(bytes.decodeToString())?.let { wkb(it) }
        }
        return runCatching { WKBReader().read(wkb) }.getOrNull()
    }

    private fun hex(text: String): ByteArray? {
        if (text.length < 10 || text.length % 2 != 0 || !text.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        return ByteArray(text.length / 2) { i -> text.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }

    /** Whether a time of the type [sqlType], named [name] (lower case), is an instant rather than the time of a clock. */
    fun isZoned(sqlType: Int, name: String): Boolean =
        sqlType == Types.TIMESTAMP_WITH_TIMEZONE || sqlType == Types.TIME_WITH_TIMEZONE ||
            name == "timestamptz" || name == "timetz" || name == "datetimeoffset" || "with time zone" in name

    /** Dates, as kotlinx.datetime LocalDate. */
    fun date(): ColumnReader = Temporal(kotlinx.datetime.LocalDate::class, LocalDate::class.java) { date(it) }

    /** Times of the day, as kotlinx.datetime LocalTime. */
    fun time(): ColumnReader = Temporal(kotlinx.datetime.LocalTime::class, LocalTime::class.java) { time(it) }

    /** Timestamps, as [Instant]: those without a time zone as in UTC, as the readers of files do. */
    fun instant(zoned: Boolean): ColumnReader =
        Temporal(Instant::class, if (zoned) OffsetDateTime::class.java else LocalDateTime::class.java) { instant(it, zoned) }

    /** Reads as [javaClass] while the driver can (JDBC 4.2), else what it gives; converted by [convert]. */
    private class Temporal(type: KClass<*>, private var javaClass: Class<*>?, private val convert: (Any?) -> Any?) : ColumnReader(type) {
        override fun read(rs: ResultSet, index: Int): Any? {
            javaClass?.let { type ->
                try {
                    return convert(rs.getObject(index, type))
                } catch (e: SQLException) {
                    javaClass = null
                } catch (e: UnsupportedOperationException) {
                    javaClass = null
                } catch (e: ClassCastException) {
                    javaClass = null
                }
            }
            return convert(rs.getObject(index))
        }
    }

    /** [value] as given by a driver, as a value of the classes of the readers (for the columns of no declared type). */
    fun value(value: Any?): Any? = when (value) {
        null -> null
        is Int, is Long, is Double, is Boolean, is String, is ByteArray -> value
        is Short -> value.toInt()
        is Byte -> value.toInt()
        is Float -> value.toDouble()
        is java.math.BigInteger -> if (value.bitLength() < 64) value.toLong() else value.toDouble()
        is java.math.BigDecimal -> if (value.scale() <= 0 && value.precision() - value.scale() <= 18) value.toLong() else value.toDouble()
        is Number -> value.toDouble()
        is LocalDate, is java.sql.Date -> date(value)
        is LocalTime, is java.sql.Time -> time(value)
        is LocalDateTime, is java.sql.Timestamp -> instant(value, zoned = false)
        is OffsetDateTime, is ZonedDateTime, is java.time.Instant, is OffsetTime -> instant(value, zoned = true)
        is Clob -> value.getSubString(1, value.length().toInt())
        is Blob -> bytes(value)
        else -> value.toString()
    }

    /** A binary value. */
    fun bytes(value: Any?): ByteArray? = when (value) {
        null -> null
        is ByteArray -> value
        is Blob -> value.getBytes(1, value.length().toInt())
        else -> value.toString().encodeToByteArray()
    }

    /** A date: dates, the dates of timestamps, ISO texts, milliseconds since 1970 (SQLite). */
    fun date(value: Any?): kotlinx.datetime.LocalDate? = when (value) {
        null -> null
        is kotlinx.datetime.LocalDate -> value
        is LocalDate -> value.toKotlinLocalDate()
        is java.sql.Date -> value.toLocalDate().toKotlinLocalDate()
        is LocalDateTime -> value.toLocalDate().toKotlinLocalDate()
        is OffsetDateTime -> value.toLocalDate().toKotlinLocalDate()
        is java.sql.Timestamp -> value.toLocalDateTime().toLocalDate().toKotlinLocalDate()
        is java.util.Date -> java.time.Instant.ofEpochMilli(value.time).atOffset(ZoneOffset.UTC).toLocalDate().toKotlinLocalDate()
        is Number -> java.time.Instant.ofEpochMilli(value.toLong()).atOffset(ZoneOffset.UTC).toLocalDate().toKotlinLocalDate()
        is String -> value.trim().takeIf { it.length >= 10 }?.let { text ->
            try {
                LocalDate.parse(text.substring(0, 10)).toKotlinLocalDate()
            } catch (e: DateTimeParseException) {
                null
            }
        }
        else -> null
    }

    /** A time of the day. */
    fun time(value: Any?): kotlinx.datetime.LocalTime? = when (value) {
        null -> null
        is kotlinx.datetime.LocalTime -> value
        is LocalTime -> value.toKotlinLocalTime()
        is java.sql.Time -> value.toLocalTime().toKotlinLocalTime()
        is OffsetTime -> value.toLocalTime().toKotlinLocalTime()
        is LocalDateTime -> value.toLocalTime().toKotlinLocalTime()
        is String -> try {
            LocalTime.parse(value.trim()).toKotlinLocalTime()
        } catch (e: DateTimeParseException) {
            null
        }
        else -> null
    }

    /**
     * An instant: the times without a time zone (unless [zoned]) as in UTC; ISO texts with a space or a T, with or
     * without a zone; milliseconds since 1970 (SQLite).
     */
    fun instant(value: Any?, zoned: Boolean): Instant? = when (value) {
        null -> null
        is Instant -> value
        is java.time.Instant -> Instant.fromEpochSeconds(value.epochSecond, value.nano)
        is LocalDateTime -> instant(value.toInstant(ZoneOffset.UTC), zoned)
        is LocalDate -> instant(value.atStartOfDay().toInstant(ZoneOffset.UTC), zoned)
        is LocalTime -> instant(LocalDate.EPOCH.atTime(value).toInstant(ZoneOffset.UTC), zoned)
        is OffsetDateTime -> instant(value.toInstant(), zoned)
        is ZonedDateTime -> instant(value.toInstant(), zoned)
        is OffsetTime -> instant(value.atDate(LocalDate.EPOCH).toInstant(), zoned)
        is java.sql.Timestamp -> instant(if (zoned) value.toInstant() else value.toLocalDateTime().toInstant(ZoneOffset.UTC), zoned)
        is java.sql.Date -> instant(value.toLocalDate(), zoned)
        is java.sql.Time -> instant(value.toLocalTime(), zoned)
        is java.util.Date -> Instant.fromEpochMilliseconds(value.time)
        is Number -> Instant.fromEpochMilliseconds(value.toLong())
        is String -> parseInstant(value.trim())
        else -> null
    }

    /** "2024-01-31", "2024-01-31 12:00:00.5", "2024-01-31T12:00Z", "2024-01-31 12:00:00+01:00". */
    fun parseInstant(text: String): Instant? {
        if (text.length < 10) return null
        val iso = text.replace(' ', 'T')
        return runCatching { instant(OffsetDateTime.parse(iso), true) }.getOrNull()
            ?: runCatching { instant(LocalDateTime.parse(iso), false) }.getOrNull()
            ?: runCatching { instant(LocalDate.parse(iso), false) }.getOrNull()
    }
}
