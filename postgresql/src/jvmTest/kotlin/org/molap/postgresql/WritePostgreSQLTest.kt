/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.postgresql

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.Assume.assumeTrue
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKTReader
import org.molap.dataframe.DataFrame
import org.molap.dataframe.ListDataFrameBuilder
import org.molap.datetime.DateTimeTz
import kotlinx.datetime.TimeZoneContext
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.time.Instant

/** Data frames appended to tables of PostgreSQL, made or extended first; skipped without `molap.postgresql.url`. */
class WritePostgreSQLTest {
    private val url = System.getProperty("molap.postgresql.url")
    private val database by lazy { Database.connect(url, driver = "net.postgis.jdbc.DriverWrapperLW") }

    // Another table for each test: the tables made are remembered by their name
    private val table = "molap_test_${System.nanoTime()}"

    @BeforeTest
    fun needsADatabase() = assumeTrue("No molap.postgresql.url", url != null)

    @AfterTest
    fun dropTable() {
        if (url != null) execute("DROP TABLE IF EXISTS $table")
    }

    private fun execute(sql: String) = transaction(database) { exec(sql) }

    /** The rows of the query [sql], the values of each separated by a bar. */
    private fun query(sql: String): List<String> = transaction(database) {
        exec(sql) { rows ->
            buildList { while (rows.next()) add((1..rows.metaData.columnCount).joinToString("|") { rows.getString(it) ?: "null" }) }
        }!!
    }

    private fun columns() = query("SELECT column_name, data_type FROM information_schema.columns WHERE table_name = '$table' ORDER BY ordinal_position")

    private fun indices() = query("SELECT indexdef FROM pg_indexes WHERE tablename = '$table'").map { it.substringAfter("USING ") }.sorted()

    private fun frame(): DataFrame<*, *, *> = ListDataFrameBuilder<Int, String>(listOf(1, 2)).apply {
        column<String>("name") { "n$it" }
        column<Int>("number") { it }
        column<Double>("value") { it / 2.0 }
        column<Geometry>("place") { WKTReader().read("POINT ($it 47)") }
    }.build()

    @Test
    fun aTableIsMade() {
        frame().appendPostgreSQL(database, table)
        assertEquals(listOf("name|character varying", "number|integer", "value|double precision", "place|USER-DEFINED"), columns())
        assertEquals(listOf("btree (name)", "gist (place)"), indices())
        assertEquals(listOf("n1|1|0.5|POINT(1 47)", "n2|2|1|POINT(2 47)"), query("SELECT name, number, value, ST_AsText(place) FROM $table ORDER BY number"))
    }

    @Test
    fun aTableIsExtendedAndKeepsItsOwn() {
        execute("CREATE TABLE $table (number INT NULL, remark TEXT NULL)")
        execute("CREATE INDEX ${table}_remark ON $table (remark)")
        execute("INSERT INTO $table VALUES (0, 'kept')")
        frame().appendPostgreSQL(database, table)
        assertEquals(listOf("number|integer", "remark|text", "name|character varying", "value|double precision", "place|USER-DEFINED"), columns())
        assertEquals(listOf("btree (name)", "btree (remark)", "gist (place)"), indices())
        assertEquals(listOf("0|kept|null", "1|null|n1", "2|null|n2"), query("SELECT number, remark, name FROM $table ORDER BY number"))
    }

    @Test
    fun nothingChangesWhenAStepFails() {
        execute("CREATE TABLE $table (number INT NULL)")
        // Takes the name of the index of the column name, which is made after the columns
        execute("CREATE SEQUENCE ${table}_name")
        try {
            assertFails { frame().appendPostgreSQL(database, table) }
            assertEquals(listOf("number|integer"), columns())
        } finally {
            execute("DROP SEQUENCE ${table}_name")
        }
    }

    private fun hour(hour: Int) = DateTimeTz(Instant.parse("2026-12-27T00:00:00Z") + kotlin.time.Duration.parse("${hour}h"), TimeZoneContext.System.get("Europe/Zurich"))

    /** Rows at these [hours] (UTC), with their time once as a date with a time and once as an instant. */
    private fun hours(remark: String, hours: List<Int>): DataFrame<*, *, *> = ListDataFrameBuilder<Int, String>(hours).apply {
        column<String>("remark") { remark }
        column<DateTimeTz>("at") { hour(it) }
        column<Instant>("instant") { hour(it).datetime }
    }.build()

    private fun remarks() = query("SELECT extract(hour FROM at)::int, remark FROM $table ORDER BY at, remark")

    @Test
    fun theRowsOfARangeOfTimeAreReplaced() {
        for (column in listOf("at", "instant")) {
            val exposed = createTableInDatabase(database, table, hours("old", emptyList()))
            insertIntoDynamicTable(database, exposed, hours("old", listOf(1, 2, 3, 4, 5)))
            replaceIntoDynamicTable(database, exposed, hours("new", listOf(2, 3, 4)), column, hour(2), hour(4))
            assertEquals(listOf("1|old", "2|new", "3|new", "4|new", "5|old"), remarks(), column)
            // No row to insert: those of the range are deleted all the same
            replaceIntoDynamicTable(database, exposed, hours("none", emptyList()), column, hour(4), hour(5))
            assertEquals(listOf("1|old", "2|new", "3|new"), remarks(), column)
            dropTable()
        }
    }

    @Test
    fun nothingIsReplacedByAColumnWithoutTimes() {
        val exposed = createTableInDatabase(database, table, hours("old", emptyList()))
        insertIntoDynamicTable(database, exposed, hours("old", listOf(1)))
        for (column in listOf("remark", "missing")) {
            assertFailsWith<IllegalArgumentException> { replaceIntoDynamicTable(database, exposed, hours("new", listOf(1)), column, hour(0), hour(2)) }
        }
        assertEquals(listOf("1|old"), remarks())
    }
}
