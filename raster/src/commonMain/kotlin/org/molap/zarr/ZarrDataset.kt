/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.zarr

import org.molap.array.ArrayDataset
import org.molap.array.ArraySlice
import org.molap.array.ArrayVariable
import org.molap.array.CfTime
import org.molap.array.parseCfTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * An array of a dataset with the conventions of xarray and CF: named [dimensions], its values decoded ([read]): the
 * _FillValue and missing_value as NaN, the scale_factor and add_offset applied, and, for a time ([isTime]: units
 * "days since 2000-01-01" in the standard, proleptic Gregorian, Julian, noleap, all_leap or 360_day calendar, or numpy
 * datetime64), the instants ([readTimes]).
 *
 * @author Luc Girardin
 */
class ZarrVariable internal constructor(val array: ZarrArray, override val dimensions: List<String>) : ArrayVariable {
    override val name: String get() = array.name
    /** The attributes of the array. */
    val attributes: JsonObject get() = array.attributes

    override val shape: IntArray get() = array.shape

    override val chunkShape: IntArray get() = array.readShape

    override fun attribute(name: String): String? = (attributes[name] as? JsonPrimitive)?.contentOrNull

    private fun number(key: String): Double? = (attributes[key] as? JsonPrimitive)?.let { it.doubleOrNull ?: fillNumber(it, ZarrDataType(ZarrDataType.Kind.FLOAT, 8)) }

    private val scale = number("scale_factor") ?: 1.0
    private val offset = number("add_offset") ?: 0.0

    /** The values meaning "no value": _FillValue (for Zarr 2 also the fill_value of the array, as xarray reads it) and missing_value. */
    private val missing: DoubleArray = buildList {
        val fill = attributes["_FillValue"] ?: if (array.zarrFormat == 2) array.fillValue else null
        fill?.takeIf { it !is JsonNull }?.let { add(fillNumber(it, array.dataType)) }
        when (val m = attributes["missing_value"]) {
            is JsonArray -> m.forEach { add(fillNumber(it, array.dataType)) }
            is JsonPrimitive -> add(fillNumber(m, array.dataType))
            else -> {}
        }
    }.toDoubleArray()

    /** The time of CF units ("days since 1850-01-01" in its calendar), or null. */
    private val cfTime: CfTime? = parseCfTime(units, attribute("calendar"))

    override val isTime: Boolean get() = array.dataType.kind == ZarrDataType.Kind.DATETIME || cfTime != null

    override val isString: Boolean get() = array.dataType.isString

    /** The numbers of [selection] (all when null), decoded: missing values as NaN, scaled and offset. */
    override suspend fun read(selection: List<ArraySlice>?): DoubleArray {
        val values = array.readDoubles(selection)
        val missing = missing
        val scaled = scale != 1.0 || offset != 0.0
        for (i in values.indices) {
            val v = values[i]
            if (missing.any { it == v || (it.isNaN() && v.isNaN()) }) values[i] = Double.NaN
            else if (scaled) values[i] = v * scale + offset
        }
        return values
    }

    /** The instants of a time ([isTime]), null where missing. */
    override suspend fun readTimes(selection: List<ArraySlice>?): Array<Instant?> {
        val type = array.dataType
        if (type.kind == ZarrDataType.Kind.DATETIME) {
            val values = array.readLongs(selection)
            val nanos = unitNanos(type.unit ?: "ns") * type.unitCount
            return Array(values.size) { i ->
                val v = values[i]
                if (v == Long.MIN_VALUE) null else if (nanos >= 1_000_000L) {
                    Instant.fromEpochMilliseconds(v * (nanos / 1_000_000L))
                } else {
                    val total = v * nanos
                    Instant.fromEpochSeconds(total.floorDiv(1_000_000_000L), total.mod(1_000_000_000L))
                }
            }
        }
        val time = cfTime ?: throw IllegalStateException("$name is not a time")
        val values = read(selection)
        return Array(values.size) { i ->
            val v = values[i]
            if (v.isNaN()) null else Instant.fromEpochMilliseconds(time.epochMillis(v))
        }
    }

    /** The strings of [selection]. */
    override suspend fun readStrings(selection: List<ArraySlice>?): Array<String?> = array.readStrings(selection)

    override fun toString(): String = "$name${dimensions.joinToString(", ", "(", ")")} ${array.dataType}"
}

/**
 * A group read as a dataset of xarray: its arrays are its variables, of named dimensions (the dimension_names of Zarr
 * 3, the _ARRAY_DIMENSIONS of Zarr 2, else dim_0, dim_1...); a 1-D array named as its dimension is the coordinate of
 * that dimension, and those named in the "coordinates" attributes are auxiliary coordinates (the latitudes and
 * longitudes of a curvilinear grid); the others are its [dataVariables].
 *
 * @author Luc Girardin
 */
class ZarrDataset private constructor(val node: ZarrNode, override val variables: List<ZarrVariable>) : ArrayDataset {
    /** The attributes of the group. */
    val attributes: JsonObject get() = node.attributes

    override val title: String? get() = (attributes["title"] as? JsonPrimitive)?.contentOrNull

    /** Closes its store (a zip: the datasets of its other groups too). */
    override fun close() = node.store.close()

    /** The dimensions and their sizes, in the order they first appear. */
    override val dimensions: Map<String, Int> = LinkedHashMap<String, Int>().also { map ->
        for (v in variables) v.dimensions.forEachIndexed { k, d -> if (d !in map) map[d] = v.array.shape[k] }
    }

    /** The coordinate of each dimension that has one. */
    override val coordinates: Map<String, ZarrVariable> =
        variables.filter { it.dimensions.size == 1 && it.dimensions[0] == it.name }.associateBy { it.name }

    /** The coordinates named in the "coordinates" attributes of the variables, which are not dimension coordinates. */
    override val auxiliaryCoordinates: List<ZarrVariable> = run {
        val names = variables.flatMap { v -> (v.attributes["coordinates"] as? JsonPrimitive)?.contentOrNull?.split(' ')?.filter { it.isNotBlank() } ?: emptyList() }.toSet() +
            ((attributes["coordinates"] as? JsonPrimitive)?.contentOrNull?.split(' ')?.filter { it.isNotBlank() } ?: emptyList())
        variables.filter { it.name in names && it.name !in coordinates }
    }

    override operator fun get(name: String): ZarrVariable? = variables.firstOrNull { it.name == name }

    override fun toString(): String = "ZarrDataset(${node.path.ifEmpty { "/" }}: ${dimensions}, ${dataVariables.map { it.name }})"

    companion object {
        /** The dataset of [node]: the arrays of a group, or a single array. */
        fun of(node: ZarrNode): ZarrDataset {
            val arrays = when (node) {
                is ZarrGroup -> node.arrays
                is ZarrArray -> listOf(node)
            }
            return ZarrDataset(node, arrays.map { a ->
                val names = a.dimensionNames
                ZarrVariable(a, List(a.rank) { k -> names?.getOrNull(k) ?: if (arrays.size == 1) "dim_$k" else "${a.name}_dim_$k" })
            })
        }

        /** The dataset at [path] of [store]. */
        suspend fun open(store: ZarrStore, path: String = ""): ZarrDataset = of(Zarr.open(store, path))
    }
}


private fun unitNanos(unit: String): Long = when (unit) {
    "ns" -> 1L
    "us", "μs" -> 1_000L
    "ms" -> 1_000_000L
    "s" -> 1_000_000_000L
    "m" -> 60_000_000_000L
    "h" -> 3_600_000_000_000L
    "D" -> 86_400_000_000_000L
    "W" -> 604_800_000_000_000L
    else -> throw UnsupportedZarrException("datetime64 unit $unit is not supported")
}
