/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples;

import org.junit.jupiter.api.Test;
import org.molap.convert.BasicAutoConverter;
import org.molap.csv.ReadCsvKt;
import org.molap.csv.WriteCsvColumnsKt;
import org.molap.dataframe.ColumnStoreDataFrame;
import org.molap.dataframe.ConstructionKt;
import org.molap.dataframe.DataFrame;
import org.molap.json.ColumnStoreJsonKt;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReadingWriting {
    @Test
    void fromCsv() {
        String text = Data.salesCsv();
        // tag::from-csv[]
        // DataFrame.readCsv is an extension of the companion: its first argument is DataFrame.Companion,
        // and Java passes every argument (no defaults): the delimiter and the converter of the column types
        var sales = ReadCsvKt.readCsv(DataFrame.Companion, text, ',', new BasicAutoConverter());
        System.out.println(sales.getRowCount()); // 12
        // end::from-csv[]
        assertEquals(12, sales.getRowCount());
        var columns = new java.util.ArrayList<String>();
        sales.columns().forEach(columns::add);
        assertEquals(List.of("date", "region", "city", "product", "units", "price"), columns);
        assertEquals(1200.0, sales.getValueAt(0, "price"));
    }

    /** The delimiter and the converter may be left out since 2027.1.0; the samples show it once that version is published. */
    @Test
    void fromCsvWithDefaults() {
        var sales = ReadCsvKt.readCsv(DataFrame.Companion, Data.salesCsv());
        assertEquals(12, sales.getRowCount());
        assertEquals(1200.0, sales.getValueAt(0, "price"));
        var store = ReadCsvKt.readCsv(ColumnStoreDataFrame.Companion, "city;units\nZurich;3", ';');
        assertEquals(3, store.getValueAt(0, "units"));
    }

    @Test
    void toCsv() {
        var df = ConstructionKt.dataFrameOf("city", "population").invoke("Zurich", 443_037, "Geneva", 209_061);
        // tag::to-csv[]
        String csv = WriteCsvColumnsKt.toCsv(df, ',');
        // city,population
        // Zurich,443037
        // Geneva,209061
        // end::to-csv[]
        assertEquals(List.of("city,population", "Zurich,443037", "Geneva,209061"), csv.lines().toList());
    }

    @Test
    void toJson() {
        var df = ConstructionKt.dataFrameOf("city", "population").invoke("Zurich", 443_037, "Geneva", 209_061);
        // tag::to-json[]
        String json = ColumnStoreJsonKt.toJson(df);
        // end::to-json[]
        System.out.println(json);
        assertTrue(json.contains("Zurich") && json.contains("443037"), json);
        var back = ColumnStoreJsonKt.readJson(org.molap.dataframe.ColumnStoreDataFrame.Companion, json);
        assertEquals(2, back.getRowCount());
        assertEquals("Geneva", back.getValueAt(1, "city"));
    }
}
