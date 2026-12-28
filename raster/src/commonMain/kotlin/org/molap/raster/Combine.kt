/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.raster

import org.molap.array.ArraySlice
import org.molap.array.ArrayVariable
import org.molap.array.cStrides
import org.molap.expression.ArithmeticExpression
import org.molap.expression.ColumnExpression
import org.molap.expression.Expression
import org.molap.expression.ExpressionParser
import org.molap.expression.ExpressionVisitor
import org.molap.expression.NumericLiteral
import org.molap.expression.ObjectFunction
import org.molap.expression.ObjectLiteral
import org.molap.expression.Schema
import org.molap.expression.Tuple
import org.molap.expression.TypedNull
import kotlin.math.abs
import kotlin.reflect.KClass
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * An input of [combine]: [raster] with some of its other dimensions at fixed [indices] (a band of a GeoTIFF, a time);
 * those not fixed are dimensions of the result. On another grid than the first input, it is taken onto that grid by
 * [resampling] ([resample]).
 *
 * @author Luc Girardin
 */
class RasterInput(val raster: Raster, val indices: Map<String, Int> = emptyMap(), val resampling: Resampling = Resampling.BILINEAR) {
    init {
        for (d in indices.keys) require(d in raster.others) { "$d is not a dimension of ${raster.variable.name} beside its grid (${raster.others})" }
    }
}

/**
 * A raster computed cell by cell from [inputs] when it is read (a derived raster): at each cell,
 * [operation] of the values of the inputs there, in their order (NaN for a cell without a value), as a variable
 * [name] with [attributes] (units, long_name...). Read by the windows asked for: each input reads the same window of
 * its grid, chunk by chunk as it reads any.
 *
 * The result is on the grid of the first input; an input on another grid (another dataset, another resolution, another
 * coordinate system) is taken onto it by its [RasterInput.resampling] ([resample]). The dimensions of the result beside
 * its grid are those of the inputs not fixed by their indices, in the order they come (the time of a temperature minus a
 * constant); an input without one of them is the same along it, and the inputs having one agree on its size.
 */
suspend fun combine(given: List<RasterInput>, name: String, attributes: Map<String, String> = emptyMap(), operation: (DoubleArray) -> Double): Raster =
    combine(given, name, attributes, operation, null)

/**
 * [combine] with a [kernel]: the same as [operation], over the cells of arrays laid out as the result, which this
 * module's own operations (an expression of arithmetic, [classify]) give so that the cells are computed in parallel
 * and without a call per cell. [operation], given by a caller, is called on one thread, cell by cell.
 */
internal suspend fun combine(given: List<RasterInput>, name: String, attributes: Map<String, String>, operation: (DoubleArray) -> Double, kernel: CellKernel?): Raster {
    require(given.isNotEmpty()) { "No raster to combine" }
    val firstGiven = given.first().raster
    val grid = firstGiven.grid
    // Arrays with more cells than the grid (a longitude repeated at the seam: 0 and 360, kept once in the grid): every
    // input, the first too, taken onto the grid as it is laid out itself (the first and those on its grid as they are,
    // by their nearest cells), so that the windows of all are of the same cells
    val repeated = firstGiven.size(grid.rowDimension) != grid.height || firstGiven.size(grid.columnDimension) != grid.width
    // The inputs on other grids taken onto the grid of the first, their arrays laid out as its
    val inputs = given.map { input ->
        val onGrid = input.raster === firstGiven || sameGrid(grid, input.raster.grid)
        when {
            onGrid && !repeated -> input
            onGrid -> RasterInput(input.raster.resample(grid, Resampling.NEAREST), input.indices, input.resampling)
            else -> RasterInput(input.raster.resample(grid, input.resampling), input.indices, input.resampling)
        }
    }
    val first = inputs.first().raster
    for (input in inputs.drop(1)) check(sameGrid(grid, input.raster.grid)) {
        "${input.raster.variable.name} is not on the grid of ${first.variable.name} once resampled (${input.raster.grid}, ${grid})"
    }
    // The dimensions of the result beside its grid: those of the inputs not fixed, and their coordinates
    val sizes = LinkedHashMap<String, Int>()
    val coordinates = LinkedHashMap<String, ArrayVariable>()
    for (input in inputs) for (d in input.raster.others) {
        if (d in input.indices) continue
        val size = input.raster.size(d)
        val known = sizes.put(d, size)
        require(known == null || known == size) { "$d of ${input.raster.variable.name}: $size, elsewhere $known" }
        val _ = input.raster.dataset.coordinates[d]?.let { coordinates.getOrPut(d) { it } }
    }
    val dimensions = sizes.keys.toList() + listOf(grid.rowDimension, grid.columnDimension)
    val shape = IntArray(dimensions.size) { k -> sizes[dimensions[k]] ?: first.size(dimensions[k]) }
    val chunks = IntArray(dimensions.size) { k ->
        val j = first.variable.dimensions.indexOf(dimensions[k])
        if (j >= 0) first.variable.chunkShape[j] else 1
    }
    val variable = DerivedVariable(name, dimensions, shape, chunks, inputs, attributes, operation, kernel)
    val gridCoordinates = listOfNotNull(first.dataset.coordinates[grid.rowDimension], first.dataset.coordinates[grid.columnDimension])
    val dataset = MemoryArrayDataset(name, gridCoordinates + coordinates.values + variable, first.dataset.crs)
    return Raster.of(dataset, variable) ?: throw IllegalStateException("$name is not on a grid")
}

/**
 * The raster of [expression] (the expression language of molap: `(nir - red) / (nir + red)`, `t2m - 273.15`,
 * `SQRT(u * u + v * v)`, `IF a > 0 THEN a ELSE NULL`) of the [inputs] it names, computed as [combine] does: a value
 * that is not a number (NULL) is NaN. The expression names an input by its key, in brackets when it is not a plain
 * word (`[2m temperature]`).
 */
suspend fun combine(inputs: Map<String, RasterInput>, expression: String, name: String, attributes: Map<String, String> = emptyMap()): Raster {
    val parsed = ExpressionParser.parse(expression)
    val names = inputs.keys.toList()
    val unknown = fieldsOf(parsed).filter { it !in inputs }
    require(unknown.isEmpty()) { "No raster named ${unknown.joinToString()} in $expression (${names.joinToString()})" }
    val tuple = CellTuple(names)
    // Arithmetic straight on the doubles (NaN through it), else the value of each cell (NULL as NaN)
    val numeric = parsed.getType(tuple) in setOf(Double::class, Float::class, Int::class, Long::class) && !hasNull(parsed)
    // Arithmetic of the inputs and of numbers: also over arrays, in parallel
    val kernel = if (numeric) compile(parsed, names, tuple)?.let { ArithmeticKernel(it) } else null
    return combine(names.map { inputs.getValue(it) }, name, mapOf("long_name" to expression) + attributes, { values ->
        tuple.values = values
        if (numeric) parsed.getDouble(tuple) else evaluate(parsed, tuple)
    }, kernel)
}

/**
 * The cells from [from] until [to] of a result computed from the arrays of its inputs laid out as it is: the cell `i`
 * of the result from `inputs[k][bases[k] + i]`, into `out[i]`. Called on several threads at once, for chunks apart.
 *
 * @author Luc Girardin
 */
internal fun interface CellKernel {
    fun run(inputs: Array<DoubleArray>, bases: IntArray, out: DoubleArray, from: Int, to: Int)
}

/** An expression of arithmetic over arrays ([compile]): an input, a number, or an operation of two of them. */
private sealed class Node {
    /** The value of the input [k]. */
    class Input(val k: Int) : Node()
    /** The number [value]. */
    class Constant(val value: Double) : Node()
    /** The [operation] of the values of [left] and [right]. */
    class Operation(val operation: ArithmeticExpression.Operation, val left: Node, val right: Node) : Node()
}

/**
 * [expression] as [Node]s, when it is arithmetic (+, -, *, /) on doubles of the inputs ([names]) and numbers, its parts
 * without input that are not doubles (`1 / 2` of ints) computed once as the expression computes them; else null.
 */
private fun compile(expression: Expression, names: List<String>, tuple: CellTuple): Node? {
    val arithmetic = setOf(ArithmeticExpression.Operation.ADD, ArithmeticExpression.Operation.SUB, ArithmeticExpression.Operation.MUL, ArithmeticExpression.Operation.DIV)
    fun constant(e: Expression): Node? = if (fieldsOf(e).isNotEmpty()) null else
        try { Node.Constant(e.getDouble(tuple)) } catch (e: ArithmeticException) { null }
    fun node(e: Expression): Node? = when {
        e is ColumnExpression -> names.indexOf(e.columnName).takeIf { it >= 0 }?.let { Node.Input(it) }
        e is NumericLiteral -> Node.Constant(e.getDouble(tuple))
        e is ArithmeticExpression && e.getType(tuple) == Double::class && e.operation in arithmetic -> {
            val left = node(e.left)
            val right = node(e.right)
            if (left != null && right != null) Node.Operation(e.operation, left, right) else null
        }
        e.getType(tuple) in setOf(Double::class, Float::class, Int::class, Long::class) -> constant(e)
        else -> null
    }
    return node(expression)
}

/** The kernel of an expression of arithmetic: each node over blocks of cells, into a buffer of its own. */
private class ArithmeticKernel(private val root: Node) : CellKernel {
    private val nodes: List<Node> = ArrayList<Node>().also { list ->
        fun add(n: Node) {
            list += n
            if (n is Node.Operation) { add(n.left); add(n.right) }
        }
        add(root)
    }

    override fun run(inputs: Array<DoubleArray>, bases: IntArray, out: DoubleArray, from: Int, to: Int) {
        val buffers = HashMap<Node, DoubleArray>()
        for (n in nodes) if (n is Node.Operation) buffers[n] = DoubleArray(BLOCK)
        var start = from
        while (start < to) {
            val length = minOf(BLOCK, to - start)
            when (root) {
                is Node.Input -> inputs[root.k].copyInto(out, start, bases[root.k] + start, bases[root.k] + start + length)
                is Node.Constant -> out.fill(root.value, start, start + length)
                is Node.Operation -> evaluate(root, inputs, bases, buffers, start, length).copyInto(out, start, 0, length)
            }
            start += length
        }
    }

    /** The values of [node] at the cells from [start] (of [length]) into its buffer. */
    private fun evaluate(node: Node.Operation, inputs: Array<DoubleArray>, bases: IntArray, buffers: Map<Node, DoubleArray>, start: Int, length: Int): DoubleArray {
        val out = buffers.getValue(node)
        val l = node.left
        val r = node.right
        // Each side: an array and where the cells start in it, or a number
        fun cells(n: Node): DoubleArray? = when (n) {
            is Node.Input -> inputs[n.k]
            is Node.Constant -> null
            is Node.Operation -> evaluate(n, inputs, bases, buffers, start, length)
        }
        fun first(n: Node): Int = if (n is Node.Input) bases[n.k] + start else 0
        fun number(n: Node): Double = if (n is Node.Constant) n.value else 0.0
        val la = cells(l)
        val lo = first(l)
        val lc = number(l)
        val ra = cells(r)
        val ro = first(r)
        val rc = number(r)
        // Each loop a block of its own: compiled for what it does alone, whatever the expressions before it
        when (node.operation) {
            ArithmeticExpression.Operation.ADD -> when {
                la != null && ra != null -> each(out, length) { i -> la[lo + i] + ra[ro + i] }
                la != null -> each(out, length) { i -> la[lo + i] + rc }
                ra != null -> each(out, length) { i -> lc + ra[ro + i] }
                else -> out.fill(lc + rc, 0, length)
            }
            ArithmeticExpression.Operation.SUB -> when {
                la != null && ra != null -> each(out, length) { i -> la[lo + i] - ra[ro + i] }
                la != null -> each(out, length) { i -> la[lo + i] - rc }
                ra != null -> each(out, length) { i -> lc - ra[ro + i] }
                else -> out.fill(lc - rc, 0, length)
            }
            ArithmeticExpression.Operation.MUL -> when {
                la != null && ra != null -> each(out, length) { i -> la[lo + i] * ra[ro + i] }
                la != null -> each(out, length) { i -> la[lo + i] * rc }
                ra != null -> each(out, length) { i -> lc * ra[ro + i] }
                else -> out.fill(lc * rc, 0, length)
            }
            else -> when {
                la != null && ra != null -> each(out, length) { i -> la[lo + i] / ra[ro + i] }
                la != null -> each(out, length) { i -> la[lo + i] / rc }
                ra != null -> each(out, length) { i -> lc / ra[ro + i] }
                else -> out.fill(lc / rc, 0, length)
            }
        }
        return out
    }

    private inline fun each(out: DoubleArray, length: Int, crossinline value: (i: Int) -> Double) =
        inBlocks(0, length) { from, to -> for (i in from until to) out[i] = value(i) }

    companion object {
        /** The cells of a block: its buffers stay in the cache of the core. */
        const val BLOCK = 2048
    }
}

/** The fields [expression] names. */
fun fieldsOf(expression: Expression): Set<String> {
    val fields = LinkedHashSet<String>()
    expression.visit(object : ExpressionVisitor {
        override fun visitExpression(expression: Expression) {
            if (expression is ColumnExpression) fields += expression.columnName
        }
    })
    return fields
}

/** The value of [expression] at a cell, NaN when it is none (NULL, a text, a division the language refuses). */
/** Whether the [expression] names a NULL, or calls a function that can give one: then not computed straight on the doubles. */
private fun hasNull(expression: Expression): Boolean {
    var found = false
    expression.visit(object : ExpressionVisitor {
        override fun visitExpression(expression: Expression) {
            if (expression is TypedNull || expression is ObjectFunction || (expression is ObjectLiteral && expression.value == null)) found = true
        }
    })
    return found
}

private fun evaluate(expression: Expression, tuple: CellTuple): Double = try {
    when (val v = expression.get(tuple)) {
        is Number -> v.toDouble()
        is Boolean -> if (v) 1.0 else 0.0
        else -> Double.NaN
    }
} catch (e: ArithmeticException) {
    Double.NaN
} catch (e: NullPointerException) {
    // arithmetic with a NULL
    Double.NaN
}

/** The values of the inputs at a cell, by their names, as the expressions read fields. */
private class CellTuple(names: List<String>) : Tuple, Schema {
    private val index = names.withIndex().associate { (i, n) -> n to i }
    var values: DoubleArray = DoubleArray(names.size)

    override val schema: Schema get() = this
    override val row: Int get() = -1
    override fun getColumnType(field: String): KClass<*> = Double::class

    override fun get(field: String): Any? = values[index.getValue(field)].takeIf { !it.isNaN() }
    override fun getDouble(field: String): Double = values[index.getValue(field)]
    override fun getFloat(field: String): Float = getDouble(field).toFloat()
}

/** Whether two grids have the same rows and columns (their coordinates within a millionth of a cell). */
private fun sameGrid(a: RasterGrid, b: RasterGrid): Boolean {
    if (a.width != b.width || a.height != b.height || a::class != b::class) return false
    fun same(x: DoubleArray, y: DoubleArray): Boolean {
        val step = if (x.size > 1) abs(x[1] - x[0]) else 1.0
        return x.indices.all { abs(x[it] - y[it]) <= 1e-6 * step }
    }
    // The same cells, and in the same order in their arrays (a window of one is the same window of the other)
    return when (a) {
        is RasterGrid.LonLat -> b is RasterGrid.LonLat && same(a.latitudes, b.latitudes) && same(a.longitudes, b.longitudes)
        is RasterGrid.Projected -> b is RasterGrid.Projected && a.crs.name == b.crs.name && same(a.ys, b.ys) && same(a.xs, b.xs)
    } && a.rowIndex.contentEquals(b.rowIndex) && a.columnIndex.contentEquals(b.columnIndex)
}

/** The variable of [combine]: each read reads the same window of the inputs, then computes cell by cell. */
private class DerivedVariable(
    override val name: String,
    override val dimensions: List<String>,
    override val shape: IntArray,
    override val chunkShape: IntArray,
    private val inputs: List<RasterInput>,
    private val attributes: Map<String, String>,
    private val operation: (DoubleArray) -> Double,
    private val kernel: CellKernel?,
) : ArrayVariable {
    override fun attribute(name: String): String? = attributes[name]
    override val isTime: Boolean get() = false
    override val isString: Boolean get() = false

    override suspend fun read(selection: List<ArraySlice>?): DoubleArray {
        val s = selection ?: shape.map { ArraySlice.all(it) }
        val counts = IntArray(dimensions.size) { s[it].count }
        val n = counts.fold(1) { a, c -> a * c }
        val out = DoubleArray(n)
        if (n == 0) return out
        val rowDimension = dimensions[dimensions.size - 2]
        val columnDimension = dimensions[dimensions.size - 1]
        // Each input: the same window, the array holding its values (in place when held in memory, else as read), where the
        // window starts there and the stride of each dimension of the result there
        val values = ArrayList<DoubleArray>(inputs.size)
        val bases = IntArray(inputs.size)
        val strides = ArrayList<IntArray>(inputs.size)
        for ((i, input) in inputs.withIndex()) {
            val raster = input.raster
            val own = raster.variable.dimensions
            val ownSelection = own.map { d ->
                when (d) {
                    raster.grid.rowDimension -> s[dimensions.indexOf(rowDimension)]
                    raster.grid.columnDimension -> s[dimensions.indexOf(columnDimension)]
                    in input.indices -> ArraySlice.index(input.indices.getValue(d).coerceIn(0, raster.size(d) - 1))
                    else -> s[dimensions.indexOf(d)]
                }
            }
            val memory = raster.variable as? MemoryVariable
            val ownStrides: IntArray
            if (memory != null) {
                // Where the values are: the strides of the whole array, by the steps of the selection
                val whole = cStrides(memory.shape)
                values += memory.values
                bases[i] = own.indices.sumOf { ownSelection[it].start * whole[it] }
                ownStrides = IntArray(own.size) { whole[it] * ownSelection[it].step }
            } else {
                values += raster.variable.read(ownSelection)
                ownStrides = cStrides(IntArray(own.size) { ownSelection[it].count })
            }
            strides += IntArray(dimensions.size) { k ->
                val d = when (dimensions[k]) {
                    rowDimension -> raster.grid.rowDimension
                    columnDimension -> raster.grid.columnDimension
                    else -> dimensions[k]
                }
                val j = own.indexOf(d)
                // Fixed, or not a dimension of the input: the same along it
                if (j < 0 || d in input.indices) 0 else ownStrides[j]
            }
        }
        // Every input laid out as the result (the dimensions of more than one index): cell i of the result at i there
        val outStrides = cStrides(counts)
        val aligned = strides.all { st -> dimensions.indices.all { k -> counts[k] == 1 || st[k] == outStrides[k] } }
        if (aligned) {
            val arrays = values.toTypedArray()
            if (kernel != null) {
                inParallel(n, 65_536) { from, to -> kernel.run(arrays, bases, out, from, to) }
            } else {
                val args = DoubleArray(inputs.size)
                for (i in 0 until n) {
                    for (k in arrays.indices) args[k] = arrays[k][bases[k] + i]
                    out[i] = operation(args)
                }
            }
            return out
        }
        val index = IntArray(dimensions.size)
        val offsets = bases.copyOf()
        val args = DoubleArray(inputs.size)
        for (i in 0 until n) {
            for (k in inputs.indices) args[k] = values[k][offsets[k]]
            out[i] = operation(args)
            // The next cell, the last dimension fastest
            var d = dimensions.size - 1
            while (d >= 0) {
                index[d]++
                for (k in inputs.indices) offsets[k] += strides[k][d]
                if (index[d] < counts[d]) break
                for (k in inputs.indices) offsets[k] -= strides[k][d] * counts[d]
                index[d] = 0
                d--
            }
        }
        return out
    }

    override suspend fun readTimes(selection: List<ArraySlice>?): Array<Instant?> = throw IllegalStateException("$name is not a time")

    override suspend fun readStrings(selection: List<ArraySlice>?): Array<String?> = throw IllegalStateException("$name is not a text")
}
