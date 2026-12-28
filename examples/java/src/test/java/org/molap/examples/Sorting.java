/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples;

import org.junit.jupiter.api.Test;
import org.molap.convert.BasicAutoConverter;
import org.molap.csv.ReadCsvKt;
import org.molap.dataframe.ColumnSliceKt;
import org.molap.dataframe.DataFrame;
import org.molap.dataframe.OperationsKt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class Sorting {
    private final DataFrame<Integer, String, Object> sales =
            ReadCsvKt.readCsv(DataFrame.Companion, Data.salesCsv(), ',', new BasicAutoConverter());

    @Test
    void sortBy() {
        // tag::sort-by[]
        var byCity = OperationsKt.sortBy(sales, "city");
        // end::sort-by[]
        assertEquals("Basel", byCity.getValueAt(byCity.getRowKey(0), "city"));
        assertEquals("Zurich", byCity.getValueAt(byCity.getRowKey(11), "city"));
    }

    @Test
    void sortDescending() {
        // tag::sort-descending[]
        var mostUnitsFirst = OperationsKt.sortByDescending(sales, "units");
        // end::sort-descending[]
        assertEquals(10, mostUnitsFirst.getValueAt(mostUnitsFirst.getRowKey(0), "units"));
    }

    @Test
    void sortMultiKey() {
        // tag::sort-multi-key[]
        // column by column: the receiver of the Kotlin DSL is the lambda's parameter
        var sorted = OperationsKt.sortBy(sales, by -> by.asc("product").and(by.desc("units")));
        // end::sort-multi-key[]
        assertArrayEquals(new Object[]{3, 2, 2, 1}, ColumnSliceKt.readValues(OperationsKt.head(sorted, 4), "units"));
        assertEquals("Laptop", sorted.getValueAt(sorted.getRowKey(0), "product"));
    }
}
