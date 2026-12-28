/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.sql

import org.molap.graph.Direction
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.dataColumnAt
import org.molap.network.Network
import org.molap.network.NodeMeasures
import org.molap.network.hierarchy
import org.molap.network.networkOf
import org.molap.network.networkOfLinks
import kotlin.reflect.KClass

// The functions that give a table in the FROM of a query: `FROM components(flights, 'from', 'to')`. They are those of
// org.molap.network, their results tables like any other.

/**
 * What an argument of a table function is.
 *
 * @author Luc Girardin
 */
internal enum class ArgumentKind(val description: String) {
    /** A table by its name, or a query in parentheses. */
    TABLE("a table"),

    /** A column of the table given before it, by its name, in single quotes or not. */
    COLUMN("a column"),

    /** A text or a number, as in the column of the keys. */
    KEY("a text in single quotes or a number"),
    TEXT("a text in single quotes"),
    NUMBER("a number"),
    COUNT("a whole number from 1"),
    FLAG("TRUE or FALSE"),
}

/**
 * A parameter of a table function. A column is one [of] the table that the parameter of this name gives.
 *
 * @author Luc Girardin
 */
internal class Parameter(val name: String, val kind: ArgumentKind, val isRequired: Boolean = false, val of: String = "")

/**
 * What is wrong with the value of the [parameter] of a table function.
 *
 * @author Luc Girardin
 */
internal class ArgumentException(val parameter: String, message: String) : IllegalArgumentException(message)

/**
 * The values of the parameters of a table function, of the type of their kind. What is wrong once the result is read, it [fail]s with.
 *
 * @author Luc Girardin
 */
internal class Arguments(private val values: Map<String, Any>, val fail: (String) -> Nothing) {
    @Suppress("UNCHECKED_CAST")
    operator fun <T> get(name: String): T? = values[name] as T?
    fun table(name: String): AnyFrame = checkNotNull(get(name))
    fun column(name: String): String = checkNotNull(get(name))

    /**
     * The key of the node that the parameter [name] tells: a number ([NumberKey]) by its value, whatever its class; a text, also of a
     * key that is written so, such as a date.
     */
    fun key(name: String, network: Network<String>): Any {
        val key: Any = checkNotNull(get(name))
        val exact: Any = if (key is NumberKey) key.text.toLongOrNull() ?: key.text else key
        if (network.graph.nodeOf(exact) >= 0) return exact
        val keys = network.nodes.dataColumnAt(network.key).let { column -> (0 until column.size).mapNotNull { column[it] } }
        val written = key.toString()
        keys.firstOrNull { it.toString() == written && it is Number == key is NumberKey }?.let { return it }
        val text = if (key is NumberKey) decimal(written) else timeText(written)
        val alike = keys.filter {
            when {
                key is NumberKey -> it is Number && (decimal(it.toString()) == text || ((it is Double || it is Float) && it.toDouble() == written.toDouble()))
                it is Boolean -> it.toString().equals(written, ignoreCase = true)
                else -> it !is String && it !is Number && timeText(it.toString()) == text
            }
        }
        if (alike.size == 1) return alike[0]
        val shown = if (key is NumberKey) written else "'$written'"
        if (alike.isNotEmpty()) throw ArgumentException(name, "More than one node $shown: ${alike.take(3).joinToString()}")
        throw ArgumentException(name, "No node $shown" + when {
            keys.none { it.toString() == written } -> keys.firstOrNull()?.takeIf { it !is String && it !is Number }?.let { "; the keys are such as '$it'" } ?: ""
            key is NumberKey -> ", but one with the text '$written': write it in quotes"
            else -> ", but one with the number $written: write it without quotes"
        })
    }

    /** The number written as [text] without zeros at the end: 1.50 is 1.5, and 2.0 is 2. */
    private fun decimal(text: String): String = if ('.' in text && 'e' !in text && 'E' !in text) text.trimEnd('0').trimEnd('.') else text

    /** The [text] of a time with its seconds, so that the ways to write it are the same: 2026-12-28 10:30 and 2026-12-28T10:30:00.000. */
    private fun timeText(text: String): String {
        val (day, time, seconds, fraction, zone, name) = TIME.matchEntire(text)?.destructured ?: return text
        return "$day $time${seconds.ifEmpty { ":00" }}${fraction.trimEnd('0').trimEnd('.')}$zone$name"
    }

    private companion object {
        val TIME = Regex("""(?:(\d{4}-\d\d-\d\d)[T ])?(\d\d:\d\d)(:\d\d)?(\.\d+)?(Z|[+-]\d\d:\d\d)?(\[.+\])?""")
    }
}

/**
 * A key that is a number, as it is written: a Double does not hold every whole number.
 *
 * @author Luc Girardin
 */
internal class NumberKey(val text: String) {
    override fun toString(): String = text
}

/**
 * A function that gives a table: its [parameters], those that are required first and in the order in which they are written, and the
 * columns that it [adds] to those of a table given, that of the parameter [keeps] if there is one, with their classes (null: that of the
 * names or keys of the rows).
 *
 * @author Luc Girardin
 */
internal class TableFunction(val name: String, val parameters: List<Parameter>, val adds: List<Pair<String, KClass<*>?>>, val keeps: String?, val run: (Arguments) -> AnyFrame) {
    /** As it is written: `components(links, 'from', 'to')`. */
    val signature: String
        get() = parameters.joinToString(", ", "$name(", ")") { if (it.isRequired) it.name else "[${it.name} => …]" }

    /** The parameter that the [argument] at the position [k] gives, null if there is none. */
    fun parameter(k: Int, argument: Argument): Parameter? =
        if (argument.name == null) parameters.getOrNull(k)?.takeIf { it.isRequired } else parameters.firstOrNull { it.name.equals(argument.name, ignoreCase = true) }

    companion object {
        /** The functions by their names. */
        val ALL: Map<String, TableFunction> by lazy { all().associateBy { it.name } }

        const val NODE = "node"

        private val DIRECTED = Parameter("directed", ArgumentKind.FLAG)
        private val WEIGHT = Parameter("weight", ArgumentKind.COLUMN, of = "links")
        private val LENGTH = Parameter("length", ArgumentKind.COLUMN, of = "links")
        private val START = Parameter("start", ArgumentKind.KEY, isRequired = true)

        private val LINKS = listOf(
            Parameter("links", ArgumentKind.TABLE, isRequired = true),
            Parameter("from", ArgumentKind.COLUMN, isRequired = true, of = "links"),
            Parameter("to", ArgumentKind.COLUMN, isRequired = true, of = "links"),
        )

        /** The table of the nodes, else they are those of the links. */
        private val NODES = listOf(Parameter("nodes", ArgumentKind.TABLE), Parameter("key", ArgumentKind.COLUMN, of = "nodes"))

        private val ROWS = listOf(
            Parameter("rows", ArgumentKind.TABLE, isRequired = true),
            Parameter("id", ArgumentKind.COLUMN, isRequired = true, of = "rows"),
            Parameter("parent", ArgumentKind.COLUMN, isRequired = true, of = "rows"),
        )

        private fun network(arguments: Arguments): Network<String> {
            val nodes: AnyFrame? = arguments["nodes"]
            val key: String? = arguments["key"]
            require((nodes == null) == (key == null)) { "nodes and key are given together: the table of the nodes and its column with their keys" }
            val directed = arguments["directed"] ?: true
            val links = arguments.table("links")
            return if (nodes == null) networkOfLinks(links, arguments.column("from"), arguments.column("to"), NODE, arguments["weight"], directed)
            else networkOf(nodes, key!!, links, arguments.column("from"), arguments.column("to"), arguments["weight"], directed)
        }

        /** The nodes with columns [adds] beside theirs. */
        private fun ofNodes(name: String, adds: List<Pair<String, KClass<*>?>>, parameters: List<Parameter> = emptyList(), measures: NodeMeasures<String>.(Arguments) -> Unit) =
            TableFunction(name, LINKS + parameters.filter { it.isRequired } + parameters.filter { !it.isRequired } + NODES, adds, "nodes") { arguments ->
                network(arguments).nodes { measures(arguments) }.anyFrame()
            }

        private fun all() = listOf(
            ofNodes("components", listOf("component" to Int::class)) { components("component") },
            ofNodes("strong_components", listOf("component" to Int::class)) { strongComponents("component") },
            ofNodes("degrees", listOf("degree" to Int::class, "in_degree" to Int::class, "out_degree" to Int::class, "neighbors" to Int::class), listOf(DIRECTED)) {
                degree("degree")
                degree("in_degree", Direction.IN)
                degree("out_degree", Direction.OUT)
                neighbors("neighbors")
            },
            ofNodes("distances", listOf("distance" to Double::class), listOf(START, LENGTH, DIRECTED)) { distance(it.key("start", network(it)), "distance", it["length"]) },
            ofNodes("pagerank", listOf("rank" to Double::class), listOf(WEIGHT, DIRECTED, Parameter("damping", ArgumentKind.NUMBER))) { pageRank("rank", damping = it["damping"] ?: 0.85) },
            ofNodes("centrality", listOf("betweenness" to Double::class, "closeness" to Double::class), listOf(LENGTH, DIRECTED, Parameter("samples", ArgumentKind.COUNT))) {
                betweenness("betweenness", it["length"], it["samples"])
                closeness("closeness", it["length"], it["samples"])
            },
            ofNodes("cores", listOf("core" to Int::class)) { cores("core") },
            ofNodes("clustering", listOf("triangles" to Long::class, "clustering" to Double::class)) {
                triangles("triangles")
                clustering("clustering")
            },
            ofNodes("communities", listOf("community" to Int::class), listOf(WEIGHT, Parameter("resolution", ArgumentKind.NUMBER))) { communities("community", resolution = it["resolution"] ?: 1.0) },
            ofNodes("louvain", listOf("community" to Int::class), listOf(WEIGHT)) { louvain("community") },
            ofNodes("topological_order", listOf("position" to Int::class)) { topologicalOrder("position") },
            TableFunction("shortest_path", LINKS + listOf(START, Parameter("end", ArgumentKind.KEY, isRequired = true), LENGTH, DIRECTED), emptyList(), "links") {
                val network = network(it)
                network.shortestPath(it.key("start", network), it.key("end", network), it["length"]).anyFrame()
            },
            TableFunction("quantities", LINKS + listOf(Parameter("of", ArgumentKind.KEY, isRequired = true), Parameter("quantity", ArgumentKind.COLUMN, isRequired = true, of = "links")) + NODES, listOf("quantity" to Double::class), "nodes") {
                val network = network(it)
                network.quantities(it.key("of", network), "quantity", it["quantity"]).anyFrame()
            },
            TableFunction("hierarchy", ROWS + listOf(Parameter("name", ArgumentKind.COLUMN, of = "rows"), Parameter("separator", ArgumentKind.TEXT)), listOf("level" to Int::class, "root" to null, "leaf" to Boolean::class, "descendants" to Int::class, "path" to String::class), "rows") {
                val hierarchy = it.table("rows").hierarchy(it.column("id"), it.column("parent"))
                val measured = hierarchy.nodes {
                    level("level")
                    root("root", it["name"])
                    leaf("leaf")
                    descendants("descendants")
                }
                hierarchy.withPaths(measured, "path", it["name"], it["separator"] ?: "/", it.fail).anyFrame()
            },
            TableFunction("descendants", ROWS + Parameter("include_self", ArgumentKind.FLAG), listOf("ancestor" to null, "descendant" to null, "levels" to Int::class), null) {
                it.table("rows").hierarchy(it.column("id"), it.column("parent")).pairs("ancestor", "descendant", "levels", it["include_self"] ?: false).anyFrame()
            },
        )
    }
}
