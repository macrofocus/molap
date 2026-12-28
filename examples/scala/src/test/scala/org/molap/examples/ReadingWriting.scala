/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.parquet.ParquetFilesKt
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.api.Frame
import org.molap.convert.BasicAutoConverter
import org.molap.csv.{ReadCsvKt, WriteCsvColumnsKt}
import org.molap.dataframe.{ColumnStoreDataFrame, DataFrame, OperationsKt}
import org.molap.json.ColumnStoreJsonKt

import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import java.nio.file.Files

class ReadingWriting:
  private val sales = Data.sales()

  @Test def csv(): Unit =
    val file = Files.createTempFile("sales", ".csv")
    Files.writeString(file, Data.salesCsv)
    // tag::csv[]
    val sales = ReadCsvKt.readCsv(DataFrame.Companion, Files.readString(file), ',', BasicAutoConverter())
    val semicolons = ReadCsvKt.readCsv(DataFrame.Companion, "city;units\nZurich;3\nBern;4", ';', BasicAutoConverter())

    val text = WriteCsvColumnsKt.toCsv(OperationsKt.take(OperationsKt.select(sales, "city", "units"), 2), ',')
    // city,units
    // Zurich,3
    // Geneva,10
    // end::csv[]
    Files.delete(file)
    assertEquals(2, semicolons.getRowCount)
    assertEquals("city,units\nZurich,3\nGeneva,10\n", text.replace("\r\n", "\n"))

  @Test def json(): Unit =
    // tag::json[]
    val json = ColumnStoreJsonKt.toJson(OperationsKt.take(OperationsKt.select(sales, "city", "units"), 2))
    // [{"city":"Zurich","units":3},{"city":"Geneva","units":10}]

    val back = ColumnStoreJsonKt.readJson(ColumnStoreDataFrame.Companion, json)
    // end::json[]
    assertEquals("""[{"city":"Zurich","units":3},{"city":"Geneva","units":10}]""", json.replaceAll("\\s", ""))
    assertEquals(10, back.getValueAt(1, "units"))

  @Test def parquet(): Unit =
    // tag::parquet[]
    val file = Files.createTempFile("sales", ".parquet").toFile
    // the options, the metadata and the size of the row groups: Kotlin's defaults, passed explicitly
    ParquetFilesKt.writeParquet(sales, file, org.molap.parquet.ParquetOptions(), java.util.Map.of(), 128L << 20)

    val again = ParquetFilesKt.readParquet(DataFrame.Companion, file)
    // end::parquet[]
    file.delete()
    assertEquals(12, again.getRowCount)
    assertEquals(1200.0, again.getValueAt(0, "price"))

  @Test def frameIo(): Unit =
    // tag::frame-io[]
    // org.molap.api.Frame reads and writes text and bytes
    val frame = Frame.Companion.readCsv(Data.salesCsv, ',')
    val csv: String = frame.head(2).toCsv(',')
    val json: String = frame.select("city", "units").head(2).toJson()
    val parquet: Array[Byte] = frame.toParquet()

    val back = Frame.Companion.readJson(json)
    val fromParquet = ParquetFilesKt.readParquet(DataFrame.Companion, ByteArrayInputStream(parquet))
    // end::frame-io[]
    assertEquals(3, csv.linesIterator.size)
    assertEquals(2, back.getRowCount)
    assertEquals(12, fromParquet.getRowCount)
    assertEquals("Basel", fromParquet.getValueAt(11, "city"))
