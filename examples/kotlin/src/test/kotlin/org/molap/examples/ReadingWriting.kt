/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.parquet.readParquet
import org.molap.parquet.writeParquet
import org.apache.arrow.memory.RootAllocator
import org.apache.arrow.vector.Float8Vector
import org.apache.arrow.vector.VarCharVector
import org.apache.arrow.vector.VectorSchemaRoot
import org.apache.arrow.vector.ipc.ArrowFileWriter
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKTReader
import org.molap.arrow.readArrowFile
import org.molap.csv.readCsv
import org.molap.csv.toCsv
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.filter
import org.molap.dataframe.select
import org.molap.dataframe.take
import org.molap.excel.readExcel
import org.molap.excel.writeExcel
import org.molap.jdbc.DatabaseSource
import org.molap.jdbc.JdbcConnections
import org.molap.jdbc.read
import org.molap.json.readJson
import org.molap.json.toJson
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.channels.Channels
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ReadingWriting {
    private val sales = Data.sales()
    private val folder = kotlin.io.path.createTempDirectory("molap-examples").toFile().also { it.deleteOnExit() }

    @Test
    fun csv() {
        val file = File(folder, "sales.csv").apply { writeText(Data.salesCsv) }
        // tag::csv[]
        val sales = DataFrame.readCsv(file.readText())
        val semicolons = DataFrame.readCsv("city;units\nZurich;3\nBern;4", delimiter = ';')

        val text = sales.select("city", "units").take(2).toCsv()
        // city,units
        // Zurich,3
        // Geneva,10
        // end::csv[]
        assertEquals(2, semicolons.rowCount)
        assertEquals("city,units\nZurich,3\nGeneva,10\n", text.replace("\r\n", "\n"))
    }

    @Test
    fun json() {
        // tag::json[]
        val json = sales.select("city", "units").take(2).toJson()
        // [{"city":"Zurich","units":3},{"city":"Geneva","units":10}]

        val back = ColumnStoreDataFrame.readJson(json)
        // end::json[]
        assertEquals("""[{"city":"Zurich","units":3},{"city":"Geneva","units":10}]""", json.replace(Regex("\\s"), ""))
        assertEquals(10, back.getValueAt(1, "units"))
    }

    @Test
    fun parquet() {
        val file = File(folder, "sales.parquet")
        // tag::parquet[]
        sales.writeParquet(file)

        val again = DataFrame.readParquet(file)
        // end::parquet[]
        assertEquals(12, again.rowCount)
        assertEquals(sales.columns().toList(), again.columns().toList())
        assertEquals(1200.0, again.getValueAt(0, "price"))
    }

    @Test
    fun geoParquet() {
        val file = File(folder, "cities.parquet")
        // tag::geoparquet[]
        val wkt = WKTReader()
        val cities = columnStoreOf(
            "city" to dataColumnOf("Zurich", "Geneva"),
            "geometry" to dataColumnOf(Geometry::class, listOf(wkt.read("POINT (8.54 47.37)"), wkt.read("POINT (6.14 46.20)"))),
        )
        // a column of geometries is written as GeoParquet (WKB, with its "geo" metadata)
        cities.writeParquet(file)

        val again = DataFrame.readParquet(file)
        val zurich = again.getValueAt(0, "geometry") as Geometry
        // end::geoparquet[]
        assertEquals(8.54, zurich.coordinate!!.x, 1e-9)
    }

    @Test
    fun excel() {
        val file = File(folder, "sales.xlsx")
        // tag::excel[]
        sales.writeExcel(file, sheetName = "Sales")

        val again = DataFrame.readExcel(file, sheetName = "Sales")
        // end::excel[]
        assertEquals(12, again.rowCount)
        assertEquals("Zurich", again.getValueAt(0, "city"))
    }

    @Test
    fun arrow() {
        val bytes = arrowFile()
        // tag::arrow[]
        val frame = ColumnStoreDataFrame.readArrowFile(bytes)     // or readArrowStream(input), readFeather(file)
        // end::arrow[]
        assertEquals(listOf("city", "price"), frame.columns().toList())
        assertEquals(650.0, frame.getValueAt(1, "price"))
    }

    @Test
    fun jdbc() {
        val file = sqliteFile()
        // tag::jdbc[]
        JdbcConnections.connect("jdbc:sqlite:${file.path}").use { database ->
            val big = database.read(DatabaseSource.Query("SELECT city, units FROM sales WHERE units > 5")).frame
            println(big.rowCount)                     // 4
        }
        // end::jdbc[]
        JdbcConnections.connect("jdbc:sqlite:${file.path}").use { database ->
            val big = database.read(DatabaseSource.Query("SELECT city, units FROM sales WHERE units > 5")).frame
            assertEquals(4, big.rowCount)
            assertTrue(big.filter { it["city"] == "Geneva" }.rowCount == 2)
        }
    }

    /** An Arrow IPC file of two columns, as pyarrow or another Arrow library writes it. */
    private fun arrowFile(): ByteArray = RootAllocator().use { allocator ->
        val city = VarCharVector("city", allocator)
        val price = Float8Vector("price", allocator)
        VectorSchemaRoot.of(city, price).use { root ->
            val out = ByteArrayOutputStream()
            ArrowFileWriter(root, null, Channels.newChannel(out)).use { writer ->
                writer.start()
                root.allocateNew()
                city.setSafe(0, "Zurich".toByteArray()); price.setSafe(0, 1200.0)
                city.setSafe(1, "Geneva".toByteArray()); price.setSafe(1, 650.0)
                root.rowCount = 2
                writer.writeBatch()
                writer.end()
            }
            out.toByteArray()
        }
    }

    /** A SQLite database with the table of sales. */
    private fun sqliteFile(): File {
        val file = File(folder, "sales.sqlite")
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { connection ->
            connection.createStatement().use { s ->
                s.execute("CREATE TABLE sales (city TEXT, product TEXT, units INTEGER, price REAL)")
                for (row in sales.rows()) {
                    s.execute("INSERT INTO sales VALUES ('${sales.getValueAt(row, "city")}', '${sales.getValueAt(row, "product")}', ${sales.getValueAt(row, "units")}, ${sales.getValueAt(row, "price")})")
                }
            }
        }
        return file
    }
}
