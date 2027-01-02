/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.ComputedFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.NumberedDataFrame

/**
 * SQL queries over data frames registered under names, as Polars' `SQLContext`:
 *
 * ```
 * val ctx = SqlContext().register("sales", sales).register("cities", cities)
 * ctx.execute("SELECT c.country, SUM(s.price * s.quantity) AS revenue FROM sales s JOIN cities c ON s.city = c.name GROUP BY 1 ORDER BY revenue DESC LIMIT 5")
 * ```
 *
 * Queries are SELECT statements: `SELECT [DISTINCT] expr [AS alias], … | * | t.*`, `FROM` a table, a subquery
 * `(SELECT …) AS s` or a WITH query, `[INNER | LEFT | RIGHT | FULL] JOIN … ON a.x = b.y [AND …]` or `USING (x, …)`,
 * `CROSS JOIN`, `WHERE`, `GROUP BY` (expressions, aliases or positions), `HAVING`, `ORDER BY` (expressions, aliases or
 * positions, `ASC`/`DESC`, `NULLS FIRST`/`LAST`, nulls last by default), `LIMIT`/`OFFSET`, `UNION [ALL]`, `EXCEPT`,
 * `INTERSECT`, `WITH [RECURSIVE] name AS (…)`. Expressions are those of MOLAP's language ([org.molap.expression.ExpressionParser]:
 * arithmetic, comparisons, AND/OR/NOT, CASE, IN, BETWEEN, IS NULL, LIKE, its functions) with `||`, `CAST(x AS DOUBLE |
 * VARCHAR | DATE | TIMESTAMP)`, `DATE '…'` and `ROUND(x, n)`; names in double quotes, backquotes or brackets. Aggregate
 * functions: `COUNT(*)`, `COUNT(x)`, `COUNT(DISTINCT x)`, `SUM`, `AVG`/`MEAN`, `MIN`, `MAX`, `MEDIAN`,
 * `STDDEV`/`STDDEV_SAMP`/`STD`, `STDDEV_POP`, `VARIANCE`/`VAR_SAMP`/`VAR`, `VAR_POP`, `FIRST`/`ANY_VALUE`, `LAST`,
 * `PERCENTILE_CONT(p) WITHIN GROUP (ORDER BY x)`, `QUANTILE(x, p)`/`QUANTILE_CONT(x, p)` (linear), of any expression;
 * SUM, MIN and MAX of several arguments are the functions of a row of MOLAP's language.
 *
 * Instants, dates and times without a zone, dates, and ISO texts are compared with each other, in conditions and as the keys of
 * joins, those without a zone in UTC; a text of the query that is no date or time is an error, one of a column null.
 *
 * A query is translated to the operations of MOLAP on whole columns (filters, computed columns, its grouping kernel,
 * joins on equal keys, sorts, distinct, concatenation), not interpreted row by row; its result is a view of the frames
 * registered where those operations give one (computed again when they change), its rows numbered from 0.
 *
 * A table in FROM can also be a function of a network, given by a table of links, or of a hierarchy: `components(links, 'from',
 * 'to')`, `strong_components`, `degrees`, `distances(links, 'from', 'to', start)`, `pagerank`, `centrality`, `cores`, `clustering`,
 * `communities`, `louvain`, `topological_order`, `quantities(links, 'from', 'to', of, 'quantity')`, `shortest_path(links, 'from',
 * 'to', start, end)`, `hierarchy(rows, 'id', 'parent')`, `descendants(rows, 'id', 'parent')`, with further arguments by their name,
 * such as `length => 'km'`: those of `org.molap.network`, as experimental as it is.
 *
 * A recursive query, `WITH RECURSIVE t AS (first UNION [ALL] next) …`, starts with the rows of its first query and adds what the next
 * one makes of the rows that came last, until there are none. It is stopped with an error after 100,000 steps, 50 million
 * rows or about 1 GB of values.
 *
 * Not supported (a [SqlException] says so): window functions, subqueries in expressions (`IN (SELECT …)`, `EXISTS`),
 * conditions of an outer join other than equalities, `GROUP BY ROLLUP/CUBE`, `DISTINCT` in aggregates other than
 * COUNT, `FILTER`, `NATURAL`, `ASOF`, `SEMI` and `ANTI` joins, statements other than SELECT.
 *
 * @author Luc Girardin
 */
class SqlContext() {
    private val frames = LinkedHashMap<String, DataFrame<*, String, *>>()

    /** A context with the [tables] registered under their names. */
    constructor(tables: Map<String, DataFrame<*, String, *>>) : this() {
        for ((name, frame) in tables) register(name, frame)
    }

    /** Registers the [frame] under the [name] (replacing any frame of that name); returns this context. */
    fun register(name: String, frame: DataFrame<*, String, *>): SqlContext {
        require(name.isNotBlank()) { "A table needs a name" }
        frames[name] = frame
        return this
    }

    /** Removes the frame registered under the [name]; whether there was one. */
    fun unregister(name: String): Boolean = frames.remove(name) != null

    /** The names of the frames registered, in the order of their registration. */
    fun tables(): List<String> = frames.keys.toList()

    /** The frame registered under the [name] (or one differing only by case), null if none. */
    fun table(name: String): DataFrame<*, String, *>? =
        frames[name] ?: frames.entries.filter { it.key.equals(name, ignoreCase = true) }.singleOrNull()?.value

    /**
     * The result of the [query], its rows numbered from 0.
     *
     * @throws SqlException if the query is not valid or not supported, with the position of the fault
     */
    fun execute(query: String): DataFrame<Int, String, Any?> {
        val tokens = SqlLexer(query).tokenize()
        val parsed = SqlParser(query, tokens).parseStatement()
        try {
            val executor = SqlExecutor(query, tokens) { table(it) }
            val result = executor.run(parsed)
            // known to a query that reads this one, registered as a table
            return numbered(result).also { (it as? AbstractDataFrame<*, *, *>)?.nullColumns = executor.nullsOf(result) }
        } catch (e: SqlException) {
            throw e
        } catch (e: IllegalArgumentException) {
            // a word of the language taken for a column by the expressions (a column named `when` unquoted): a
            // SqlException at the word, as the other errors of the query
            val message = e.message ?: throw e
            val name = UNKNOWN.find(message)?.groupValues?.get(1) ?: throw e
            val at = Regex("\\b${Regex.escape(name)}\\b", RegexOption.IGNORE_CASE).find(query)?.range?.first ?: 0
            // in SQL a column is quoted "when" (in the expressions [when])
            throw SqlException(message.replace(Regex(" in \"[^\"]*\";"), ";").replace(Regex("\\[([^\\]]*)\\]")) { "\"${it.groupValues[1]}\"" }, query, at)
        }
    }

    private companion object {
        val UNKNOWN = Regex("Unknown columns? '([^']+)'")
    }
}

/**
 * The result of the SQL [query] over this data frame, registered as the table [tableName] (`self` by default):
 * `df.sql("SELECT city, SUM(price) FROM self GROUP BY city")`. See [SqlContext].
 */
fun DataFrame<*, String, *>.sql(query: String, tableName: String = "self"): DataFrame<Int, String, Any?> =
    SqlContext().register(tableName, this).execute(query)

/** The [frame] with its rows numbered from 0: itself if they always are, as those of a filter are not after a change. */
@Suppress("UNCHECKED_CAST")
private fun numbered(frame: AnyFrame): DataFrame<Int, String, Any?> =
    if (frame is ComputedFrame<*> || (frame is ColumnStoreDataFrame<*, *> && frame.numbered)) frame as DataFrame<Int, String, Any?> else NumberedDataFrame(frame)
