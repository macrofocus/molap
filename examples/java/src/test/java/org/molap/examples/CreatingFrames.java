/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples;

import kotlin.Pair;
import org.junit.jupiter.api.Test;
import org.molap.dataframe.ColumnStoreBuilder;
import org.molap.dataframe.ColumnStoreDataFrameKt;
import org.molap.dataframe.ConstructionKt;
import org.molap.dataframe.DataColumnKt;

import java.util.List;

import static kotlin.jvm.JvmClassMappingKt.getKotlinClass;
import static org.junit.jupiter.api.Assertions.assertEquals;

class CreatingFrames {
    @Test
    void fromValues() {
        // tag::from-values[]
        // dataFrameOf(...) returns a header; invoke(...) takes the values row after row
        var df = ConstructionKt.dataFrameOf("city", "population", "area").invoke(
                "Zurich", 443_037, 87.88,
                "Geneva", 209_061, 15.93,
                "Basel", 177_571, 23.91);
        // end::from-values[]
        assertEquals(3, df.getRowCount());
        assertEquals(getKotlinClass(Integer.class), df.getColumnClass("population"));
        assertEquals(209_061, df.getValueAt(1, "population"));
    }

    @Test
    void builder() {
        // tag::builder[]
        // the class of each column is a KClass: getKotlinClass(Double.class)
        var df = new ColumnStoreBuilder<String>(
                new Pair<>("product", getKotlinClass(String.class)),
                new Pair<>("price", getKotlinClass(Double.class)),
                new Pair<>("stock", getKotlinClass(Integer.class)))
                .addRow("Laptop", 1200.0, 14)
                .addRow("Phone", 650.0, 31)
                .addRow("Tablet", 480.0, null)
                .build();
        // end::builder[]
        assertEquals(3, df.getRowCount());
        assertEquals(650.0, df.getValueAt(1, "price"));
        assertEquals(null, df.getValueAt(2, "stock"));
    }

    @Test
    void fromColumns() {
        // tag::from-columns[]
        // one typed column per name: doubles and ints held unboxed, strings in a dictionary
        var df = ColumnStoreDataFrameKt.columnStoreOf(
                new Pair<>("city", DataColumnKt.dataColumnOf(getKotlinClass(String.class), List.of("Zurich", "Geneva", "Basel"))),
                new Pair<>("area", DataColumnKt.doubleColumnOf(87.88, 15.93, 23.91)),
                new Pair<>("cantons", DataColumnKt.intColumnOf(1, 1, 2)));
        // end::from-columns[]
        assertEquals(3, df.getRowCount());
        assertEquals(23.91, df.getValueAt(2, "area"));
        assertEquals("Geneva", df.getValueAt(1, "city"));
    }
}
