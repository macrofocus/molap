/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.aggregates.cube.Group
import org.molap.aggregates.cube.InMemoryCube
import org.molap.aggregates.cuboid.Cuboid
import org.molap.dataframe.DataFrame
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.getSum
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Queries made at random from each other (drilled down and up, diced, collapsed, pivoted, a pivot too), dices set on them
 * and values of the data changed, compared with what a naive model reads from the rows.
 */
class RandomQueriesTest {
    private data class Level(val column: Int, val dice: Set<String?>? = null, val collapsed: Boolean = false)

    /** The levels of the groups then, if there are [pivots], one of columns for each: those shown, then those of the pivots below. */
    private class Levels(val all: List<Level>, val pivots: Int) {
        val rows: List<Level> = all.dropLast(pivots)
        val columns: List<Level> = all.takeLast(pivots)
        fun rows(change: (List<Level>) -> List<Level>) = Levels(change(rows) + columns, pivots)
        fun last(change: (Level) -> Level) = rows { it.dropLast(1) + change(it.last()) }
    }

    /** A [query], and what it does to the levels of the one that it is made from. */
    private class Node(val query: Query, private val from: Node?, private val change: (Levels) -> Levels) {
        /** The dice set on the query. */
        var dice: Set<String?>? = null
        val levels: Levels
            get() = change(from?.levels ?: Levels(emptyList(), 0)).let { levels -> dice?.let { dice -> levels.last { it.copy(dice = dice) } } ?: levels }
    }

    private val names = listOf("region", "shop", "item", "kind")

    /** Names of levels too, and null: the columns of a pivot. */
    private val values = listOf("x", "shop", "shop (2)", "null", null)

    private class Model(val cells: List<Array<String?>>, val units: IntArray) {
        private fun value(row: Int, level: Level): Any? = if (level.collapsed) Cuboid.ALL else cells[row][level.column]

        /** The rows that the dices of the [levels] leave, of the group of this [path] in the first of them. */
        private fun rows(levels: List<Level>, path: List<Any?>): List<Int> = cells.indices.filter { row ->
            levels.all { it.dice?.contains(cells[row][it.column]) ?: true } && path.indices.all { value(row, levels[it]) == path[it] }
        }

        fun groups(levels: List<Level>): List<List<Any?>> = levels.indices.fold(listOf(emptyList())) { parents, i ->
            parents.flatMap { parent -> rows(levels.subList(0, i + 1), parent).map { parent + value(it, levels[i]) }.distinct() }
        }

        fun items(levels: Levels): List<Any?> = (levels.rows + levels.columns.first()).let { above ->
            rows(above, emptyList()).map { value(it, above.last()) }.distinct().sortedWith(nullsLast(compareBy { it.toString() }))
        }

        fun sum(levels: Levels, path: List<Any?>): Any? = rows(levels.all, path).let { rows -> if (rows.isEmpty()) null else rows.sumOf { units[it] }.toDouble() }
    }

    @Test
    fun asTheNaiveModel() {
        for (seed in 0 until 400) {
            val random = Random(seed)
            val model = Model(List(1 + random.nextInt(12)) { Array(names.size) { values.random(random) } }, IntArray(12) { random.nextInt(-3, 9) })
            val table = MutableColumnStoreDataFrame(columnStoreOf(
                *Array(names.size) { names[it] to dataColumnOf(String::class, model.cells.map { row -> row[it] }) },
                "units" to dataColumnOf(Int::class, List(model.cells.size) { model.units[it] }),
            ))
            val sum = table.getSum("units")!!
            @Suppress("UNCHECKED_CAST")
            val nodes = mutableListOf(Node(InMemoryCube(table as DataFrame<Any?, Any?, Any?>).query(sum), null) { it })
            fun dice(): Set<String?> = values.filter { random.nextInt(3) > 0 }.toSet()
            repeat(14) {
                val from = if (random.nextInt(3) > 0) nodes.last() else nodes.random(random)
                val query = from.query
                fun add(made: Query, change: (Levels) -> Levels) = nodes.add(Node(made, from, change))
                val drilled = from.levels.rows.isNotEmpty()
                when (random.nextInt(10)) {
                    0, 1, 2 -> names.indices.filter { column -> from.levels.all.none { it.column == column } }.shuffled(random).take(2).let { columns ->
                        add(query.drillDown(*Array(columns.size) { names[columns[it]] })) { levels -> levels.rows { it + columns.map { Level(it) } } }
                    }
                    3 -> if (drilled) add(query.drillUp()) { levels -> levels.rows { it.dropLast(1) } }
                    4 -> if (drilled) dice().let { dice -> add(query.dice(dice)) { levels -> levels.last { it.copy(dice = dice) } } }
                    5 -> if (drilled) add(query.collapse()) { levels -> levels.last { it.copy(collapsed = true) } }
                    6, 7 -> if (drilled) add(query.pivot(sum)) { Levels(it.all, it.pivots + 1) }
                    8 -> if (drilled) dice().let { dice ->
                        query.setDice(dice)
                        from.dice = dice
                    }
                    9 -> {
                        val row = random.nextInt(model.cells.size)
                        val column = random.nextInt(names.size)
                        model.cells[row][column] = values.random(random)
                        table.setValueAt(row, names[column], model.cells[row][column])
                    }
                }
                if (random.nextInt(3) == 0) assertAsModel(model, nodes.random(random), "seed $seed")
            }
            for (node in nodes) assertAsModel(model, node, "seed $seed")
        }
    }

    private fun assertAsModel(model: Model, node: Node, message: String) {
        val levels = node.levels
        val query = node.query
        val groups = model.groups(levels.rows)
        assertEquals(groups, query.groups!!.map { (it as Group).path.toList() }, message)
        val cells: List<List<Any?>> = if (levels.pivots == 0) {
            groups.map { listOf(model.sum(levels, it)) }
        } else {
            val items = model.items(levels)
            groups.map { group -> items.map { model.sum(levels, group + it) } }
        }
        assertEquals(cells, query.groups!!.map { group -> query.aggregations.map { query.getValue(group as Group, it) } }, message)
        // each column of the data frame under a name of its own, the levels under theirs
        @Suppress("UNCHECKED_CAST")
        val df = query.asDataFrame(true) as DataFrame<Any?, Any?, Any?>
        val columns = df.columns().toList()
        assertEquals(df.columnCount, columns.size, message)
        assertEquals<List<Any?>>(levels.rows.map { names[it.column] }, columns.take(levels.rows.size), message)
        assertEquals(groups.zip(cells) { group, values -> group + values }, df.rows().map { row -> columns.map { df.getValueAt(row, it) } }, message)
    }
}
