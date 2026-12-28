/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import org.molap.dataframe.DataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.add
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.filter
import org.molap.dataframe.groupBy
import org.molap.dataframe.toColumnStore
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * SQL against the same operations called directly, on a million rows: run with MOLAP_SQL_BENCHMARK=1
 * (`MOLAP_SQL_BENCHMARK=1 ./gradlew :molap:jvmTest --tests org.molap.sql.SqlBenchmarkTest`), skipped otherwise.
 */
class SqlBenchmarkTest {
    @Test
    fun groupByOfAMillionRows() {
        if (System.getenv("MOLAP_SQL_BENCHMARK") == null) return
        val n = 1_000_000
        val random = Random(1)
        val categories = List(20) { "category$it" }
        val df = columnStoreOf(
            "category" to dataColumnOf(String::class, List(n) { categories[random.nextInt(categories.size)] }),
            "value" to DoubleColumn(DoubleArray(n) { random.nextDouble() * 100 }),
            "units" to IntColumn(IntArray(n) { random.nextInt(50) }),
        )
        val ctx = SqlContext().register("t", df)
        fun time(label: String, block: () -> DataFrame<*, String, *>): Double {
            repeat(5) { block().toColumnStore() }
            val times = List(9) {
                val start = System.nanoTime()
                block().toColumnStore()
                (System.nanoTime() - start) / 1e6
            }.sorted()
            println("$label: median ${"%.1f".format(times[4])} ms (min ${"%.1f".format(times[0])})")
            return times[4]
        }
        time("SQL    SELECT category, SUM(value), COUNT(*) GROUP BY category") {
            ctx.execute("SELECT category, SUM(value) AS s, COUNT(*) AS n FROM t GROUP BY category")
        }
        time("MOLAP  groupBy(category).aggregate { sum(value); count() }") {
            df.groupBy("category").aggregate { sum("value", "s"); count("n") }
        }
        time("SQL    SELECT category, SUM(value * units), AVG(value) WHERE units > 10 GROUP BY category") {
            ctx.execute("SELECT category, SUM(value * units) AS revenue, AVG(value) AS mean FROM t WHERE units > 10 GROUP BY category")
        }
        time("MOLAP  filter(units > 10).add(value * units).groupBy(category).aggregate { sum; mean }") {
            df.filter("units > 10").add("revenue", "value * units").groupBy("category").aggregate { sum("revenue"); mean("value", "mean") }
        }
        val sql = ctx.execute("SELECT category, SUM(value) AS s FROM t GROUP BY category").toColumnStore()
        val api = df.groupBy("category").aggregate { sum("value", "s") }.toColumnStore()
        assertEquals(api.rowCount, sql.rowCount)
    }
}
