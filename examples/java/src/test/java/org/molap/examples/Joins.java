/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples;

import kotlin.Pair;
import org.junit.jupiter.api.Test;
import org.molap.convert.BasicAutoConverter;
import org.molap.csv.ReadCsvKt;
import org.molap.dataframe.ColumnSliceKt;
import org.molap.dataframe.ConstructionKt;
import org.molap.dataframe.DataFrame;
import org.molap.dataframe.OperationsKt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class Joins {
    private final DataFrame<Integer, String, Object> sales =
            ReadCsvKt.readCsv(DataFrame.Companion, Data.salesCsv(), ',', new BasicAutoConverter());

    // tag::cantons[]
    private final DataFrame<Integer, String, Object> cantons = ConstructionKt.dataFrameOf("city", "canton").invoke(
            "Zurich", "ZH",
            "Geneva", "GE",
            "Bern", "BE",
            "Lausanne", "VD");
    // end::cantons[]

    @Test
    void innerJoin() {
        // tag::inner-join[]
        // the keys to join on are an array (followed by the suffixes of the columns both sides have)
        var joined = OperationsKt.innerJoin(sales, cantons, new String[]{"city"}, new Pair<>("", "_right"));
        // end::inner-join[]
        // Basel and Lucerne have no canton in the table: their 3 rows are left out
        assertEquals(9, joined.getRowCount());
        assertEquals("ZH", joined.getValueAt(0, "canton"));
    }

    @Test
    void leftJoin() {
        // tag::left-join[]
        var joined = OperationsKt.leftJoin(sales, cantons, new String[]{"city"}, new Pair<>("", "_right"));
        var noCanton = OperationsKt.filter(joined, row -> row.get("canton") == null);
        // end::left-join[]
        assertEquals(12, joined.getRowCount());
        assertArrayEquals(new Object[]{"Basel", "Lucerne", "Basel"}, ColumnSliceKt.readValues(noCanton, "city"));
    }

    @Test
    void filterJoin() {
        // tag::filter-join[]
        // semi join: the sales in a city of the table, with their own columns only; anti join: the others
        var inTable = OperationsKt.filterJoin(sales, cantons, "city");
        var notInTable = OperationsKt.excludeJoin(sales, cantons, "city");
        // end::filter-join[]
        assertEquals(9, inTable.getRowCount());
        assertEquals(sales.getColumnCount(), inTable.getColumnCount());
        assertEquals(3, notInTable.getRowCount());
    }
}
