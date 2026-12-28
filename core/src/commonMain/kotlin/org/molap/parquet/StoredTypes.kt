/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.serialization.JavaColor
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import org.macrofocus.kts.geom.Geometry
import org.molap.geometry.CoordinateSystem
import org.macrofocus.kts.geom.GeometryCollection
import org.macrofocus.kts.geom.LineString
import org.macrofocus.kts.geom.LinearRing
import org.macrofocus.kts.geom.MultiLineString
import org.macrofocus.kts.geom.MultiPoint
import org.macrofocus.kts.geom.MultiPolygon
import org.macrofocus.kts.geom.Point
import org.macrofocus.kts.geom.Polygon
import org.macrofocus.kts.io.WKBReader
import kotlin.reflect.KClass
import kotlin.time.Instant

/**
 * How the values of a Kotlin type of the data frames are stored in Parquet: the physical and logical types of the
 * column, and the conversions of a value to the physical value ([store]) and back ([load]). The [name] is written in
 * the footer (`macrofocus.columns`) for the types that the Parquet types alone do not tell apart (colors, characters,
 * arrays). A [list][isList] type stores the elements of the list with [element].
 *
 * @author Luc Girardin
 */
class StoredType internal constructor(
    val name: String,
    val kClass: KClass<*>,
    val physicalType: Int,
    val logicalType: LogicalType? = null,
    val convertedType: Int? = null,
    val typeLength: Int? = null,
    /** Whether the physical values are the values themselves (Double, Int, Long, Float, Boolean, String). */
    val isIdentity: Boolean = false,
    private val store: ((Any) -> Any)? = null,
    private val load: ((Any) -> Any?)? = null,
    val element: StoredType? = null,
    private val toList: ((List<Any?>) -> Any)? = null,
    private val fromList: ((Any) -> List<Any?>)? = null,
) {
    /** Whether a value is a list. */
    val isList: Boolean get() = element != null

    /** How to write a [column] of this type. */
    fun spec(column: String): ColumnSpec {
        val leaf = element ?: this
        return ColumnSpec(column, leaf.physicalType, leaf.logicalType, leaf.convertedType, leaf.typeLength, isList)
    }

    /** The physical value of [value] (an element for a list type). */
    fun store(value: Any): Any = store?.invoke(value) ?: value

    /** The value of the physical [value]. */
    fun load(value: Any): Any? = load?.invoke(value) ?: value

    /** The elements of the list [value]. */
    fun elements(value: Any): List<Any?> = fromList?.invoke(value) ?: (value as? List<*>) ?: listOf(value)

    /** The value of a list of elements. */
    fun list(elements: List<Any?>): Any = toList?.invoke(elements) ?: elements

    override fun toString(): String = name

    companion object {
        private val geometryClasses: List<KClass<*>> = listOf(
            Geometry::class, Point::class, LineString::class, LinearRing::class, Polygon::class, MultiPoint::class,
            MultiLineString::class, MultiPolygon::class, GeometryCollection::class,
        )

        /** Whether [kClass] is one of the classes of geometries. */
        fun isGeometry(kClass: KClass<*>): Boolean = kClass in geometryClasses

        /** Doubles. */
        val DOUBLE = StoredType("Double", Double::class, PhysicalType.DOUBLE, isIdentity = true, store = { (it as Number).toDouble() })
        /** Floats. */
        val FLOAT = StoredType("Float", Float::class, PhysicalType.FLOAT, isIdentity = true, store = { (it as Number).toFloat() })
        /** Integers of 32 bits. */
        val INT = StoredType("Int", Int::class, PhysicalType.INT32, isIdentity = true, store = { (it as Number).toInt() })
        /** Integers of 64 bits. */
        val LONG = StoredType("Long", Long::class, PhysicalType.INT64, isIdentity = true, store = { (it as Number).toLong() })
        /** Integers of 16 bits. */
        val SHORT = StoredType("Short", Short::class, PhysicalType.INT32, LogicalType.IntType(16, true), ConvertedType.INT_16,
            store = { (it as Number).toInt() }, load = { (it as Int).toShort() })
        /** Integers of 8 bits. */
        val BYTE = StoredType("Byte", Byte::class, PhysicalType.INT32, LogicalType.IntType(8, true), ConvertedType.INT_8,
            store = { (it as Number).toInt() }, load = { (it as Int).toByte() })
        /** Booleans. */
        val BOOLEAN = StoredType("Boolean", Boolean::class, PhysicalType.BOOLEAN, isIdentity = true)
        /** Texts. */
        val STRING = StoredType("String", String::class, PhysicalType.BYTE_ARRAY, LogicalType.StringType, ConvertedType.UTF8, isIdentity = true,
            store = { it as? String ?: it.toString() })
        /** Characters, as texts. */
        val CHAR = StoredType("Char", Char::class, PhysicalType.BYTE_ARRAY, LogicalType.StringType, ConvertedType.UTF8,
            store = { it.toString() }, load = { (it as String).firstOrNull() })
        // instants and date-times written to the microsecond, as Polars and pandas (through Arrow) write them; files
        // in milliseconds or nanoseconds read by timestamp()
        /** Instants, as timestamps in UTC to the microsecond. */
        val INSTANT = StoredType("Instant", Instant::class, PhysicalType.INT64, LogicalType.TimestampType(true, TimeUnit.MICROS), ConvertedType.TIMESTAMP_MICROS,
            store = { epochMicros(it as Instant) }, load = { instantOfMicros(it as Long) })
        /** Dates with a time, as local timestamps to the microsecond. */
        val LOCAL_DATE_TIME = StoredType("LocalDateTime", LocalDateTime::class, PhysicalType.INT64, LogicalType.TimestampType(false, TimeUnit.MICROS),
            store = { epochMicros((it as LocalDateTime).toInstant(TimeZone.UTC)) },
            load = { instantOfMicros(it as Long).toLocalDateTime(TimeZone.UTC) })
        /** Dates. */
        val LOCAL_DATE = StoredType("LocalDate", LocalDate::class, PhysicalType.INT32, LogicalType.DateType, ConvertedType.DATE,
            store = { (it as LocalDate).toEpochDays().toInt() }, load = { LocalDate.fromEpochDays(it as Int) })
        /** Times of day, to the millisecond. */
        val LOCAL_TIME = StoredType("LocalTime", LocalTime::class, PhysicalType.INT32, LogicalType.TimeType(false, TimeUnit.MILLIS),
            store = { (it as LocalTime).toMillisecondOfDay() }, load = { LocalTime.fromMillisecondOfDay(it as Int) })
        /** Colours, as integers. */
        val COLOR = StoredType("Color", JavaColor::class, PhysicalType.INT32,
            store = { (it as JavaColor).argb }, load = { JavaColor(it as Int) })
        /** Arrays of bytes. */
        val BYTES = StoredType("ByteArray", ByteArray::class, PhysicalType.BYTE_ARRAY)

        /** A geometry of [kClass] (Geometry or one of its subclasses), as ISO WKB in a GEOMETRY column. */
        fun geometry(kClass: KClass<*>): StoredType = StoredType(
            kClass.simpleName ?: "Geometry", kClass, PhysicalType.BYTE_ARRAY, LogicalType.GeometryType(null),
            store = { IsoWkb.write(it as Geometry) }, load = { runCatching { WKBReader().read(it as ByteArray) }.getOrNull() },
        )

        /** Geometries of any class, as ISO WKB. */
        val GEOMETRY = geometry(Geometry::class)

        /**
         * A geometry of [kClass] read from a column in the coordinates of [system], converted to the longitudes and
         * latitudes of WGS84 ([GeoParquetColumn.conversion]).
         */
        fun geometry(kClass: KClass<*>, system: CoordinateSystem): StoredType = StoredType(
            kClass.simpleName ?: "Geometry", kClass, PhysicalType.BYTE_ARRAY, LogicalType.GeometryType(null),
            store = { IsoWkb.write(it as Geometry) },
            load = { runCatching { WKBReader().read(it as ByteArray)?.let { g -> GeoParquet.toWgs84(g, system) } }.getOrNull() },
        )

        /** Arrays of integers, as lists. */
        val INT_ARRAY = StoredType("IntArray", IntArray::class, PhysicalType.INT32, element = INT,
            toList = { list -> IntArray(list.size) { (list[it] as? Number)?.toInt() ?: 0 } }, fromList = { (it as IntArray).toList() })
        /** Arrays of doubles, as lists. */
        val DOUBLE_ARRAY = StoredType("DoubleArray", DoubleArray::class, PhysicalType.DOUBLE, element = DOUBLE,
            toList = { list -> DoubleArray(list.size) { (list[it] as? Number)?.toDouble() ?: Double.NaN } }, fromList = { (it as DoubleArray).toList() })

        /** A list of values of [element]. */
        fun list(element: StoredType): StoredType = StoredType("List<${element.name}>", List::class, element.physicalType, element = element)

        private val byName: Map<String, StoredType> = listOf(
            DOUBLE, FLOAT, INT, LONG, SHORT, BYTE, BOOLEAN, STRING, CHAR, INSTANT, LOCAL_DATE_TIME, LOCAL_DATE, LOCAL_TIME,
            COLOR, BYTES, INT_ARRAY, DOUBLE_ARRAY,
        ).associateBy { it.name } + geometryClasses.associate { (it.simpleName ?: "Geometry") to geometry(it) }

        private val byClass: Map<KClass<*>, StoredType> = byName.values.filter { !it.isList || it.kClass != List::class }.associateBy { it.kClass }

        /** The type written under [name] in the footer. */
        fun named(name: String): StoredType? = byName[name] ?: if (name.startsWith("List<") && name.endsWith(">")) named(name.substring(5, name.length - 1))?.let { list(it) } else null

        /** The type of the values of [kClass], or null if it has none (Any, List: told by the values). */
        fun of(kClass: KClass<*>): StoredType? = byClass[kClass] ?: PlatformValues.commonClass(kClass)?.let { byClass[it] }

        /**
         * The type of [values] (the non-null values of a column of a class without a type): the type of all of them, a
         * number type for numbers (Double if they are of several), geometries, lists of the type of all their elements,
         * or else text (their toString).
         */
        fun infer(values: Sequence<Any>): StoredType = inferOrNull(values)?.let { if (it === EMPTY_LIST) list(STRING) else it } ?: STRING

        /** The type of [values], or null if there are none (an empty list). */
        private fun inferOrNull(values: Sequence<Any>): StoredType? {
            var type: StoredType? = null
            for (raw in values) {
                val value = PlatformValues.commonValue(raw)
                val t: StoredType? = when (value) {
                    // Lists of primitives only: the elements of lists of lists as text
                    is List<*> -> inferOrNull(value.asSequence().filterNotNull())?.let { list(if (it.isList) STRING else it) } ?: EMPTY_LIST
                    is Geometry -> of(value::class) ?: GEOMETRY
                    else -> of(value::class) ?: STRING
                }
                type = if (type == null) t else unify(type, t!!)
                if (type == STRING) return STRING
            }
            return type
        }

        /** A list whose elements are not known yet. */
        private val EMPTY_LIST = StoredType("List<>", List::class, PhysicalType.BYTE_ARRAY, element = STRING)

        /** The type of values of both [a] and [b]. */
        private fun unify(a: StoredType, b: StoredType): StoredType = when {
            a.name == b.name -> a
            a === EMPTY_LIST && b.isList -> b
            b === EMPTY_LIST && a.isList -> a
            a.isList && b.isList && a.kClass == List::class && b.kClass == List::class -> list(unify(a.element!!, b.element!!))
            isNumber(a) && isNumber(b) -> DOUBLE
            isGeometry(a.kClass) && isGeometry(b.kClass) -> GEOMETRY
            else -> STRING
        }

        private fun isNumber(t: StoredType): Boolean = t.kClass == Double::class || t.kClass == Float::class || t.kClass == Int::class ||
            t.kClass == Long::class || t.kClass == Short::class || t.kClass == Byte::class

        /** The type of a column read from another writer, from its Parquet types (and the GeoParquet columns). */
        fun of(column: ParquetColumn, geometry: Boolean): StoredType {
            val leaf = column.leaf
            val type = leafType(leaf, column.physicalType, geometry)
            return if (column.isList) list(type) else type
        }

        private fun leafType(leaf: SchemaElement, physical: Int, geometry: Boolean): StoredType {
            val logical = leaf.logicalType
            val converted = leaf.convertedType
            if (logical is LogicalType.DecimalType || converted == ConvertedType.DECIMAL) {
                val scale = (logical as? LogicalType.DecimalType)?.scale ?: leaf.scale ?: 0
                return decimal(physical, scale)
            }
            return when (physical) {
                PhysicalType.BOOLEAN -> BOOLEAN
                PhysicalType.INT32 -> when {
                    logical is LogicalType.IntType && !logical.isSigned && logical.bitWidth == 32 || converted == ConvertedType.UINT_32 ->
                        StoredType("Long", Long::class, physical, logical, converted, store = { (it as Number).toInt() }, load = { (it as Int).toLong() and 0xffffffffL })
                    logical is LogicalType.IntType && logical.isSigned && logical.bitWidth == 8 || converted == ConvertedType.INT_8 -> BYTE
                    logical is LogicalType.IntType && logical.isSigned && logical.bitWidth == 16 || converted == ConvertedType.INT_16 -> SHORT
                    logical == LogicalType.DateType || converted == ConvertedType.DATE -> LOCAL_DATE
                    logical is LogicalType.TimeType || converted == ConvertedType.TIME_MILLIS -> LOCAL_TIME
                    else -> INT
                }
                PhysicalType.INT64 -> when {
                    logical is LogicalType.TimestampType -> timestamp(logical.isAdjustedToUTC, logical.unit)
                    converted == ConvertedType.TIMESTAMP_MILLIS -> timestamp(true, TimeUnit.MILLIS)
                    converted == ConvertedType.TIMESTAMP_MICROS -> INSTANT
                    logical is LogicalType.TimeType || converted == ConvertedType.TIME_MICROS -> {
                        val unit = (logical as? LogicalType.TimeType)?.unit ?: TimeUnit.MICROS
                        StoredType("LocalTime", LocalTime::class, physical, logical, converted,
                            load = { LocalTime.fromNanosecondOfDay((it as Long) * if (unit == TimeUnit.MICROS) 1000L else 1L) })
                    }
                    else -> LONG
                }
                // As milliseconds since 1970 by the reader
                PhysicalType.INT96 -> StoredType("Instant", Instant::class, physical, load = { Instant.fromEpochMilliseconds(it as Long) })
                PhysicalType.FLOAT -> FLOAT
                PhysicalType.DOUBLE -> DOUBLE
                PhysicalType.BYTE_ARRAY -> when {
                    ParquetColumn.isText(leaf) -> STRING
                    logical is LogicalType.GeometryType || logical is LogicalType.GeographyType || geometry -> GEOMETRY
                    else -> BYTES
                }
                else -> when (logical) {
                    LogicalType.UuidType -> StoredType("String", String::class, physical, logical, typeLength = leaf.typeLength, load = { uuid(it as ByteArray) })
                    LogicalType.Float16Type -> StoredType("Float", Float::class, physical, logical, typeLength = 2, load = { float16(it as ByteArray) })
                    else -> StoredType("ByteArray", ByteArray::class, physical, typeLength = leaf.typeLength)
                }
            }
        }

        private fun timestamp(utc: Boolean, unit: TimeUnit): StoredType {
            val toInstant: (Long) -> Instant = when (unit) {
                TimeUnit.MILLIS -> { v -> Instant.fromEpochMilliseconds(v) }
                TimeUnit.MICROS -> { v -> instantOfMicros(v) }
                TimeUnit.NANOS -> { v -> Instant.fromEpochSeconds(v.floorDiv(1_000_000_000L), v.mod(1_000_000_000L)) }
            }
            return if (utc) {
                if (unit == TimeUnit.MICROS) INSTANT else StoredType("Instant", Instant::class, PhysicalType.INT64, LogicalType.TimestampType(true, unit), load = { toInstant(it as Long) })
            } else {
                if (unit == TimeUnit.MICROS) LOCAL_DATE_TIME else StoredType("LocalDateTime", LocalDateTime::class, PhysicalType.INT64, LogicalType.TimestampType(false, unit),
                    load = { toInstant(it as Long).toLocalDateTime(TimeZone.UTC) })
            }
        }

        private fun decimal(physical: Int, scale: Int): StoredType {
            var factor = 1.0
            repeat(scale) { factor *= 10.0 }
            return StoredType("Double", Double::class, physical, load = { v ->
                when (v) {
                    is Int -> v / factor
                    is Long -> v / factor
                    is ByteArray -> {
                        // A big-endian two's complement unscaled value
                        var unscaled = 0.0
                        for ((i, b) in v.withIndex()) unscaled = unscaled * 256 + (if (i == 0) b.toInt() else b.toInt() and 0xff)
                        unscaled / factor
                    }
                    else -> null
                }
            })
        }

        private fun uuid(b: ByteArray): String {
            val hex = b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            return if (hex.length == 32) "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}" else hex
        }

        private fun float16(b: ByteArray): Float {
            val bits = (b[0].toInt() and 0xff) or ((b[1].toInt() and 0xff) shl 8)
            val sign = if (bits and 0x8000 != 0) -1f else 1f
            val exponent = (bits ushr 10) and 0x1f
            val fraction = bits and 0x3ff
            return sign * when (exponent) {
                0 -> fraction / 1024f * 2f.pow(-14)
                31 -> if (fraction == 0) Float.POSITIVE_INFINITY else Float.NaN
                else -> (1 + fraction / 1024f) * 2f.pow(exponent - 15)
            }
        }

        private fun Float.pow(n: Int): Float {
            var r = 1f
            repeat(kotlin.math.abs(n)) { r *= this }
            return if (n < 0) 1f / r else r
        }
    }
}

private fun epochMicros(instant: Instant): Long = instant.epochSeconds * 1_000_000L + instant.nanosecondsOfSecond / 1_000

private fun instantOfMicros(micros: Long): Instant = Instant.fromEpochSeconds(micros.floorDiv(1_000_000L), micros.mod(1_000_000L) * 1_000L)
