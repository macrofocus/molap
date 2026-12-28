/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.netcdf

import org.molap.array.ArrayDataset
import org.molap.array.ArraySlice
import org.molap.array.ArrayVariable
import org.molap.array.CfTime
import org.molap.array.parseCfTime
import org.molap.geometry.CoordinateSystem
import ucar.ma2.ArrayChar
import ucar.ma2.DataType
import ucar.ma2.Range
import ucar.ma2.Section
import ucar.nc2.Attribute
import ucar.nc2.Group
import ucar.nc2.NetcdfFile
import ucar.nc2.NetcdfFiles
import ucar.nc2.Variable
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A group of a NetCDF file (NetCDF 3, or NetCDF 4 and HDF5) read as a dataset of xarray, on the desktop (NetCDF-Java):
 * its variables of named dimensions, a 1-D variable named as its dimension the coordinate of that dimension, those named
 * in the "coordinates" attributes auxiliary coordinates. Their values are decoded by the conventions of CF as the Zarr
 * datasets decode theirs (and as xarray does): `_FillValue` and `missing_value` as NaN, `scale_factor` and `add_offset`
 * applied, integers unsigned when their type is or `_Unsigned` says so, times of CF units in their calendar. A projected grid has the coordinate system its `grid_mapping` names
 * (`crs_wkt`, `spatial_ref`, or `epsg_code`).
 *
 * The file is read as asked, a window at a time (the chunks of a NetCDF 4 file decoded by NetCDF-Java); a file is read
 * by one thread at a time. It stays open until [close]d (the datasets of its groups share it).
 *
 * @author Luc Girardin
 */
class NetcdfDataset private constructor(private val file: NetcdfFile, val group: Group) : ArrayDataset {
    override val title: String? get() = group.findAttributeString("title", null) ?: file.rootGroup.findAttributeString("title", null)

    override val variables: List<NetcdfVariable> = group.variables
        .filter { it.dataType.isNumeric || it.dataType == DataType.STRING || it.dataType == DataType.CHAR }
        .map { NetcdfVariable(file, it) }

    override val dimensions: Map<String, Int> = LinkedHashMap<String, Int>().also { map ->
        for (v in variables) v.dimensions.forEachIndexed { k, d -> if (d !in map) map[d] = v.shape[k] }
    }

    override val coordinates: Map<String, ArrayVariable> =
        variables.filter { it.dimensions.size == 1 && it.dimensions[0] == it.name }.associateBy { it.name }

    override val auxiliaryCoordinates: List<ArrayVariable> = run {
        val names = variables.flatMap { v -> v.attribute("coordinates")?.split(' ')?.filter { it.isNotBlank() } ?: emptyList() }.toSet()
        variables.filter { it.name in names && it.name !in coordinates }
    }

    /** The coordinate system of the `grid_mapping` of its variables, null without one (or one not known). */
    override val crs: CoordinateSystem? = run {
        val mapping = variables.firstNotNullOfOrNull { it.attribute("grid_mapping") }?.let { group.findVariableLocal(it.trim()) } ?: return@run null
        val definitions = listOfNotNull(
            mapping.findAttributeString("crs_wkt", null),
            mapping.findAttributeString("spatial_ref", null),
            mapping.findAttribute("epsg_code")?.let { a -> (a.stringValue ?: a.numericValue?.toString())?.let { if (it.contains(':')) it else "EPSG:${it.substringBefore('.')}" } },
        )
        definitions.firstNotNullOfOrNull { runCatching { CoordinateSystem.of(it) }.getOrNull() }
    }

    /** Closes its file (the datasets of its other groups too). */
    override fun close() {
        synchronized(file) { file.close() }
    }

    override fun toString(): String = "NetcdfDataset(${file.location}${if (group.isRoot) "" else ", " + group.fullName})"

    companion object {
        /** The extensions of the NetCDF files. */
        val EXTENSIONS: List<String> = listOf("nc", "nc4", "netcdf", "cdf", "h5", "hdf5")

        /** Whether [location] names a NetCDF file, by its extension. */
        fun isNetcdf(location: String): Boolean = location.substringBefore('#').substringBefore('?').substringAfterLast('.').lowercase() in EXTENSIONS

        /**
         * The groups of the NetCDF file at [location] (a path, or an address of a web server answering range requests),
         * by their full names ("" for the root), each as a dataset: their metadata read, not their values.
         */
        fun open(location: String): Map<String, NetcdfDataset> {
            val file = NetcdfFiles.open(location)
            try {
                val result = LinkedHashMap<String, NetcdfDataset>()
                fun add(group: Group) {
                    result[if (group.isRoot) "" else group.fullName] = NetcdfDataset(file, group)
                    group.groups.forEach { add(it) }
                }
                add(file.rootGroup)
                return result
            } catch (e: Throwable) {
                file.close()
                throw e
            }
        }
    }
}

/**
 * A variable of a NetCDF file ([NetcdfDataset]), its values decoded as the conventions of CF say. A variable of
 * characters (NetCDF 3 texts) is read as texts over its dimensions but the last (their characters).
 *
 * @author Luc Girardin
 */
class NetcdfVariable internal constructor(private val file: NetcdfFile, private val variable: Variable) : ArrayVariable {
    override val name: String get() = variable.shortName

    /** A variable of characters: its last dimension is that of the characters of its texts. */
    private val characters = variable.dataType == DataType.CHAR && variable.rank >= 1

    override val dimensions: List<String> = variable.dimensions.withIndex().map { (k, d) -> d.shortName ?: "dim_$k" }.let { if (characters) it.dropLast(1) else it }

    override val shape: IntArray = variable.shape.let { if (characters) it.copyOf(it.size - 1) else it }

    /**
     * What is read and decoded at once: the chunks of a NetCDF 4 variable (`_ChunkSizes`), else rows of its grid (its
     * last two dimensions, at most 512 each, the others one at a time).
     */
    override val chunkShape: IntArray = run {
        val chunks = variable.findAttribute("_ChunkSizes")?.let { a -> IntArray(a.length) { a.getNumericValue(it)!!.toInt() } }
        if (chunks != null && chunks.size == shape.size) chunks
        else IntArray(shape.size) { k -> if (k >= shape.size - 2) minOf(shape[k], 512).coerceAtLeast(1) else 1 }
    }

    override fun attribute(name: String): String? = variable.findAttribute(name)?.let { a -> a.stringValue ?: a.numericValue?.toString() }

    private fun number(a: Attribute?): Double? = a?.numericValue?.toDouble()

    private val scale = number(variable.findAttribute("scale_factor")) ?: 1.0
    private val offset = number(variable.findAttribute("add_offset")) ?: 0.0

    /**
     * Integers read as unsigned, as xarray reads them: of an unsigned type (NetCDF 4), or marked `_Unsigned = "true"`
     * (NetCDF 3, which has none: 128 to 255 stored as negative bytes).
     */
    private val unsigned: Boolean = variable.dataType.isIntegral &&
        (variable.dataType.isUnsigned || attribute("_Unsigned")?.trim().equals("true", ignoreCase = true))

    /** What a negative number read is short of its unsigned value (2 to the power of the bits of the type). */
    private fun wrap(bytes: Int): Double = when (bytes) {
        1 -> 256.0
        2 -> 65_536.0
        4 -> 4_294_967_296.0
        else -> 0.0
    }

    private val wrapValues = wrap(variable.dataType.size)

    /**
     * The values meaning "no value": `_FillValue` and `missing_value` (as xarray masks them), unsigned as the values
     * are (NetCDF-Java gives the numbers of unsigned attributes signed).
     */
    private val missing: DoubleArray = buildList {
        for (key in listOf("_FillValue", "missing_value")) {
            val a = variable.findAttribute(key) ?: continue
            if (a.isString) continue
            for (i in 0 until a.length) a.getNumericValue(i)?.let { n ->
                val v = n.toDouble()
                add(if (unsigned && a.dataType.isIntegral && v < 0) v + wrap(a.dataType.size) else v)
            }
        }
    }.toDoubleArray()

    /** The time of CF units ("hours since 1900-01-01" in its calendar), or null. */
    private val cfTime: CfTime? = parseCfTime(units, attribute("calendar"))

    override val isTime: Boolean get() = cfTime != null && variable.dataType.isNumeric

    override val isString: Boolean get() = variable.dataType == DataType.STRING || characters

    /** The section of NetCDF-Java of [selection] (all when null), with the dimension of the characters whole. */
    private fun section(selection: List<ArraySlice>?): Section {
        val s = selection ?: shape.map { ArraySlice.all(it) }
        require(s.size == shape.size) { "A selection of ${s.size} dimensions of $name (${shape.size})" }
        val ranges = ArrayList<Range>()
        for (slice in s) ranges += if (slice.count == 0) Range.EMPTY else Range(slice.start, slice.start + (slice.count - 1) * slice.step, slice.step)
        if (characters) ranges += Range(0, variable.shape.last() - 1)
        return Section(ranges as MutableList<Range>)
    }

    /** The numbers of [selection] (all when null) in C order, decoded: missing values as NaN, scaled and offset. */
    override suspend fun read(selection: List<ArraySlice>?): DoubleArray {
        val section = section(selection)
        if (section.computeSize() == 0L) return DoubleArray(0)
        val array = synchronized(file) { variable.read(section) }
        val values = DoubleArray(array.size.toInt())
        val iterator = array.indexIterator
        val missing = missing
        val scaled = scale != 1.0 || offset != 0.0
        var i = 0
        val unsigned = unsigned
        while (iterator.hasNext()) {
            var v = iterator.getDoubleNext()
            if (unsigned && v < 0) v += wrapValues
            values[i++] = when {
                missing.any { it == v || (it.isNaN() && v.isNaN()) } -> Double.NaN
                scaled -> v * scale + offset
                else -> v
            }
        }
        return values
    }

    /** The instants of a time ([isTime]), null where missing. */
    override suspend fun readTimes(selection: List<ArraySlice>?): Array<Instant?> {
        val time = cfTime ?: throw IllegalStateException("$name is not a time")
        val values = read(selection)
        return Array(values.size) { i -> values[i].takeIf { !it.isNaN() }?.let { Instant.fromEpochMilliseconds(time.epochMillis(it)) } }
    }

    /** The texts of [selection]: of a variable of texts, or of characters (each without its padding). */
    override suspend fun readStrings(selection: List<ArraySlice>?): Array<String?> {
        val section = section(selection)
        val array = synchronized(file) { variable.read(section) }
        if (array is ArrayChar) {
            val strings = array.make1DStringArray()
            return Array(strings.size.toInt()) { (strings.getObject(it) as String?)?.trimEnd('\u0000') }
        }
        return Array(array.size.toInt()) { array.getObject(it) as String? }
    }

    override fun toString(): String = "$name${dimensions.joinToString(", ", "(", ")")} ${variable.dataType}"
}
