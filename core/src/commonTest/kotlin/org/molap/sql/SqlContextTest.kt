/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.Column
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.ListDataFrame
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.filter
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import org.molap.json.readJson

class SqlContextTest {
    private val sales = dataFrameOf("id", "city", "product", "price", "quantity")(
        1, "Zurich", "apple", 1.5, 10,
        2, "Zurich", "pear", 2.0, 4,
        3, "Bern", "apple", 1.2, 7,
        4, "Geneva", "pear", 2.5, null,
        5, "Bern", "pear", 2.1, 3,
        6, "Zurich", "apple", 1.6, 5,
    )

    private val cities = dataFrameOf("name", "country", "population")(
        "Zurich", "CH", 400,
        "Bern", "CH", 130,
        "Paris", "FR", 2100,
    )

    private val ctx = SqlContext().register("sales", sales).register("cities", cities)

    private fun rows(df: DataFrame<Int, String, Any?>): List<List<Any?>> =
        (0 until df.rowCount).map { r -> df.columns().map { c -> df.getValueAt(df.getRowKey(r), c) } }

    private fun same(expected: Any?, actual: Any?): Boolean = when {
        expected is Number && actual is Number -> {
            val e = expected.toDouble()
            val a = actual.toDouble()
            e == a || abs(e - a) <= 1e-9 * maxOf(1.0, abs(e))
        }
        else -> expected == actual
    }

    private fun check(query: String, vararg expected: List<Any?>, columns: List<String>? = null) {
        val result = ctx.execute(query)
        val actual = rows(result)
        if (columns != null) assertEquals(columns, result.columns().toList(), query)
        val ok = actual.size == expected.size && expected.indices.all { r ->
            expected[r].size == actual[r].size && expected[r].indices.all { c -> same(expected[r][c], actual[r][c]) }
        }
        if (!ok) fail("$query\nexpected ${expected.toList()}\nbut was  $actual")
    }

    private fun failsAt(query: String, fragment: String, at: String? = null) {
        val e = assertFailsWith<SqlException>(query) { ctx.execute(query).let { rows(it) } }
        assertTrue(e.message!!.contains(fragment, ignoreCase = true), "\"${e.message}\" should say \"$fragment\"")
        if (at != null) assertEquals(query.indexOf(at), e.position, "position of the error in $query: ${e.message}")
    }

    @Test
    fun deepNesting() {
        val context = SqlContext().register("t", dataFrameOf("x")(1, 2))
        fun nested(depth: Int) = listOf(
            "SELECT x FROM t WHERE ${"(".repeat(depth)}x > 1${")".repeat(depth)}",
            "SELECT x FROM ${"(SELECT x FROM ".repeat(depth)}t WHERE x > 1${")".repeat(depth)}",
        )
        for (query in nested(100)) assertEquals(1, context.execute(query).rowCount)
        for (query in nested(50_000)) assertTrue(assertFailsWith<SqlException> { context.execute(query) }.message!!.contains("Nested"))
    }

    @Test
    fun keywordColumnsQuoted() {
        val events = dataFrameOf("when", "x")(1, 4, 2, 5, 3, 6)
        val context = SqlContext().register("events", events)
        val e = assertFailsWith<SqlException> { context.execute("SELECT when FROM events") }
        assertTrue(e.message!!.contains("quote") && e.message!!.contains("\"when\""), e.message)
        assertEquals(7, e.position)
        assertEquals(2, context.execute("SELECT x FROM events WHERE \"when\" > 1").rowCount)
    }

    @Test
    fun selectAll() {
        val result = ctx.execute("SELECT * FROM sales")
        assertEquals(listOf("id", "city", "product", "price", "quantity"), result.columns().toList())
        assertEquals(6, result.rowCount)
        check("select * from sales s where s.id = 4", listOf(4, "Geneva", "pear", 2.5, null))
    }

    @Test
    fun computedColumnsFilterAndOrder() {
        check(
            "SELECT city, price * quantity AS revenue FROM sales WHERE quantity > 4 ORDER BY revenue DESC",
            listOf("Zurich", 15.0), listOf("Bern", 8.4), listOf("Zurich", 8.0),
            columns = listOf("city", "revenue"),
        )
        // an ORDER BY of a column not selected, by position, NULLS FIRST
        check("SELECT id FROM sales ORDER BY price", listOf(3), listOf(1), listOf(6), listOf(2), listOf(5), listOf(4))
        check("SELECT id, quantity FROM sales ORDER BY 2 NULLS FIRST, id", listOf(4, null), listOf(5, 3), listOf(2, 4), listOf(6, 5), listOf(3, 7), listOf(1, 10))
        check("SELECT id FROM sales ORDER BY quantity DESC", listOf(1), listOf(3), listOf(6), listOf(2), listOf(5), listOf(4))
        check("SELECT id FROM sales ORDER BY city DESC, price ASC LIMIT 3", listOf(1), listOf(6), listOf(2))
    }

    @Test
    fun groupBy() {
        check(
            "SELECT city, COUNT(*) AS n, SUM(quantity) AS units, AVG(price) AS avg_price FROM sales GROUP BY city ORDER BY city",
            listOf("Bern", 2, 10, 1.65), listOf("Geneva", 1, null, 2.5), listOf("Zurich", 3, 19, 1.7),
            columns = listOf("city", "n", "units", "avg_price"),
        )
        // the groups in the order they first appear without ORDER BY
        check("SELECT city, COUNT(DISTINCT product) FROM sales GROUP BY city", listOf("Zurich", 2), listOf("Bern", 2), listOf("Geneva", 1))
        check("SELECT product, SUM(price * quantity) AS revenue FROM sales GROUP BY product ORDER BY product", listOf("apple", 31.4), listOf("pear", 14.3))
        check(
            "SELECT city, SUM(quantity) * 1.0 / COUNT(*) AS per_row FROM sales GROUP BY city ORDER BY 1",
            listOf("Bern", 5.0), listOf("Geneva", null), listOf("Zurich", 19.0 / 3),
        )
        // GROUP BY expressions, aliases and positions
        check("SELECT price > 2 AS dear, COUNT(*) FROM sales GROUP BY price > 2 ORDER BY dear", listOf(false, 4), listOf(true, 2))
        check("SELECT price > 2 AS dear, COUNT(*) FROM sales GROUP BY dear ORDER BY 1", listOf(false, 4), listOf(true, 2))
        check("SELECT UPPER(city) AS c, COUNT(*) AS n FROM sales GROUP BY 1 ORDER BY n DESC", listOf("ZURICH", 3), listOf("BERN", 2), listOf("GENEVA", 1))
        check("SELECT LOWER(city) || '!', MAX(price) FROM sales GROUP BY LOWER(city) ORDER BY 2", listOf("zurich!", 2.0), listOf("bern!", 2.1), listOf("geneva!", 2.5))
        check("SELECT city, product, COUNT(*) FROM sales GROUP BY city, product ORDER BY city, product",
            listOf("Bern", "apple", 1), listOf("Bern", "pear", 1), listOf("Geneva", "pear", 1), listOf("Zurich", "apple", 2), listOf("Zurich", "pear", 1))
        // ORDER BY an aggregate not selected, and a key not selected
        check("SELECT city FROM sales GROUP BY city ORDER BY SUM(price) DESC", listOf("Zurich"), listOf("Bern"), listOf("Geneva"))
        check("SELECT COUNT(*) FROM sales GROUP BY city ORDER BY city", listOf(2), listOf(1), listOf(3))
    }

    @Test
    fun having() {
        check("SELECT city, SUM(quantity) AS units FROM sales GROUP BY city HAVING SUM(quantity) > 10", listOf("Zurich", 19))
        check("SELECT city, SUM(quantity) AS units FROM sales GROUP BY city HAVING units >= 10", listOf("Zurich", 19), listOf("Bern", 10))
        check("SELECT city FROM sales GROUP BY city HAVING COUNT(*) = 1", listOf("Geneva"))
    }

    @Test
    fun globalAggregates() {
        check("SELECT COUNT(*), COUNT(quantity), SUM(price), MIN(price), MAX(price), MIN(city), MAX(city) FROM sales", listOf(6, 5, 10.9, 1.2, 2.5, "Bern", "Zurich"))
        // one row even over no row: counts 0, the others null
        check("SELECT COUNT(*), SUM(price), AVG(price), MAX(city), MEDIAN(price) FROM sales WHERE price > 100", listOf(0, null, null, null, null))
        check("SELECT MEDIAN(price), PERCENTILE_CONT(0.25) WITHIN GROUP (ORDER BY price), QUANTILE(price, 0.25), QUANTILE_CONT(price, 1) FROM sales", listOf(1.8, 1.525, 1.525, 2.5))
        check("SELECT PERCENTILE_CONT(0.25) WITHIN GROUP (ORDER BY price DESC) FROM sales", listOf(2.075))
        val prices = listOf(1.5, 2.0, 1.2, 2.5, 2.1, 1.6)
        val mean = prices.average()
        val squares = prices.sumOf { (it - mean) * (it - mean) }
        check(
            "SELECT STDDEV(price), STDDEV_POP(price), VARIANCE(price), VAR_POP(price), STD(price) FROM sales",
            listOf(sqrt(squares / 5), sqrt(squares / 6), squares / 5, squares / 6, sqrt(squares / 5)),
        )
        check("SELECT city, STDDEV(price) FROM sales GROUP BY city ORDER BY city", listOf("Bern", sqrt(0.405)), listOf("Geneva", null), listOf("Zurich", sqrt(((1.5 - 1.7) * (1.5 - 1.7) + 0.09 + 0.01) / 2)))
        check("SELECT FIRST(product), LAST(product), ANY_VALUE(city) FROM sales", listOf("apple", "apple", "Zurich"))
        check("SELECT ROUND(AVG(price), 2) AS p, COUNT(*) + 1 FROM sales", listOf(1.82, 7))
        check("SELECT SUM(quantity) FROM sales", listOf(29))
    }

    @Test
    fun rowFunctionsOfTheSameNames() {
        // SUM, MIN and MAX of several arguments are those of a row
        check("SELECT MAX(price, quantity), MIN(price, quantity), SUM(price, quantity) FROM sales WHERE id = 3", listOf(7.0, 1.2, 8.2))
        check("SELECT GREATEST(price, 2), LEAST(price, 2) FROM sales WHERE id = 1", listOf(2.0, 1.5))
    }

    @Test
    fun joins() {
        check("SELECT s.id, c.country FROM sales s JOIN cities c ON s.city = c.name ORDER BY s.id",
            listOf(1, "CH"), listOf(2, "CH"), listOf(3, "CH"), listOf(5, "CH"), listOf(6, "CH"))
        check("SELECT s.id, c.country, c.name, s.city FROM sales s LEFT JOIN cities c ON s.city = c.name WHERE s.id >= 4 ORDER BY s.id",
            listOf(4, null, null, "Geneva"), listOf(5, "CH", "Bern", "Bern"), listOf(6, "CH", "Zurich", "Zurich"))
        check("SELECT s.id, c.name, s.city FROM sales s RIGHT JOIN cities c ON s.city = c.name ORDER BY c.name, s.id",
            listOf(3, "Bern", "Bern"), listOf(5, "Bern", "Bern"), listOf(null, "Paris", null), listOf(1, "Zurich", "Zurich"), listOf(2, "Zurich", "Zurich"), listOf(6, "Zurich", "Zurich"))
        check("SELECT COALESCE(s.city, c.name) AS city, COUNT(s.id) AS n, COUNT(c.name) AS m FROM sales s FULL OUTER JOIN cities c ON c.name = s.city GROUP BY 1 ORDER BY 1",
            listOf("Bern", 2, 2), listOf("Geneva", 1, 0), listOf("Paris", 0, 1), listOf("Zurich", 3, 3))
        check("SELECT c.country, SUM(s.price * s.quantity) AS revenue FROM sales AS s INNER JOIN cities AS c ON s.city = c.name GROUP BY c.country", listOf("CH", 45.7))
        // the conditions of an inner join other than equalities filter its pairs
        check("SELECT COUNT(*) FROM sales s JOIN cities c ON s.city = c.name AND s.price > 1.5", listOf(3))
        check("SELECT COUNT(*) FROM sales CROSS JOIN cities", listOf(18))
        check("SELECT COUNT(*) FROM sales, cities WHERE city = name", listOf(5))
        // USING: the column merged once in *
        val using = ctx.execute("SELECT * FROM sales JOIN (SELECT name AS city, country FROM cities) AS c USING (city) ORDER BY id")
        assertEquals(listOf("id", "city", "product", "price", "quantity", "country"), using.columns().toList())
        assertEquals(5, using.rowCount)
        check("SELECT city, c.country FROM sales FULL JOIN (SELECT name AS city, country FROM cities) c USING (city) WHERE id IS NULL OR id = 4 ORDER BY city",
            listOf("Geneva", null), listOf("Paris", "FR"))
        // a join on expressions, and of the same table twice
        check("SELECT a.id, b.id FROM sales a JOIN sales b ON a.id + 1 = b.id WHERE a.city = b.city ORDER BY a.id", listOf(1, 2))
        // AND binds tighter than OR
        check("SELECT COUNT(*) FROM sales s JOIN cities c ON s.city = c.name AND s.price > 1.9 OR s.id = 1", listOf(5))
        // the same column names on both sides: * keeps both, renamed
        val self = ctx.execute("SELECT * FROM cities a JOIN cities b ON a.name = b.name")
        assertEquals(listOf("name", "country", "population", "name_1", "country_1", "population_1"), self.columns().toList())
    }

    @Test
    fun distinctLimitOffset() {
        check("SELECT DISTINCT city FROM sales ORDER BY city", listOf("Bern"), listOf("Geneva"), listOf("Zurich"))
        check("SELECT DISTINCT city, product FROM sales ORDER BY 1 DESC, 2", listOf("Zurich", "apple"), listOf("Zurich", "pear"), listOf("Geneva", "pear"), listOf("Bern", "apple"), listOf("Bern", "pear"))
        check("SELECT id FROM sales ORDER BY id DESC LIMIT 2 OFFSET 1", listOf(5), listOf(4))
        check("SELECT id FROM sales LIMIT 2", listOf(1), listOf(2))
        check("SELECT id FROM sales OFFSET 5", listOf(6))
    }

    @Test
    fun setOperations() {
        check("SELECT city FROM sales WHERE id < 3 UNION ALL SELECT name FROM cities", listOf("Zurich"), listOf("Zurich"), listOf("Zurich"), listOf("Bern"), listOf("Paris"))
        check("SELECT city FROM sales UNION SELECT name FROM cities ORDER BY 1", listOf("Bern"), listOf("Geneva"), listOf("Paris"), listOf("Zurich"))
        check("SELECT name FROM cities EXCEPT SELECT city FROM sales", listOf("Paris"))
        check("SELECT name FROM cities INTERSECT SELECT city FROM sales", listOf("Zurich"), listOf("Bern"))
        check("(SELECT id, city FROM sales ORDER BY id DESC LIMIT 1) UNION ALL (SELECT population, name FROM cities ORDER BY population LIMIT 1) ORDER BY id", listOf(6, "Zurich"), listOf(130, "Bern"))
        failsAt("SELECT id, city FROM sales UNION ALL SELECT name FROM cities", "must have 2 columns")
    }

    @Test
    fun subqueriesAndCtes() {
        check("SELECT city, units FROM (SELECT city, SUM(quantity) AS units FROM sales GROUP BY city) AS t WHERE units > 5 ORDER BY units",
            listOf("Bern", 10), listOf("Zurich", 19))
        check("WITH t AS (SELECT city, SUM(quantity) AS units FROM sales GROUP BY city) SELECT MAX(units) AS most FROM t", listOf(19))
        check("""
            WITH big AS (SELECT * FROM sales WHERE quantity >= 5),
                 per_city (town, n) AS (SELECT city, COUNT(*) FROM big GROUP BY city)
            SELECT p.town, p.n, c.country FROM per_city p LEFT JOIN cities c ON p.town = c.name ORDER BY p.town
            """.trimIndent(), listOf("Bern", 1, "CH"), listOf("Zurich", 2, "CH"))
    }

    @Test
    fun expressions() {
        check("SELECT id FROM sales WHERE city IN ('Bern', 'Geneva') AND quantity IS NULL", listOf(4))
        check("SELECT id FROM sales WHERE price BETWEEN 1.5 AND 2.0 ORDER BY id", listOf(1), listOf(2), listOf(6))
        check("SELECT id FROM sales WHERE product LIKE 'ap%' AND NOT city = 'Bern'", listOf(1), listOf(6))
        check("SELECT id FROM sales WHERE NOT price BETWEEN 1.5 AND 2.1 AND NOT (city = 'Zurich' OR price > 2.4)", listOf(3))
        check("SELECT id FROM sales WHERE city NOT IN ('Zurich') AND quantity IS NOT NULL", listOf(3), listOf(5))
        check(
            "SELECT id, CASE WHEN quantity >= 5 THEN 'big' WHEN quantity IS NULL THEN 'none' ELSE 'small' END AS size FROM sales ORDER BY id",
            listOf(1, "big"), listOf(2, "small"), listOf(3, "big"), listOf(4, "none"), listOf(5, "small"), listOf(6, "big"),
        )
        check("SELECT city || '-' || product AS label, \"price\", [quantity] FROM sales AS s WHERE s.id = 1", listOf("Zurich-apple", 1.5, 10))
        check("SELECT 1 + 2 AS x, 'a' || 'b', 3000000000 + 1, 7 / 2, 7.0 / 2", listOf(3, "ab", 3000000001L, 3, 3.5))
        check("SELECT CAST(quantity AS VARCHAR), CAST(quantity AS DOUBLE) / 4, COALESCE(quantity, 0) FROM sales WHERE id >= 4 ORDER BY id LIMIT 2", listOf(null, null, 0), listOf("3", 0.75, 3))
        check("SELECT id FROM sales WHERE LENGTH(city) = 4 AND SUBSTR(product, 1, 2) = 'pe'", listOf(5))
        check("SELECT SUBSTRING(city, 2), SUBSTRING(city, 2, 3), STRPOS(city, 'ri'), POSITION('ri' IN city), INSTR(city, 'x') FROM sales WHERE id = 1", listOf("urich", "uri", 3, 3, 0))
        check("SELECT p FROM (SELECT price AS p FROM sales) WHERE p > 2.2", listOf(2.5))
        // comments, quotes in strings, lower-case words
        check("select id -- the key\n from sales /* all */ where city = 'Zurich' and product <> 'it''s' order by id desc limit 1", listOf(6))
    }

    /** The results of DuckDB 2.0 and SQLite 3.53. */
    @Test
    fun roundAndReplace() {
        val values = dataFrameOf("x", "s")(
            -2.5, "a.b",
            2.5, "axb",
            -0.4, "c+d",
            1e19, "",
            Double.NaN, "a.b.",
            null, null,
        )
        val context = SqlContext().register("t", values)
        fun column(expression: String): List<Any?> = rows(context.execute("SELECT $expression FROM t")).map { it.single() }
        assertEquals(listOf<Any?>(-3.0, 3.0, 0.0, 1e19, Double.NaN, null), column("ROUND(x)"))
        assertEquals(listOf<Any?>(-1.3, 1.3, -0.2, 5e18, Double.NaN, null), column("ROUND(x / 2, 1)"))
        assertEquals(listOf<Any?>("a-b", "axb", "c+d", "", "a-b-", null), column("REPLACE(s, '.', '-')"))
        assertEquals(listOf<Any?>("a.b", "axb", "c-d", "", "a.b.", null), column("REPLACE(s, '+', '-')"))
        assertEquals(listOf<Any?>("a.b", "axb", "c+d", "", "a.b.", null), column("REPLACE(s, '', '-')"))
        check("SELECT ROUND(-2.345, 2), ROUND(2.345, 2), ROUND(-1250, -2), ROUND(1e18, 2), ROUND(-2.5 - 1)", listOf(-2.35, 2.35, -1300, 1e18, -4))
        check("SELECT city, ROUND(SUM(-0.5), 0) AS r FROM sales GROUP BY city ORDER BY city", listOf("Bern", -1), listOf("Geneva", -1), listOf("Zurich", -2))
        assertFailsWith<SqlException> { context.execute("SELECT ROUND(x, 1, 2) FROM t") }
        // the function named as it was written
        assertTrue("ROUND requires" in assertFailsWith<SqlException> { context.execute("SELECT ROUND() FROM t") }.message!!)
    }

    @Test
    fun logicOfThreeValues() {
        // null OR true is true, NOT null is null, a CASE whose condition is null goes on
        check("SELECT id FROM sales WHERE quantity > 5 OR city = 'Geneva' ORDER BY id", listOf(1), listOf(3), listOf(4))
        check("SELECT id FROM sales WHERE NOT (quantity > 5) ORDER BY id", listOf(2), listOf(5), listOf(6))
        check("SELECT id FROM sales WHERE NOT (quantity > 5 OR city = 'Bern') ORDER BY id", listOf(2), listOf(6))
        check("SELECT id FROM sales WHERE (quantity > 5 AND price > 1.4) OR (city = 'Geneva' AND price > 2) ORDER BY id", listOf(1), listOf(4))
        check("SELECT id, CASE quantity WHEN 10 THEN 'ten' WHEN 4 THEN 'four' ELSE 'other' END FROM sales WHERE id <= 4 ORDER BY id",
            listOf(1, "ten"), listOf(2, "four"), listOf(3, "other"), listOf(4, "other"))
        check("SELECT city FROM sales GROUP BY city HAVING SUM(quantity) > 15 OR COUNT(*) = 1 ORDER BY city", listOf("Geneva"), listOf("Zurich"))
    }

    @Test
    fun sqlOnADataFrame() {
        val result = sales.sql("SELECT city, COUNT(*) AS n FROM self GROUP BY city ORDER BY n DESC, city")
        assertEquals(listOf(listOf<Any?>("Zurich", 3), listOf<Any?>("Bern", 2), listOf<Any?>("Geneva", 1)), rows(result).map { r -> listOf(r[0], (r[1] as Number).toInt()) })
        assertEquals(1, cities.sql("SELECT * FROM c WHERE country = 'FR'", "c").rowCount)
        assertEquals(listOf("sales", "cities"), ctx.tables())
        val other = SqlContext(mapOf("t" to sales))
        assertTrue(other.unregister("t"))
        assertEquals(emptyList<String>(), other.tables())
    }

    @Test
    fun aViewOfItsFrames() {
        val result = ctx.execute("SELECT city, SUM(quantity) AS units FROM sales WHERE price > 1.4 GROUP BY city ORDER BY units DESC")
        assertEquals(listOf(listOf<Any?>("Zurich", 19L), listOf<Any?>("Bern", 3L), listOf<Any?>("Geneva", null)), rows(result).map { listOf(it[0], (it[1] as? Number)?.toLong()) })
    }

    @Test
    fun errors() {
        failsAt("SELECT nope FROM sales", "Unknown column 'nope'", "nope")
        failsAt("SELECT s.nope FROM sales s", "Unknown column 's.nope'", "s.nope")
        failsAt("SELECT x.id FROM sales s", "Unknown table 'x'", "x.id")
        failsAt("SELECT * FROM nowhere", "Unknown table 'nowhere'", "nowhere")
        failsAt("SELECT city, price FROM sales GROUP BY city", "must be in the GROUP BY", "price")
        failsAt("SELECT id FROM sales WHERE SUM(price) > 1", "not allowed in WHERE", "SUM")
        failsAt("SELECT id, ROW_NUMBER() OVER (ORDER BY id) FROM sales", "Window functions", "OVER")
        failsAt("SELECT id FROM sales WHERE id IN (SELECT id FROM sales)", "Subqueries", "SELECT id FROM sales)")
        failsAt("UPDATE sales SET id = 1", "Only SELECT")
        failsAt("SELECT id FROM sales WHERE price >", "WHERE")
        failsAt("SELECT id FROM sales LEFT JOIN cities ON city = name AND price > 1", "can only have equalities", "price > 1")
        failsAt("SELECT country FROM sales JOIN cities ON city = name JOIN cities c2 ON name = c2.name", "Ambiguous column 'country'", "country")
        failsAt("SELECT FOO(id) FROM sales", "Unknown function 'FOO'", "FOO")
        failsAt("SELECT SUM(city) FROM sales", "needs numbers", "city")
        failsAt("SELECT id FROM sales ORDER BY 9", "the SELECT has 1 items", "9")
        failsAt("SELECT id FROM sales WHERE city = 'Zurich", "Unterminated string", "'Zurich")
        failsAt("SELECT id FROM sales GROUP BY ROLLUP(id)", "not supported")
        failsAt("SELECT DISTINCT city FROM sales ORDER BY price", "must be in the SELECT", "price")
    }

    /** Nulls are the same for UNION and DISTINCT. */
    @Test
    fun nullsInUnions() {
        check("SELECT NULL AS a UNION SELECT NULL", listOf(null))
        check("SELECT DISTINCT quantity FROM (SELECT quantity FROM sales WHERE id = 4 UNION ALL SELECT quantity FROM sales WHERE id = 4) s", listOf(null))
    }

    /** Texts as numbers, those that are none as null; numbers of any class and booleans. */
    @Test
    fun castToDouble() {
        val texts = columnStoreOf("id" to dataColumnOf(1, 2, 3, 4, 5, 6, 7), "x" to dataColumnOf(String::class, listOf("1.5", " 2 ", "-3e2", "abc", null, "", "1.5f")))
        fun values(expression: String) = texts.sql("SELECT $expression AS v FROM self ORDER BY id").let { df -> df.rows().map { df.getValueAt(it, "v") } }
        for (type in listOf("DOUBLE", "DECIMAL", "REAL")) assertEquals(listOf<Any?>(1.5, 2.0, -300.0, null, null, null, null), values("CAST(x AS $type)"))
        assertEquals(listOf<Any?>(2.5, 3.0, -299.0, null, null, null, null), values("CAST(x AS DOUBLE) + 1"))
        assertEquals(listOf<Any?>(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0), values("CAST(id AS DOUBLE)"))
        assertEquals(Double::class, texts.sql("SELECT CAST(x AS DOUBLE) AS v FROM self").getColumnClass("v"))
        assertEquals(-296.5, texts.sql("SELECT SUM(CAST(x AS DOUBLE)) AS v FROM self").getValueAt(0, "v"))
        assertEquals(listOf<Any?>(1, 2), texts.sql("SELECT id FROM self WHERE CAST(x AS DOUBLE) > 0 ORDER BY id").let { df -> df.rows().map { df.getValueAt(it, "id") } })
        assertEquals(1.5, SqlContext().execute("SELECT CAST('1.5' AS DOUBLE) AS v").getValueAt(0, "v"))
        assertEquals(1.0, SqlContext().execute("SELECT CAST(TRUE AS DOUBLE) AS v").getValueAt(0, "v"))
        // zero without a sign equals 0
        val zeros = columnStoreOf("id" to dataColumnOf(1, 2, 3), "d" to dataColumnOf(0.0, -0.0, 1.0), "x" to dataColumnOf("0", "-0.00", "1"))
        for (c in listOf("d", "x")) {
            assertEquals(2, zeros.sql("SELECT id FROM self WHERE CAST($c AS DOUBLE) = 0").rowCount, c)
            assertEquals(2, zeros.sql("SELECT DISTINCT CAST($c AS DOUBLE) AS v FROM self").rowCount, c)
        }
        // what can never be a number is refused
        val days = columnStoreOf("x" to dataColumnOf("2026-12-28", null))
        assertFailsWith<IllegalArgumentException> { days.sql("SELECT CAST(CAST(x AS DATE) AS DOUBLE) AS v FROM self") }
        assertEquals(true, (SqlContext().execute("SELECT CAST('NaN' AS DOUBLE) AS v").getValueAt(0, "v") as Double).isNaN())
    }

    /** NOT of a flag that is null is null, and no reason to keep a row. */
    @Test
    fun negatedFlags() {
        val flags = columnStoreOf("id" to dataColumnOf(1, 2, 3), "ok" to dataColumnOf(Boolean::class, listOf(true, null, false)))
        fun ids(condition: String) = flags.sql("SELECT id FROM self u WHERE $condition ORDER BY id").let { df -> df.rows().map { df.getValueAt(it, "id") } }
        for (condition in listOf("NOT ok", "NOT (ok)", "NOT u.ok", "NOT (ok = TRUE)", "NOT \"ok\"", "id > 0 AND NOT ok", "NOT (ok OR id = 9)", "NOT NOT NOT ok")) assertEquals(listOf<Any?>(3), ids(condition), condition)
        for (condition in listOf("ok", "NOT NOT ok", "ok OR id = 9", "NOT (NOT ok OR id = 9)")) assertEquals(listOf<Any?>(1), ids(condition), condition)
        assertEquals(listOf<Any?>(1, 2), ids("ok OR id = 2"))
        assertEquals(listOf<Any?>(2, 3), ids("NOT ok OR id = 2"))
        val counts = flags.sql("SELECT SUM(CASE WHEN NOT ok THEN 1 ELSE 0 END) AS n FROM self")
        assertEquals(1, (counts.getValueAt(0, "n") as Number).toInt())
        assertEquals(1, flags.sql("SELECT a.id FROM self a JOIN self b ON a.id = b.id AND NOT b.ok").rowCount)
    }

    /** Whole numbers among those of a Float column are of its class, so that equal ones are one group. */
    @Test
    fun floats() {
        val table = columnStoreOf("i" to dataColumnOf(1, 2, 3), "f" to dataColumnOf(3f, 3f, 1.5f), "g" to dataColumnOf(Float::class, listOf(null, 3f, 1.5f)))
        for (expression in listOf("CASE WHEN i = 1 THEN 3 ELSE f END", "CASE WHEN i > 1 THEN f ELSE 3 END", "COALESCE(g, 3)", "CAST(COALESCE(g, 3) AS VARCHAR)", "COALESCE(g, 3) || ''")) {
            assertEquals(2, table.sql("SELECT DISTINCT $expression AS c FROM self").rowCount, expression)
            assertEquals(2, table.sql("SELECT $expression AS c, COUNT(*) AS n FROM self GROUP BY 1").rowCount, expression)
            if ("VARCHAR" !in expression && "||" !in expression) assertEquals(2, table.sql("SELECT $expression AS c FROM self UNION SELECT f FROM self").rowCount, expression)
        }
        // a Double is not rounded to a Float
        val doubles = columnStoreOf("a" to dataColumnOf(Any::class, listOf(1.23456789012, null, 2)), "f" to dataColumnOf(3f, 3f, 1.5f))
        assertEquals(1.23456789012, doubles.sql("SELECT COALESCE(a, f) AS c FROM self").getValueAt(0, "c"))
    }

    private val open = columnStoreOf(
        "id" to dataColumnOf(1, 2, 3, 4, 5),
        "a" to dataColumnOf(Boolean::class, listOf(true, false, null, null, false)),
        "b" to dataColumnOf(Boolean::class, listOf(null, null, null, true, true)),
        "i" to dataColumnOf(Int::class, listOf(1, 2, null, 0, 5)),
        "j" to dataColumnOf(Int::class, listOf(null, 1, 3, 0, null)),
        "d" to dataColumnOf(Double::class, listOf(1.25, null, 2.5, -0.5, null)),
        "s" to dataColumnOf(String::class, listOf("a", null, "c", "b", "d")),
    )

    private fun ids(condition: String): List<Any?> = open.sql("SELECT id FROM self WHERE $condition ORDER BY id").let { df -> df.rows().map { df.getValueAt(it, "id") } }

    private fun values(expression: String): List<Any?> = open.sql("SELECT $expression AS v FROM self ORDER BY id").let { df -> df.rows().map { df.getValueAt(it, "v") } }

    /** Conditions with nulls among their operands, as SQL takes them. */
    @Test
    fun nullsInConditions() {
        // not in a list with a null: never known
        for (condition in listOf("i NOT IN (1, NULL)", "NOT (i IN (1, NULL))", "NULL NOT IN (1, 2)")) assertEquals(emptyList(), ids(condition), condition)
        assertEquals(listOf<Any?>(2), ids("i NOT IN (j, 5)"))
        assertEquals(listOf<Any?>(1, 4), ids("i IN (1, NULL, j)"))
        // an item that cannot be computed hides no other
        assertEquals(listOf<Any?>(1, 2, 4, 5), ids("i IN (j * 2, i)"))
        // a BETWEEN is false if one bound says so
        assertEquals(listOf<Any?>(2, 4, 5), ids("NOT (1 BETWEEN i AND j)"))
        assertEquals(listOf<Any?>(2, 4, 5), ids("1 NOT BETWEEN i AND j"))
        assertEquals(emptyList(), ids("s BETWEEN NULL AND 'z'"))
        // conditions that are null
        assertEquals(listOf<Any?>(1, 2, 3, 4), ids("(a = b) IS NULL"))
        assertEquals(listOf<Any?>(1, 3, 4), ids("(a AND b) IS NULL"))
        assertEquals(listOf<Any?>(2, 3), ids("(a OR b) IS NULL"))
        assertEquals(listOf<Any?>(1, 4, 5), ids("(a OR b) IS NOT NULL"))
        assertEquals(listOf<Any?>(1, 4, 5), ids("NOT ((a OR b) IS NULL)"))
        assertEquals(listOf<Any?>(5), ids("(a = b) = a"))
        assertEquals(listOf<Any?>(5), ids("(a = b) = FALSE"))
    }

    /** Conditions within the values of a condition: null as in SQL, each operand written once however deep. */
    @Test
    fun conditionsWithinConditions() {
        assertEquals(listOf<Any?>(4, 5), ids("NOT CASE WHEN id > 3 THEN i = 99 END"))
        assertEquals(listOf<Any?>(3), ids("COALESCE(i = 99, TRUE)"))
        assertEquals(listOf<Any?>(1, 2, 3, 4, 5), ids("(a AND FALSE) IN (FALSE)"))
        assertEquals(listOf<Any?>(1, 2, 3, 4, 5), ids("(a OR TRUE) IN (TRUE)"))
        // outside of a condition a null is compared as MOLAP does
        assertEquals(listOf<Any?>(false, false, false, false, false), values("COALESCE(s = 'z', TRUE)"))
        for (step in listOf("((%) = b)", "((%) IS NULL)", "((%) IN (a, b))", "(1 = CASE WHEN % THEN i ELSE j END)")) {
            var condition = "a = b"
            repeat(25) { condition = step.replace("%", condition) }
            ids(condition)
        }
        // many WHENs of booleans
        val whens = (0 until 300).joinToString(" ") { "WHEN i = $it THEN ${if (it == 1) "TRUE" else "a"}" }
        assertEquals(listOf<Any?>(1), ids("CASE $whens ELSE FALSE END"))
    }

    /** The expressions of the GROUP BY, in parentheses or not, within the conditions of the groups. */
    @Test
    fun groupKeysInConditions() {
        val t = columnStoreOf("id" to dataColumnOf(1, 2, 3, 4), "i" to dataColumnOf(Int::class, listOf(1, 2, null, 4)), "j" to dataColumnOf(Int::class, listOf(null, 1, 3, 4)))
        fun groups(rest: String, select: String = "SUM(id)") = t.sql("SELECT $select AS v FROM self $rest").let { df -> df.rows().map { (df.getValueAt(it, "v") as Number).toInt() } }
        for (by in listOf("(i > 1)", "i > 1")) {
            assertEquals(listOf(3), groups("GROUP BY $by HAVING (i > 1) IS NULL"), by)
            assertEquals(listOf(6), groups("GROUP BY $by HAVING (i > 1) = TRUE"), by)
            assertEquals(listOf(6), groups("GROUP BY $by HAVING (i > 1) IN (TRUE)"), by)
            assertEquals(listOf(6), groups("GROUP BY $by HAVING i > 1"), by)
            assertEquals(listOf(1), groups("GROUP BY $by HAVING NOT (i > 1)"), by)
            assertEquals(listOf(6), groups("GROUP BY $by HAVING (i > 1) OR COUNT(*) > 5"), by)
            assertEquals(listOf(6), groups("GROUP BY $by HAVING COALESCE(i > 1, FALSE)"), by)
            assertEquals(listOf(0, 0, 1), groups("GROUP BY $by ORDER BY v", "CASE WHEN (i > 1) THEN 1 ELSE 0 END"), by)
        }
        assertEquals(listOf(2, 4), groups("GROUP BY i + j HAVING i + j > 2 ORDER BY v"))
        assertEquals(listOf(4), groups("GROUP BY i + j HAVING (i + j) IS NULL"))
        assertEquals(listOf(1), groups("GROUP BY id % 2 HAVING id % 2 = 1", "id % 2"))
        // not where an operator that binds stronger takes a part of it
        assertFailsWith<SqlException> { groups("GROUP BY i + j HAVING i + j * 2 > 2") }
        assertFailsWith<SqlException> { groups("GROUP BY i + j HAVING 2 * i + j > 2") }
    }

    /** The numbers of a column of no class are decimals among others: none is cut, whatever the column holds, now or after an edit. */
    @Test
    fun columnsOfNoClass() {
        val t = MutableColumnStoreDataFrame(columnStoreOf(
            "id" to dataColumnOf(1, 2, 3, 4), "m" to dataColumnOf(Any::class, listOf(1, 2, null, 4)),
            "p" to dataColumnOf(Any::class, listOf(1, 2.5, null, "x")), "q" to dataColumnOf(Any::class, listOf(null, null, null, null)),
        ))
        val context = SqlContext().register("t", t)
        fun values(df: DataFrame<*, *, *>): List<Any?> { @Suppress("UNCHECKED_CAST") val f = df as DataFrame<Any?, String, Any?>; return f.rows().map { f.getValueAt(it, "v") } }
        fun v(select: String, rest: String = "") = values(context.execute("SELECT $select AS v FROM t $rest"))
        assertEquals(listOf<Any?>(2.0, 3.0, 1.0, 5.0), v("COALESCE(m, 0) + 1"))
        assertEquals(listOf<Any?>(1.5, 3.0, 0.0, 6.0), v("ROUND(COALESCE(m, 0) * 1.5, 1)"))
        assertEquals(listOf<Any?>(2.0, 3.0, 4.0, 5.0), v("COALESCE(q, id) + 1"))
        assertEquals(listOf<Any?>(2, 3, 4, 5), v("COALESCE(NULLIF(NULL, 1), id) + 1").map { (it as Number).toInt() })
        // a text among numbers is none
        assertEquals(listOf<Any?>(1.0, 2.5, 0.0, null), v("COALESCE(p, 0)"))
        assertEquals(listOf<Any?>("11", "2.52", "??", "x4"), v("COALESCE(p, '?') || COALESCE(m, '?')"))
        // a number is true if it is not 0
        assertEquals(listOf<Any?>(1, 2, 4), v("id", "WHERE m"))
        assertEquals(emptyList(), v("id", "WHERE NOT m"))
        val nulls = values(context.execute("WITH w AS (SELECT id, NULL AS q FROM t) SELECT ROUND(COALESCE(q, 0) + id) AS v FROM w"))
        assertEquals(listOf<Any?>(1.0, 2.0, 3.0, 4.0), nulls)
        // live as computed afresh
        val queries = listOf("COALESCE(m, 0)", "GREATEST(m, id)", "SUM(COALESCE(m, 0))", "SUM(GREATEST(m, 0) * 2)", "CASE WHEN id > 0 THEN COALESCE(m, 0) ELSE 0 END").map { "SELECT $it AS v FROM t" } +
            listOf("SELECT v FROM (SELECT COALESCE(m, 0) AS v FROM t) z WHERE v > 1", "SELECT a.id AS v FROM t a JOIN t b ON COALESCE(a.m, 0) = b.id")
        val live = queries.map { context.execute(it).also(::values) }
        for (edited in listOf<Any?>(2.5, 3L, "text", null)) {
            t.setValueAt(1, "m", edited)
            for ((query, df) in queries.zip(live)) {
                val fresh = context.execute(query)
                assertEquals(values(fresh), values(df), "$query after $edited")
                @Suppress("UNCHECKED_CAST") assertEquals((fresh as DataFrame<Any?, String, Any?>).getColumnClass("v"), (df as DataFrame<Any?, String, Any?>).getColumnClass("v"), query)
            }
        }
    }

    /** A condition grouped by is null where it is in SQL, and so are those among the keys of a join. */
    @Test
    fun conditionsAsKeys() {
        val t = columnStoreOf(
            "id" to dataColumnOf(1, 2, 3, 4), "i" to dataColumnOf(Int::class, listOf(1, 2, null, 1)), "j" to dataColumnOf(1, 1, 2, 2),
            "b" to dataColumnOf(Boolean::class, listOf(true, false, null, null)), "c" to dataColumnOf(true, true, true, false),
            "s" to dataColumnOf(String::class, listOf("a", "b", null, "a")), "u" to dataColumnOf(String::class, listOf("a", "a", "a", null)),
        )
        fun rows(query: String): List<List<Any?>> = t.sql(query).let { df -> df.rows().map { r -> df.columns().map { c -> df.getValueAt(r, c).let { if (it is Number) it.toInt() else it } } } }
        assertEquals(listOf(listOf<Any?>("b", 1)), rows("SELECT s, COUNT(*) AS n FROM self GROUP BY s, s <> 'a' HAVING s <> 'a'"))
        assertEquals(listOf(listOf<Any?>("b", "a")), rows("SELECT s, u FROM self GROUP BY s, u, s = u HAVING NOT s = u"))
        assertEquals(setOf(listOf<Any?>(false, true), listOf<Any?>(null, false)), rows("SELECT b, c FROM self GROUP BY b, c, b AND c HAVING NOT (b AND c)").toSet())
        assertEquals(listOf(listOf<Any?>(true, 1)), rows("SELECT s <> 'a' AS k, COUNT(*) AS n FROM self GROUP BY s <> 'a' HAVING s <> 'a'"))
        // an item named as a column that is no condition
        assertEquals(listOf(listOf<Any?>(2, false)), rows("SELECT j, MAX(i) > 1 AS s FROM self GROUP BY j HAVING NOT s"))
        // keys that are not one operand
        assertEquals(listOf(12, 22, 14, 24).sorted(), rows("SELECT 2 * CASE WHEN x = 1 THEN 1 ELSE 2 END + CASE WHEN y = 1 THEN 10 ELSE 20 END AS z FROM (SELECT 1 + id % 2 AS x, 1 + (id - 1) / 2 AS y FROM self) q GROUP BY x, y, CASE WHEN x = 1 THEN 1 ELSE 2 END + CASE WHEN y = 1 THEN 10 ELSE 20 END").map { it[0] as Int }.sorted())
        assertEquals(setOf(listOf<Any?>(true, true), listOf<Any?>(false, true), listOf<Any?>(null, false)), rows("SELECT b, NOT (b) IS NULL AS z FROM self GROUP BY b, NOT (b)").toSet())
        assertEquals(setOf(listOf<Any?>(true), listOf<Any?>(false)), rows("SELECT i IS NOT NULL AND COUNT(*) > 0 AS z FROM self GROUP BY i IS NOT NULL").toSet())
        // operators in a row
        assertEquals(listOf(listOf<Any?>(3), listOf<Any?>(4)), rows("SELECT id FROM self WHERE (i IS NULL = b) IS NULL ORDER BY id"))
        assertEquals(listOf(listOf<Any?>(2)), rows("SELECT id FROM self WHERE NOT i IN (1, 2) = b"))
        assertEquals(listOf(listOf<Any?>(2)), rows("SELECT id FROM self WHERE CAST(s = 'a' AS VARCHAR) = 'false'"))
        // joins
        assertEquals(setOf(listOf<Any?>(1, 1), listOf<Any?>(4, 1), listOf<Any?>(2, 2)), rows("SELECT a.id, d.id AS e FROM self a JOIN self d ON (a.s = 'a') = d.b").toSet())
        assertEquals(4, rows("SELECT a.id, d.id AS e FROM self a LEFT JOIN self d ON (a.id = d.id AND a.j = d.j)").size)
        assertEquals(
            setOf(listOf<Any?>(1, 2), listOf<Any?>(2, 1), listOf<Any?>(3, 1), listOf<Any?>(4, 1)),
            rows("SELECT a.id, d.id AS e FROM self a LEFT JOIN self d ON (NOT COALESCE(a.b, FALSE)) = d.b").toSet(),
        )
    }

    /** Numbers of a column of no class match by their value, after an edit too, none cut to match. */
    @Test
    fun joinOnNumbersOfNoClass() {
        val a = MutableColumnStoreDataFrame(columnStoreOf("id" to dataColumnOf(1, 2, 3), "k" to dataColumnOf(Any::class, listOf(1, 2, null))))
        val b = columnStoreOf("k" to dataColumnOf(1L, 2L, 3L), "v" to dataColumnOf("x", "y", "z"))
        val context = SqlContext().register("a", a).register("b", b)
        val query = "SELECT a.id, b.v FROM a LEFT JOIN b ON a.k = b.k ORDER BY a.id"
        fun rows(df: DataFrame<*, *, *>): List<Any?> { @Suppress("UNCHECKED_CAST") val f = df as DataFrame<Any?, String, Any?>; return f.rows().map { f.getValueAt(it, "v") } }
        val live = context.execute(query)
        assertEquals(listOf<Any?>("x", "y", null), rows(live))
        a.setValueAt(1, "k", 2.5)
        assertEquals(listOf<Any?>("x", null, null), rows(live))
        assertEquals(rows(context.execute(query)), rows(live))
        a.setValueAt(1, "k", 3.0)
        assertEquals(listOf<Any?>("x", "z", null), rows(live))
        // 64 bits, not by way of a decimal
        val c = columnStoreOf("id" to dataColumnOf(1, 2), "k" to dataColumnOf(Any::class, listOf(9007199254740993L, 1.5)))
        val d = columnStoreOf("k" to dataColumnOf(9007199254740992L, 9007199254740993L), "v" to dataColumnOf("a", "b"))
        assertEquals(listOf<Any?>("b"), rows(SqlContext().register("c", c).register("d", d).execute("SELECT c.id, d.v FROM c JOIN d ON c.k = d.k")))
        // an equality in brackets with an OR beside it is none of two sides
        val either = SqlContext().register("a", b).register("b", b).execute("SELECT a.v FROM a JOIN b ON a.k = b.k AND (a.k > 2 OR 'x' = b.v) ORDER BY 1")
        assertEquals(listOf<Any?>("x", "z"), rows(either))
    }

    /** Texts joined by ||: null of a null, and binding less than the arithmetic, more than the comparisons. */
    @Test
    fun joinedTexts() {
        val df = columnStoreOf(
            "id" to dataColumnOf(1, 2, 3, 4), "a" to dataColumnOf("a", null, "b", null), "b" to dataColumnOf("x", "y", null, null),
            "i" to dataColumnOf(Int::class, listOf(1, null, 3, 4)), "j" to dataColumnOf(10, 20, 30, 40),
        )
        fun values(e: String) = df.sql("SELECT id, $e AS v FROM self ORDER BY id").let { r -> r.rows().map { r.getValueAt(it, "v") } }
        fun ids(c: String) = df.sql("SELECT id FROM self WHERE $c ORDER BY id").let { r -> r.rows().map { r.getValueAt(it, "id") } }
        assertEquals(listOf<Any?>("ax", null, null, null), values("a || b"))
        assertEquals(listOf<Any?>("a-1", null, "b-3", null), values("a || '-' || i"))
        assertEquals(listOf<Any?>(null, null, null, null), values("a || NULL"))
        assertEquals(String::class, df.sql("SELECT i || j AS v FROM self").getColumnClass("v"))
        assertEquals(listOf<Any?>("110", null, "330", "440"), values("i || j"))
        assertEquals(listOf<Any?>("x11", null, "x33", "x44"), values("'x' || i + j"))
        assertEquals(listOf<Any?>("11x", null, "33x", "44x"), values("i + j || 'x'"))
        assertEquals(listOf<Any?>("ax", "none", "none", "none"), values("COALESCE(a || b, 'none')"))
        assertEquals(listOf<Any?>("ax", "y", "b", ""), values("CONCAT(a, b)"))
        assertEquals(listOf<Any?>(1), ids("a || b = 'ax'"))
        assertEquals(listOf<Any?>(3), ids("a || i <> 'a1'"))
        assertEquals(listOf<Any?>(3), ids("NOT a || i = 'a1'"))
        assertEquals(listOf<Any?>(2, 3, 4), ids("a || b IS NULL"))
        assertEquals(listOf<Any?>(1, 3), ids("a || i + 1 IS NOT NULL"))
        assertEquals(listOf<Any?>(1), ids("a || 'x' LIKE 'a%' AND 'ax' IN (a || b, 'z')"))
        assertEquals(listOf<Any?>(3), ids("a || 'x' BETWEEN 'a' || 'z' AND 'c'"))
        assertEquals(listOf<Any?>(1, 3, 4), ids("i || j <> '5'"))
        // a sum in the GROUP BY within, and not + for ||
        assertEquals(setOf<Any?>("x11", "x33", "x44", null), df.sql("SELECT 'x' || i + j AS v FROM self GROUP BY i + j").let { r -> r.rows().map { r.getValueAt(it, "v") }.toSet() })
        assertEquals(1, df.sql("SELECT a || b AS v, COUNT(*) AS n FROM self GROUP BY a || b HAVING a || b IS NOT NULL").rowCount)
        // a key at the start of a chain, which is taken from the left; not within one
        assertEquals(setOf<Any?>("ax1", null), df.sql("SELECT a || b || COUNT(*) AS v FROM self WHERE id <> 2 GROUP BY a || b").let { r -> r.rows().map { r.getValueAt(it, "v") }.toSet() })
        assertEquals(setOf<Any?>(8, 30, 41, null), df.sql("SELECT i + j + 1 - 4 AS v FROM self GROUP BY i + j").let { r -> r.rows().map { r.getValueAt(it, "v") }.toSet() })
        for (item in listOf("i + j * 2", "2 * i + j", "i + j % 2", "'x' || a || b", "a || b + 1")) {
            assertFailsWith<SqlException>(item) { df.sql("SELECT $item AS v FROM self GROUP BY ${if ("||" in item) "a || b" else "i + j"}") }
        }
        // a function that has no value for a null, within CONCAT and NULLIF
        assertEquals(listOf<Any?>("pa", "p", "pb", "p"), values("CONCAT('p', TRIM(a || ''))"))
        assertEquals(listOf<Any?>("a", "", "b", ""), values("CONCAT(TRIM(a), '')"))
        assertEquals(listOf<Any?>("q", "q", "q", "q"), values("NULLIF('q', UPPER(a))"))
        assertFailsWith<SqlException> { df.sql("SELECT i + j AS v FROM self GROUP BY i || j") }
        assertFailsWith<SqlException> { df.sql("SELECT a || FROM self") }
        // OR in MOLAP's own language
        assertEquals(3, df.filter("id > 3 || j < 25").rowCount)
    }

    /** 0.0 and -0.0 are one value: compared, matched, grouped and sorted; each is shown as it is. */
    @Test
    fun signedZeros() {
        fun isNegativeZero(v: Any?) = v is Double && v == 0.0 && 1.0 / v < 0.0
        val doubles = listOf(0.0, -0.0, 1.0, null, -0.0, -1.0)
        for ((name, type) in listOf("Double" to Double::class, "Float" to Float::class, "Any" to Any::class, "Comparable" to Comparable::class)) {
            // lenient: a number is no Comparable in JavaScript
            val column = DataColumnBuilder(type, lenient = true).apply { for (v in doubles) add(if (type == Float::class) v?.toFloat() else v) }.build()
            val df = columnStoreOf("id" to dataColumnOf(1, 2, 3, 4, 5, 6), "d" to column, "i" to dataColumnOf(0, 0, 0, 0, 1, 0))
            fun ids(sql: String, on: String = "id") = df.sql(sql).let { r -> r.rows().map { r.getValueAt(it, on) } }
            for (c in listOf("d = 0", "d = -0.0", "d IN (0, 7)", "d BETWEEN 0 AND 0.5", "d >= 0 AND d < 1", "NOT (d < 0) AND d <= -0.0", "0 = d", "d = i * -1.0 AND i = 0 OR id = 5", "NULLIF(d, 0) IS NULL AND d IS NOT NULL")) {
                assertEquals(listOf<Any?>(1, 2, 5), ids("SELECT id FROM self WHERE $c ORDER BY id"), "$name: $c")
            }
            assertEquals(listOf<Any?>(6), ids("SELECT id FROM self WHERE d < 0"), name)
            assertEquals(listOf<Any?>(3, 6), ids("SELECT id FROM self WHERE d <> 0 ORDER BY id"), name)
            assertEquals(listOf<Any?>("n", "n", "o", "o", "n", "o"), ids("SELECT CASE d WHEN 0 THEN 'n' ELSE 'o' END AS v FROM self ORDER BY id", "v"), name)
            // groups and distinct values
            assertEquals(4, df.sql("SELECT d, COUNT(*) AS n FROM self GROUP BY d").rowCount, name)
            assertEquals(4, df.sql("SELECT DISTINCT d FROM self").rowCount, name)
            assertEquals(3L, (df.sql("SELECT COUNT(DISTINCT d) AS n FROM self").let { it.getValueAt(it.rows().first(), "n") } as Number).toLong(), name)
            assertEquals(4, df.sql("SELECT d FROM self UNION SELECT d FROM self").rowCount, name)
            assertEquals(0, df.sql("SELECT d FROM self WHERE id = 1 EXCEPT SELECT d FROM self WHERE id = 2").rowCount, name)
            assertEquals(1, df.sql("SELECT d FROM self WHERE id = 1 INTERSECT SELECT d FROM self WHERE id = 2").rowCount, name)
            // sorted: the zeros in the order of the next column
            assertEquals(listOf<Any?>(3, 5, 2, 1, 6, 4), ids("SELECT id FROM self ORDER BY d DESC, id DESC"), name)
            assertEquals(listOf<Any?>(6, 1, 2, 5, 3, 4), ids("SELECT id FROM self ORDER BY d, id"), name)
            // joined, with the sign that each side has
            for (type in listOf("", "LEFT", "RIGHT", "FULL")) {
                val joined = df.sql("SELECT a.id, b.id AS o, a.d AS x, b.d AS y FROM self a $type JOIN self b ON a.d = b.d")
                assertEquals(9, joined.rows().count { joined.getValueAt(it, "id") in listOf(1, 2, 5) && joined.getValueAt(it, "o") in listOf(1, 2, 5) }, "$name $type")
                if (name == "Double") for (r in joined.rows()) {
                    assertEquals(joined.getValueAt(r, "id") in listOf(2, 5), isNegativeZero(joined.getValueAt(r, "x")))
                    assertEquals(joined.getValueAt(r, "o") in listOf(2, 5), isNegativeZero(joined.getValueAt(r, "y")))
                }
            }
            assertEquals(9, df.sql("SELECT a.id FROM self a JOIN self b USING (d) WHERE d = 0").rowCount, name)
            // with a column of whole numbers
            assertEquals(15, df.sql("SELECT a.id FROM self a JOIN self b ON a.d = b.i WHERE a.d = 0").rowCount, name)
        }
        // the column merged by USING as it is on its side
        val a = columnStoreOf("d" to dataColumnOf(-0.0, 1.0, 2.0))
        val b = columnStoreOf("d" to dataColumnOf(0.0, 2.0, 3.0))
        val both = SqlContext().register("a", a).register("b", b)
        for ((type, expected) in listOf("" to listOf(true, false), "LEFT" to listOf(true, false, false), "RIGHT" to listOf(false, false, false), "FULL" to listOf(true, false, false, false))) {
            val joined = both.execute("SELECT d FROM a $type JOIN b USING (d) ORDER BY d")
            assertEquals(expected, joined.rows().map { isNegativeZero(joined.getValueAt(it, "d")) }, type)
            assertEquals(listOf(0.0, 1.0, 2.0, 3.0).filter { it == 0.0 || it == 2.0 || (it == 1.0 && type in listOf("LEFT", "FULL")) || (it == 3.0 && type in listOf("RIGHT", "FULL")) },
                joined.rows().map { joined.getValueAt(it, "d") as Double + 0.0 }, type)
        }
        // but of numbers of several classes brought to one: a group for each value
        val mixed = SqlContext().register("a", columnStoreOf("m" to dataColumnOf(Any::class, listOf(4, 4.0, 0, -0.0, 2.5))))
            .register("b", columnStoreOf("m" to dataColumnOf(Any::class, listOf(4L, 0.0, 2.5f))))
        for (type in listOf("", "LEFT", "RIGHT", "FULL")) {
            assertEquals(3, mixed.execute("SELECT m, COUNT(*) AS n FROM a $type JOIN b USING (m) GROUP BY m").rowCount, type)
            assertEquals(3, mixed.execute("SELECT DISTINCT m FROM a $type JOIN b USING (m)").rowCount, type)
        }
        // joined by USING again: the merged column once
        val chain = SqlContext().register("a", columnStoreOf("d" to dataColumnOf(-0.0, 1.0), "u" to dataColumnOf(1, 2)))
            .register("b", columnStoreOf("d" to dataColumnOf(0.0, 2.0), "v" to dataColumnOf(3, 4))).register("c", columnStoreOf("d" to dataColumnOf(-0.0, 2.0), "w" to dataColumnOf(5, 6)))
        for ((type, count) in listOf("" to 1, "LEFT" to 2, "RIGHT" to 2, "FULL" to 3)) {
            val all = chain.execute("SELECT * FROM a $type JOIN b USING (d) $type JOIN c USING (d) ORDER BY d")
            assertEquals(listOf("d", "u", "v", "w"), all.columns().toList(), type)
            assertEquals(count, all.rowCount, type)
            assertEquals(listOf<Any?>(1, 3, 5), listOf("u", "v", "w").map { all.getValueAt(all.rows().first(), it) }, type)
            assertEquals(count, chain.execute("SELECT d, a.d AS x, b.d AS y, c.d AS z, COUNT(*) AS n FROM a $type JOIN b USING (d) $type JOIN c USING (d) GROUP BY d, a.d, b.d, c.d").rowCount, type)
        }
        // made by an expression
        val ints = columnStoreOf("id" to dataColumnOf(1, 2, 3), "i" to dataColumnOf(1, 2, 4))
        assertEquals(3, ints.sql("SELECT id FROM self WHERE i - i = - ABS(i - i)").rowCount)
        assertEquals(4, ints.sql("SELECT a.id FROM self a JOIN self b ON a.i - a.id = - ABS(b.i - b.id)").rowCount)
        assertEquals(1, ints.sql("SELECT i * -0.0 AS z FROM self GROUP BY i * -0.0").rowCount)
    }

    /** A -0.0 written into a column after the query: the groups, the joins and the order as if it had been there. */
    @Test
    fun signedZerosLater() {
        val df = MutableColumnStoreDataFrame(columnStoreOf("id" to dataColumnOf(1, 2, 3, 4), "d" to dataColumnOf(0.0, 1.0, 2.0, 0.0)))
        val context = SqlContext().register("t", df)
        val groups = context.execute("SELECT d, COUNT(*) AS n FROM t GROUP BY d")
        val distinct = context.execute("SELECT DISTINCT d FROM t")
        val pairs = context.execute("SELECT a.id FROM t a JOIN t b ON a.d = b.d")
        val sorted = context.execute("SELECT id FROM t ORDER BY d, id")
        assertEquals(listOf(3, 3, 6), listOf(groups.rowCount, distinct.rowCount, pairs.rowCount))
        df.setValueAt(1, "d", -0.0)
        assertEquals(listOf(2, 2, 10), listOf(groups.rowCount, distinct.rowCount, pairs.rowCount))
        assertEquals(listOf<Any?>(1, 2, 4, 3), sorted.rows().map { sorted.getValueAt(it, "id") })
    }

    /** Equal numbers of different classes in one column are one value in SQL, shown as the first of them. */
    @Test
    fun numbersOfSeveralClasses() {
        fun column(type: KClass<*>, vararg values: Any?) = DataColumnBuilder(type, lenient = true).addAll(values.asList()).build()
        fun values(df: DataFrame<Int, String, Any?>, name: String = "x"): List<Double?> = df.rows().map { (df.getValueAt(it, name) as Number?)?.toDouble() }
        for (type in listOf<KClass<*>>(Any::class, Number::class, Comparable::class)) {
            val t = columnStoreOf("id" to dataColumnOf(1, 2, 3, 4, 5, 6, 7), "x" to column(type, 1, 1.0, 2L, 2, null, 2.5f, 2.5), "g" to dataColumnOf(1, 1, 1, 2, 2, 2, 2))
            val u = columnStoreOf("x" to column(type, 1f, 3, 2.5, null))
            val context = SqlContext().register("t", t).register("u", u).register("d", columnStoreOf("x" to dataColumnOf(2.0, 4.0))).register("i", columnStoreOf("x" to dataColumnOf(2, 4)))
                .register("l", columnStoreOf("x" to dataColumnOf(2L, 4L)))
            val name = type.simpleName
            fun rows(sql: String) = values(context.execute(sql)).map { it?.plus(0.0) }
            assertEquals(listOf<Double?>(1.0, 2.0, null, 2.5), rows("SELECT DISTINCT x FROM t"), name)
            assertEquals(listOf<Double?>(1.0, 2.0, null, 2.5), rows("SELECT x, COUNT(*) AS n FROM t GROUP BY x"), name)
            assertEquals(listOf<Double?>(2.0, 2.0, 1.0, 2.0), values(context.execute("SELECT x, COUNT(*) AS n FROM t GROUP BY x"), "n"), name)
            assertEquals(listOf<Double?>(3.0), values(context.execute("SELECT COUNT(DISTINCT x) AS x FROM t")), name)
            assertEquals(listOf<Double?>(2.0, 2.0), values(context.execute("SELECT g, COUNT(DISTINCT x) AS x FROM t GROUP BY g ORDER BY g")), name)
            // the values as they are: the first of each
            assertEquals(1, context.execute("SELECT DISTINCT x FROM t").let { it.getValueAt(it.rows().first(), "x") }, name)
            assertEquals(listOf<Double?>(1.0, 2.0, null, 2.5, 3.0), rows("SELECT x FROM t UNION SELECT x FROM u"), name)
            assertEquals(listOf<Double?>(2.0), rows("SELECT x FROM t WHERE x IS NOT NULL EXCEPT SELECT x FROM u"), name)
            assertEquals(listOf<Double?>(1.0, 2.5), rows("SELECT x FROM t WHERE x IS NOT NULL INTERSECT SELECT x FROM u"), name)
            // with a column of one class, on either side
            for (other in listOf("d", "i", "l")) {
                assertEquals(listOf<Double?>(2.0), rows("SELECT x FROM t INTERSECT SELECT x FROM $other"), "$name $other")
                assertEquals(listOf<Double?>(2.0), rows("SELECT x FROM $other INTERSECT SELECT x FROM t"), "$name $other")
                assertEquals(listOf<Double?>(4.0), rows("SELECT x FROM $other EXCEPT SELECT x FROM t"), "$name $other")
                assertEquals(listOf<Double?>(1.0, 2.0, null, 2.5, 4.0), rows("SELECT x FROM t UNION SELECT x FROM $other"), "$name $other")
            }
            // sorted by value, equal ones by the next column
            assertEquals(listOf<Double?>(2.0, 1.0, 4.0, 3.0, 7.0, 6.0, 5.0), values(context.execute("SELECT id AS x FROM t ORDER BY t.x, id DESC")), name)
            // a conversion, and what takes one
            assertEquals(listOf<Double?>(1.0, 2.0, null, 2.5), rows("SELECT DISTINCT CAST(x AS DOUBLE) AS x FROM t"), name)
            assertEquals(listOf<Double?>(11.0), rows("SELECT SUM(CAST(x AS DOUBLE)) AS x FROM t"), name)
            assertEquals(listOf<Double?>(1.0, 3.0, 2.5), rows("WITH RECURSIVE r AS (SELECT x FROM u WHERE x IS NOT NULL UNION SELECT x FROM r WHERE x < 3) SELECT x FROM r"), name)
        }
        // picked by COALESCE or LEAST among texts: numbers still
        for (type in listOf<KClass<*>>(Any::class, Comparable::class)) {
            val context = SqlContext().register("t", columnStoreOf("id" to dataColumnOf(1, 2, 3, 4, 5), "x" to column(type, 1, 1.0, 2L, "a", null)))
                .register("u", columnStoreOf("x" to column(type, 1.0, "z", 2.0))).register("i", columnStoreOf("x" to dataColumnOf(1, 2)))
            val name = type.simpleName
            fun count(sql: String) = context.execute(sql).rowCount
            for (e in listOf("COALESCE(x, 'z')", "LEAST(x, 'zz')", "CASE WHEN x IS NULL THEN 'z' ELSE x END")) {
                assertEquals(4, count("SELECT DISTINCT $e AS y FROM t"), "$name $e")
                assertEquals(4, count("SELECT $e AS y, COUNT(*) AS n FROM t GROUP BY $e"), "$name $e")
                assertEquals(if ("LEAST" in e) 2 else 3, count("SELECT $e AS y FROM t INTERSECT SELECT x FROM u"), "$name $e")
                val key = e.replace("x", "t.x")
                assertEquals(if ("LEAST" in e) 3 else 4, count("SELECT id FROM t JOIN u ON $key = u.x"), "$name $e")
                assertEquals(3, count("SELECT id FROM t JOIN i ON $key = i.x"), "$name $e")
            }
            assertEquals(listOf<Any?>(1, 2, 3), context.execute("SELECT id FROM t WHERE COALESCE(CASE WHEN x = 'a' THEN NULL ELSE x END, FALSE) ORDER BY id").let { r -> r.rows().map { r.getValueAt(it, "id") } }, name)
        }
        // the merged column of USING with one of texts: the values as they are, matched in the next join
        val texts = SqlContext().register("s", columnStoreOf("x" to dataColumnOf("k", "a"))).register("n", columnStoreOf("x" to dataColumnOf(Any::class, listOf(1.0, 1, "a"))))
            .register("m", columnStoreOf("x" to dataColumnOf(Any::class, listOf(1.0, 1)), "c" to dataColumnOf(1, 2)))
        assertEquals(listOf<Any?>("a", 1, 1.0), texts.execute("SELECT x FROM n LEFT JOIN s USING (x)").let { r -> r.rows().map { r.getValueAt(it, "x") } }.reversed())
        assertEquals(4, texts.execute("SELECT x, c FROM s RIGHT JOIN n USING (x) JOIN m USING (x)").rowCount)
        assertEquals(4, texts.execute("SELECT x, c FROM s FULL JOIN n USING (x) JOIN m USING (x)").rowCount)
        // and with a column of another class, which has nothing in common
        val apart = SqlContext().register("s", columnStoreOf("x" to dataColumnOf("k", "a"), "a" to dataColumnOf(1, 2))).register("i", columnStoreOf("x" to dataColumnOf(1, 2, 3), "b" to dataColumnOf(1, 2, 3)))
        for ((left, right) in listOf("s" to "i", "i" to "s")) for ((type, expected) in listOf("" to emptyList(), "LEFT" to listOf(left), "RIGHT" to listOf(right), "FULL" to listOf(left, right))) {
            val all = apart.execute("SELECT x, a, b FROM $left $type JOIN $right USING (x)")
            val keys = mapOf("s" to listOf<Any?>("k", "a"), "i" to listOf<Any?>(1, 2, 3))
            assertEquals(expected.flatMap { keys.getValue(it) }.toSet(), all.rows().map { all.getValueAt(it, "x") }.toSet(), "$left $type $right")
        }
        // whole numbers of two classes after a join that merges those of both sides
        val whole = SqlContext().register("a", columnStoreOf("x" to dataColumnOf(1L))).register("b", columnStoreOf("x" to dataColumnOf(2L))).register("i", columnStoreOf("x" to dataColumnOf(1, 2), "c" to dataColumnOf(1, 2)))
        for ((join, count) in listOf("FULL" to 2, "RIGHT" to 1)) for (next in listOf("", "LEFT")) {
            val r = whole.execute("SELECT x, c FROM a $join JOIN b USING (x) $next JOIN i USING (x)")
            assertEquals(count, r.rows().count { r.getValueAt(it, "c") != null }, "$join $next")
        }
        // among texts, and with a text of the same look
        val mixed = columnStoreOf("x" to dataColumnOf(Any::class, listOf(1, 1.0, "1", "a", "a", true)))
        val others = columnStoreOf("x" to dataColumnOf(Any::class, listOf(1.0, "a")))
        val context = SqlContext().register("t", mixed).register("u", others)
        assertEquals(4, context.execute("SELECT DISTINCT x FROM t").rowCount)
        assertEquals(2, context.execute("SELECT x FROM t INTERSECT SELECT x FROM u").rowCount)
        assertEquals(listOf<Any?>("1", true), context.execute("SELECT x FROM t EXCEPT SELECT x FROM u").let { r -> r.rows().map { r.getValueAt(it, "x") } })
        // held as a dictionary, all its rows and some
        val coded = columnStoreOf("id" to dataColumnOf(1, 2, 3, 4, 5, 6), "x" to DictionaryColumn(intArrayOf(0, 1, 2, -1, 3, 4), listOf(1, 1.0, -0.0, 0, "a"), Any::class))
        for ((where, count) in listOf("" to 4, "WHERE id > 1" to 4, "WHERE id > 4" to 2)) {
            assertEquals(count, coded.sql("SELECT DISTINCT x FROM self $where").rowCount, where)
            assertEquals(count, coded.sql("SELECT x, COUNT(*) AS n FROM self $where GROUP BY x").rowCount, where)
        }
        assertEquals(listOf<Any?>(3, 5, 1, 2, 6, 4), coded.sql("SELECT id FROM self ORDER BY x, id").let { r -> r.rows().map { r.getValueAt(it, "id") } })
        // whole numbers that a Double does not hold stay apart
        val large = columnStoreOf("x" to column(Number::class, 9007199254740993L, 9007199254740992L, 9007199254740992.0))
        assertEquals(2, large.sql("SELECT DISTINCT x FROM self").rowCount)
        val largest = columnStoreOf("x" to column(Any::class, 9100000000000000000L, 9.1e18, Long.MIN_VALUE, Long.MIN_VALUE.toDouble(), 9.3e18, Double.NaN, Double.POSITIVE_INFINITY))
        assertEquals(5, largest.sql("SELECT DISTINCT x FROM self").rowCount)
    }

    /** What is above a UNION with a column of any values follows it in a live result, whatever they become. */
    @Test
    fun unionsOfAnyValuesLater() {
        val u = "(SELECT k FROM t UNION SELECT k FROM i)"
        val queries = listOf(
            u, "SELECT i.k FROM i JOIN $u u ON i.k = u.k", "SELECT k FROM i LEFT JOIN $u u USING (k)", "SELECT k, c FROM $u u FULL JOIN i USING (k)", "$u INTERSECT SELECT k FROM i",
            "SELECT k FROM i EXCEPT $u", "$u EXCEPT SELECT 9", "$u UNION SELECT 9", "$u UNION ALL SELECT 0.5", "SELECT k FROM t INTERSECT SELECT k FROM i UNION SELECT k FROM i",
            "SELECT i.k FROM i JOIN (SELECT k FROM t INTERSECT SELECT k FROM i) u ON i.k = u.k", "SELECT COALESCE(k, 7) AS k FROM $u u", "SELECT CAST(k AS DOUBLE) + 1 AS k FROM $u u",
            "SELECT MAX(k) AS k, COUNT(DISTINCT k) AS n FROM $u u", "SELECT k, COUNT(*) AS n FROM (SELECT k FROM t UNION ALL SELECT k FROM i) u GROUP BY k", "SELECT k FROM $u u WHERE k > 1",
            "WITH RECURSIVE r(k, n) AS (SELECT k, 0 FROM t UNION SELECT i.k, n + 1 FROM i, r WHERE n < 2) SELECT i.k, n FROM r JOIN i ON i.k = r.k",
            "WITH RECURSIVE r(k, n) AS (SELECT NULL, 0 UNION ALL SELECT t.k, n + 1 FROM t, r WHERE n < 1) SELECT k FROM r UNION SELECT k FROM i",
            // the class of the first rows is known, those of the steps are there only later
            "WITH RECURSIVE r(k, n) AS (SELECT k, 0 FROM i UNION ALL SELECT t.k, n + 1 FROM t, r WHERE n < 1) SELECT i.c, r.k, n FROM i JOIN r ON i.k = r.k",
            "WITH RECURSIVE r(k, n) AS (SELECT 1, 0 UNION SELECT t.k, n + 1 FROM t, r WHERE n < 1) SELECT k FROM r UNION ALL SELECT 0.5",
            "WITH RECURSIVE r(k, n) AS (SELECT k, 0 FROM i UNION ALL SELECT u.k, n + 1 FROM $u u, r WHERE n < 1) SELECT SUM(CAST(k AS DOUBLE)) AS k FROM r",
            // taken over from the step before, so of a class of its own only from the second step on
            "WITH RECURSIVE r(p, k, n) AS (SELECT 0, 1, 0 UNION ALL SELECT r.k, t.k, n + 1 FROM r, t WHERE n < 2) SELECT i.c, r.p, n FROM r JOIN i ON i.k = r.p",
            "WITH RECURSIVE r(p, k, n) AS (SELECT 0, 1, 0 UNION ALL SELECT r.k, t.k, n + 1 FROM r, t WHERE n < 2) SELECT p AS k FROM r UNION ALL SELECT k FROM i",
        )
        fun table(vararg values: Any?) = AppendableDataFrame<String>(listOf("k" to Any::class)).apply { append(values.map { listOf(it) }) }
        for (first in listOf(listOf<Any?>(), listOf<Any?>(1, 2, null))) for (then in listOf<Any?>(1.0, 2.5, 3L, "a")) {
            val t = table(*first.toTypedArray())
            val context = SqlContext().register("t", t).register("i", columnStoreOf("k" to dataColumnOf(1, 3), "c" to dataColumnOf(10, 30)))
            fun read(frame: DataFrame<*, String, *>): List<Any?> {
                @Suppress("UNCHECKED_CAST") val f = frame as DataFrame<Any?, String, Any?>
                return f.columns().map { f.getColumnClass(it) } + f.rows().map { r -> f.columns().map { f.getValueAt(r, it) } }
            }
            val live = queries.map { q -> context.execute(q).also { read(it) } }
            // a text among them is no number
            for ((q, frame) in queries zip live) if (then !is String || "CAST" !in q) {
                if (t.rowCount == first.size) t.append(listOf(listOf(then)))
                assertEquals(read(context.execute(q)), read(frame), "$first then $then: $q")
            }
        }
        // a NULL has no class, wherever it comes from: the column is of that of the others, also of a table that changes
        val t = AppendableDataFrame<String>(listOf("id" to Int::class, "k" to Any::class)).apply { append(listOf(listOf(1, 2.5))) }
        val context = SqlContext().register("t", t)
        for (none in listOf("SELECT NULL AS x FROM t", "SELECT x FROM (SELECT NULL AS x, id FROM t) s", "SELECT x FROM (SELECT NULL AS x FROM t UNION SELECT NULL) s", "SELECT NULL AS x FROM t GROUP BY id", "SELECT NULL AS y FROM t ORDER BY id LIMIT 1",
            "SELECT NULL AS x FROM t UNION SELECT NULL FROM t UNION ALL SELECT NULL", "SELECT NULL AS x FROM t EXCEPT SELECT NULL FROM t UNION SELECT NULL", "SELECT NULL AS x FROM t UNION SELECT NULL ORDER BY x",
            "SELECT (NULL) AS x FROM t", "SELECT CASE WHEN id > 1 THEN NULL END AS x FROM t", "SELECT COALESCE(NULL, NULL) AS x FROM t", "SELECT NULLIF(NULL, 1) AS x FROM t", "SELECT MIN(NULL) AS x FROM t",
            "SELECT MAX(x) AS x FROM (SELECT NULL AS x, id FROM t) s GROUP BY id", "SELECT COALESCE(MAX(x), NULL) AS x FROM (SELECT NULL AS x FROM t) s", "SELECT COALESCE(x, NULL) AS x FROM (SELECT NULL AS x FROM t) s",
            "SELECT x FROM (SELECT NULL AS x FROM t) a FULL JOIN (SELECT NULL AS x FROM t) b USING (x)", "SELECT NULL AS x FROM t EXCEPT SELECT k FROM t",
            "WITH RECURSIVE r(x, n) AS (SELECT NULL, 0 FROM t UNION ALL SELECT x, n + 1 FROM r WHERE n < 2) SELECT x FROM r",
            "SELECT note AS x FROM hierarchy((SELECT id, NULL AS boss, NULL AS note FROM t), 'id', 'boss')")) {
            for (q in listOf("($none) UNION ALL SELECT id FROM t", "SELECT id AS x FROM t UNION ALL ($none)", "WITH n(x) AS ($none) SELECT x FROM n UNION ALL SELECT id FROM t")) {
                assertEquals(Int::class, context.execute(q).let { it.getColumnClass(it.columns().first()) }, q)
            }
        }
        assertEquals(Int::class, context.execute("WITH RECURSIVE r(id, p) AS (SELECT id, NULL FROM t UNION ALL SELECT r.id + 1, r.id FROM r WHERE r.id < 4) SELECT p FROM r").getColumnClass("p"))
        // in a step that also reads a table that changes, those of one that never does are known too
        val both = SqlContext().register("a", columnStoreOf("x" to dataColumnOf(Any::class, listOf<Any?>(1, 2.5)))).register("l", t)
        assertEquals(2, both.execute("WITH RECURSIVE r(n, s) AS (SELECT 0, 0.0 UNION ALL SELECT n + l.id, q.s FROM r, l, (SELECT SUM(x) AS s FROM (SELECT x FROM a UNION ALL SELECT x FROM a) z) q WHERE n < 1) SELECT * FROM r").rowCount)
        // JSON is read once
        val json = SqlContext().register("a", DataFrame.readJson("""[{"x": null}, {"x": null}]""")).register("b", DataFrame.readJson("""[{"x": 1.5}, {"x": 2}]"""))
        assertEquals(3.5, json.execute("SELECT SUM(x) AS s FROM (SELECT x FROM a UNION ALL SELECT x FROM b) u").let { it.getValueAt(it.rows().first(), "s") })
        // registered as a table too, and among the links of a way
        context.register("v", context.execute("SELECT NULL AS x, id FROM t"))
        assertEquals(Int::class, context.execute("SELECT x FROM v UNION ALL SELECT id FROM t").getColumnClass("x"))
        assertEquals(Int::class, context.execute("SELECT x FROM shortest_path((SELECT id, id + 1 AS next, NULL AS x FROM t), 'id', 'next', 1, 2) UNION ALL SELECT id FROM t").getColumnClass("x"))
        // but not a column of a function that is only named like one of the table given
        val tree = AppendableDataFrame<String>(listOf("id" to Any::class, "p" to Any::class)).apply { append(listOf(listOf(1, null), listOf(2.5, 1))) }
        assertEquals(listOf<Any?>(2.5, 1), SqlContext().register("h", tree).execute("SELECT descendant AS x FROM descendants((SELECT id, p, NULL AS descendant FROM h), 'id', 'p') UNION ALL SELECT 1").let { f -> f.rows().map { f.getValueAt(it, "x") } })
        // a step that cannot be tried, as the node to start from is not there yet
        for (first in listOf("NULL", "1")) for (from in listOf("distances(e, 'a', 'b', 1, length => 'w')", "distances(e, 'a', 'b', 1, length => 'w', nodes => (SELECT 1 AS id FROM e UNION SELECT 3 FROM e), key => 'id')")) {
            val e = AppendableDataFrame<String>(listOf("a" to Any::class, "b" to Any::class, "w" to Double::class))
            val ways = SqlContext().register("e", e)
            val q = "WITH RECURSIVE r(x, n) AS (SELECT $first, 0 FROM e UNION ALL SELECT d.distance, r.n + 1 FROM r CROSS JOIN $from d WHERE r.n < 1) SELECT x FROM r UNION ALL SELECT COUNT(*) FROM e"
            fun values(frame: DataFrame<Int, String, Any?>) = frame.rows().map { frame.getValueAt(it, "x") }
            val live = ways.execute(q).also { assertEquals(listOf<Any?>(0.0), values(it)) }
            e.append(listOf(listOf(1, 3, 1.5)))
            assertEquals(listOf(if (first == "1") 1.0 else null, 0.0, 1.5, 1.0), values(live), q)
            assertEquals(values(ways.execute(q)), values(live), q)
        }
        // a column of a class of its own keeps it, whatever the function will give, and one taken over from a node follows it
        run {
            val e = AppendableDataFrame<String>(listOf("a" to Any::class, "b" to Any::class))
            val ways = SqlContext().register("e", e).register("i", columnStoreOf("k" to dataColumnOf(1, 2, 3)))
            fun sum(frame: DataFrame<Int, String, Any?>) = frame.getValueAt(frame.rows().first(), "s")
            val count = "WITH RECURSIVE r(id, n) AS (SELECT 1, 0 UNION ALL SELECT d.node + 1, m.n + 1 FROM (SELECT MAX(n) AS n FROM r) m CROSS JOIN components(e, 'a', 'b', nodes => (SELECT k AS node FROM i JOIN r ON r.id = i.k + 9), key => 'node') d WHERE m.n < 1) SELECT SUM(n) AS s FROM r"
            assertEquals(0L, sum(ways.execute(count)))
            val q = "WITH RECURSIVE r(p, q, k, n) AS (SELECT NULL, NULL, 1, 0 UNION ALL SELECT r.q, c.node, c.node, n + r.k * 0 + 1 FROM r CROSS JOIN components(e, 'a', 'b') c WHERE n < 2) SELECT SUM(CAST(x AS DOUBLE)) AS s FROM (SELECT p AS x FROM r UNION ALL SELECT k FROM i) u"
            val live = ways.execute(q).also { assertEquals(6.0, sum(it)) }
            for (link in listOf(listOf(3, 4), listOf(1, 3), listOf(3, 4.5))) {
                e.append(listOf(link))
                assertEquals(sum(ways.execute(q)), sum(live), "$link")
            }
            assertEquals(56.0, sum(live))
        }
        // the frames that never change, whatever their columns are declared as
        val list = ListDataFrame(listOf(1, 2), linkedMapOf("x" to Column<Int, Any?>(Any::class) { it + 0.5 }))
        assertEquals(4.0, SqlContext().register("a", list).register("i", columnStoreOf("x" to dataColumnOf(0))).execute("SELECT SUM(x) AS s FROM (SELECT x FROM a UNION ALL SELECT x FROM i) u").let { it.getValueAt(it.rows().first(), "s") })
        // the class of a node of a table function follows its values: matched in a live result all the same
        val links = AppendableDataFrame<String>(listOf("a" to Int::class, "b" to Double::class)).apply { append(listOf(listOf(1, 3.0))) }
        val nodes = SqlContext().register("t", links).register("i", columnStoreOf("k" to dataColumnOf(1, 3)))
        val matched = nodes.execute("SELECT node FROM components(t, 'a', 'b') INTERSECT SELECT k FROM i").also { assertEquals(2, it.rowCount) }
        links.append(listOf(listOf(1, 2.5)))
        assertEquals(2, matched.rowCount)
        // and those of a table that never changes are known: of numbers, or of none
        val still = SqlContext().register("n", columnStoreOf("x" to dataColumnOf(Any::class, listOf<Any?>(null, null)))).register("a", columnStoreOf("x" to dataColumnOf(Any::class, listOf<Any?>(1, 2.5))))
        assertEquals(4.5, still.execute("SELECT SUM(x) AS s FROM (SELECT x FROM n UNION ALL SELECT x FROM a UNION ALL SELECT 1) u").let { it.getValueAt(it.rows().first(), "s") })
    }

    /** A number of another class written into a column after the query. */
    @Test
    fun numbersOfSeveralClassesLater() {
        val t = MutableColumnStoreDataFrame(columnStoreOf("id" to dataColumnOf(1, 2, 3), "x" to dataColumnOf(Any::class, listOf(1, 2, 3))))
        val context = SqlContext().register("t", t).register("u", columnStoreOf("x" to dataColumnOf(2, 7)))
        val groups = context.execute("SELECT x, COUNT(*) AS n FROM t GROUP BY x")
        val common = context.execute("SELECT x FROM t INTERSECT SELECT x FROM u")
        val rest = context.execute("SELECT x FROM t EXCEPT SELECT x FROM u")
        val all = context.execute("SELECT x FROM t UNION SELECT x FROM u")
        val twice = context.execute("(SELECT x FROM t UNION SELECT x FROM u) INTERSECT SELECT x FROM u")
        val none = context.execute("SELECT x FROM u EXCEPT SELECT x FROM (SELECT x FROM t UNION SELECT x FROM u) q")
        fun both() = assertEquals(listOf(2, 0), listOf(twice.rowCount, none.rowCount))
        both()
        assertEquals(listOf(3, 1, 2, 4), listOf(groups.rowCount, common.rowCount, rest.rowCount, all.rowCount))
        t.setValueAt(0, "x", 2.0)
        both()
        assertEquals(listOf(2, 1, 1, 3), listOf(groups.rowCount, common.rowCount, rest.rowCount, all.rowCount))
        t.setValueAt(1, "x", 7.0)
        assertEquals(listOf(3, 2, 1, 3), listOf(groups.rowCount, common.rowCount, rest.rowCount, all.rowCount))
        t.setValueAt(2, "x", "b")
        assertEquals(listOf(3, 2, 1, 3), listOf(groups.rowCount, common.rowCount, rest.rowCount, all.rowCount))
    }

    /** A CASE, a function or a number as a condition. */
    @Test
    fun valuesAsConditions() {
        assertEquals(listOf<Any?>(2, 3, 4, 5), ids("NOT COALESCE(a, FALSE)"))
        assertEquals(listOf<Any?>(1, 4, 5), ids("COALESCE(a, FALSE) OR b"))
        assertEquals(listOf<Any?>(5), ids("b AND CASE WHEN i > 1 THEN TRUE ELSE FALSE END"))
        assertEquals(listOf<Any?>(2, 5), ids("NOT CASE WHEN i > 0 THEN a END"))
        assertEquals(listOf<Any?>(1, 2, 5), ids("i"))
        assertEquals(listOf<Any?>(4), ids("NOT i"))
        assertEquals(listOf<Any?>(4), ids("NOT i OR j = 7"))
        assertFailsWith<SqlException> { ids("s") }
        assertFailsWith<SqlException> { ids("NOT UPPER(s)") }
        // nulls are not equal, in a CASE of a value either
        assertEquals(listOf<Any?>(0, 0, 0, 0, 0), values("CASE a WHEN b THEN 1 ELSE 0 END"))
        assertEquals(listOf<Any?>("x", "y", "z", "z", "z"), values("CASE i WHEN 1 THEN 'x' WHEN j + 1 THEN 'y' ELSE 'z' END"))
        // the condition of a group, named as in the GROUP BY
        val groups = open.sql("SELECT COUNT(*) AS n FROM self GROUP BY i > 1 HAVING NOT (i > 1)")
        assertEquals(2, (groups.getValueAt(groups.rows().first(), "n") as Number).toInt())
    }

    /** NULL is of the class of what it stands among: no value is cut or left out for it. */
    @Test
    fun nullsAmongValues() {
        assertEquals(listOf<Any?>(1.25, 0.0, 2.5, 0.0, 0.0), values("COALESCE(CASE WHEN d < 0 THEN NULL ELSE d END, 0)"))
        assertEquals(Double::class, open.sql("SELECT CASE WHEN i > 0 THEN NULL ELSE d END AS v FROM self").getColumnClass("v"))
        assertEquals(listOf<Any?>(null, null, 3.5, 0.5, null), values("CASE WHEN i > 0 THEN NULL ELSE d END + 1"))
        assertEquals(listOf<Any?>(null, null, null, null, null), values("NULL + 1"))
        assertEquals(null, open.sql("SELECT SUM(NULL) AS v FROM self").getValueAt(0, "v"))
        // of numbers and texts, none is cut
        val mixed = columnStoreOf("m" to dataColumnOf(Any::class, listOf(1, 2.5, "x", null)))
        val filled = mixed.sql("SELECT COALESCE(m, 7) AS v FROM self")
        assertEquals(listOf<Any?>(1.0, 2.5, null, 7.0), filled.rows().map { filled.getValueAt(it, "v") })
        // a key of a join with a NULL among its numbers matches those of another class
        val longs = columnStoreOf("l" to dataColumnOf(1L, 2L, 5L))
        val context = SqlContext().register("t", open).register("u", longs)
        assertEquals(3, context.execute("SELECT t.id FROM t JOIN u ON CASE WHEN t.id < 9 THEN t.i ELSE NULL END = u.l").rowCount)
        val some = columnStoreOf("m" to dataColumnOf(Any::class, listOf(1, 2.0, null)))
        assertEquals(1, SqlContext().register("t", some).register("u", longs).execute("SELECT u.l FROM t JOIN u ON t.m = u.l WHERE u.l = 1").rowCount)
    }

    /** The greatest and the least of what is not null, of its class. */
    @Test
    fun greatestAndLeast() {
        assertEquals(listOf<Any?>(1, 2, 3, 0, 5), values("GREATEST(i, j)"))
        assertEquals(listOf<Any?>(1, 1, 3, 0, 5), values("LEAST(i, j)"))
        assertEquals(listOf<Any?>(1.25, 2.0, 2.5, 0.0, 5.0), values("GREATEST(i, d)"))
        assertEquals(listOf<Any?>("b", "b", "c", "b", "d"), values("GREATEST(s, 'b')"))
        assertEquals(listOf<Any?>(null, null, null, null, null), values("LEAST(NULL, NULL)"))
    }
}
