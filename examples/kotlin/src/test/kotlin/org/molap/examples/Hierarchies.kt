/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.examples

import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.filter
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.IntegrityException
import org.molap.network.MissingNodes
import org.molap.network.hierarchy
import org.molap.network.networkOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Hierarchies {
    // tag::data[]
    val staff = dataFrameOf("employee", "manager", "site", "salary")(
        "Ada", null, "Zurich", 200,
        "Bob", "Ada", "Geneva", 120,
        "Cid", "Ada", "Zurich", 110,
        "Dan", "Bob", "Geneva", 90,
        "Eve", "Bob", "Basel", 80,
    )

    val hierarchy = staff.hierarchy(id = "employee", parent = "manager")
    // end::data[]

    @Test
    fun rollUp() {
        // tag::roll-up[]
        val totals = hierarchy.rollUp {                         // each row with all below it
            count("people")
            sum("salary", into = "salaries")
            countDistinct("site", into = "sites")
        }
        // employee  manager  site    salary  people  salaries  sites
        // Ada       null     Zurich     200       5       600      3
        // Bob       Ada      Geneva     120       3       290      2
        // Cid       Ada      Zurich     110       1       110      1
        // Dan       Bob      Geneva      90       1        90      1
        // Eve       Bob      Basel       80       1        80      1

        val below = hierarchy.rollUp(below = true) { mean("salary", into = "average") }     // without the row itself: 100.0 for Ada
        // end::roll-up[]
        assertEquals(listOf<Any?>(5, 3, 1, 1, 1), totals.valuesOf("people"))
        assertEquals(listOf<Any?>(600L, 290L, 110L, 90L, 80L), totals.valuesOf("salaries").map { (it as Number).toLong() })
        assertEquals(listOf<Any?>(3, 2, 1, 1, 1), totals.valuesOf("sites"))
        assertEquals(listOf<Any?>(100.0, 85.0), below.valuesOf("average").take(2))
    }

    @Test
    fun places() {
        // tag::places[]
        val placed = hierarchy.nodes {
            level(into = "level")                               // 0 at the top
            path(into = "path", separator = " / ")
            root(into = "head")
            leaf(into = "leaf")                                 // whether nobody is below
            descendants(into = "below")                         // how many are, at any depth
        }
        // employee  …  level  path             head  leaf   below
        // Ada                0  Ada              Ada   false      4
        // Bob                1  Ada / Bob        Ada   false      2
        // Cid                1  Ada / Cid        Ada   true       0
        // Dan                2  Ada / Bob / Dan  Ada   true       0
        // Eve                2  Ada / Bob / Eve  Ada   true       0

        val direct = placed.filter("level = 1")                 // Bob and Cid
        // end::places[]
        assertEquals(listOf<Any?>(0, 1, 1, 2, 2), placed.valuesOf("level"))
        assertEquals(listOf<Any?>("Ada", "Ada / Bob", "Ada / Cid", "Ada / Bob / Dan", "Ada / Bob / Eve"), placed.valuesOf("path"))
        assertEquals(List<Any?>(5) { "Ada" }, placed.valuesOf("head"))
        assertEquals(listOf<Any?>(false, false, true, true, true), placed.valuesOf("leaf"))
        assertEquals(listOf<Any?>(4, 2, 0, 0, 0), placed.valuesOf("below"))
        assertEquals(listOf<Any?>("Bob", "Cid"), direct.valuesOf("employee"))
    }

    @Test
    fun integrity() {
        // tag::integrity[]
        val part = staff.filter("employee != 'Ada'")
        val missing = assertFailsWith<IntegrityException> { part.hierarchy("employee", "manager") }
        missing.keys                                            // [Ada], who is a manager but not in the table

        part.hierarchy("employee", "manager", missing = MissingNodes.DROP)  // Bob and Cid at the top
        part.hierarchy("employee", "manager", missing = MissingNodes.ADD)   // a row for Ada, with nothing but the name

        val circle = dataFrameOf("employee", "manager")("Bob", "Cid", "Cid", "Bob")
        assertFailsWith<IntegrityException> { circle.hierarchy("employee", "manager") }     // A cycle … Bob → Cid → Bob
        // end::integrity[]
        assertEquals(listOf<Any?>("Ada"), missing.keys)
    }

    @Test
    fun parts() {
        // tag::parts[]
        val parts = dataFrameOf("part", "cost")(
            "bike", 50.0,
            "wheel", 10.0,
            "frame", 80.0,
            "screw", 0.5,
        )
        val uses = dataFrameOf("whole", "part", "pieces")(
            "bike", "wheel", 2,
            "bike", "frame", 1,
            "wheel", "screw", 4,
            "frame", "screw", 10,                               // a screw is a part of the wheel and of the frame
        )
        val list = networkOf(parts, "part", uses, "whole", "part")

        val needed = list.quantities("bike", into = "pieces", quantity = "pieces")
        // part   cost  pieces
        // wheel  10.0     2.0
        // frame  80.0     1.0
        // screw   0.5    18.0                                  // 2 × 4 + 1 × 10

        val costs = list.rollUp(quantity = "pieces") { sum("cost", into = "total") }
        // part   cost  total
        // bike   50.0  159.0
        // wheel  10.0   12.0
        // frame  80.0   85.0
        // screw   0.5    0.5
        // end::parts[]
        assertEquals(listOf<Any?>("wheel", "frame", "screw"), needed.valuesOf("part"))
        assertEquals(listOf<Any?>(2.0, 1.0, 18.0), needed.valuesOf("pieces"))
        assertEquals(listOf<Any?>(159.0, 12.0, 85.0, 0.5), costs.valuesOf("total"))
    }
}
