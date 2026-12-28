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

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class Filtering {
    private final DataFrame<Integer, String, Object> sales =
            ReadCsvKt.readCsv(DataFrame.Companion, Data.salesCsv(), ',', new BasicAutoConverter());

    @Test
    void filter() {
        // tag::filter[]
        // a row predicate: the row reads its cells by column (get, or double/int unboxed)
        var laptops = OperationsKt.filter(sales, row -> row.get("product").equals("Laptop"));
        // end::filter[]
        assertEquals(4, laptops.getRowCount());
        // a filter is a view: it keeps the row keys of its source
        var rows = new ArrayList<Integer>();
        laptops.rows().forEach(rows::add);
        assertEquals(List.of(0, 4, 6, 11), rows);
    }

    @Test
    void filterDouble() {
        // tag::filter-double[]
        // a predicate on the values of one column, read unboxed
        var bigOrders = OperationsKt.filterDouble(sales, "units", units -> units >= 5);
        // end::filter-double[]
        assertEquals(5, bigOrders.getRowCount());
        assertArrayEquals(new Object[]{"Geneva", "Zurich", "Zurich", "Geneva", "Basel"},
                ColumnSliceKt.readValues(bigOrders, "city"));
    }

    @Test
    void selectColumns() {
        // tag::select-columns[]
        var cityAndUnits = OperationsKt.select(sales, "city", "units");
        var withoutDate = OperationsKt.remove(sales, "date");
        // end::select-columns[]
        assertEquals(2, cityAndUnits.getColumnCount());
        assertEquals(5, withoutDate.getColumnCount());
    }

    @Test
    void head() {
        // tag::head[]
        var firstThree = OperationsKt.head(sales, 3);
        var lastTwo = OperationsKt.tail(sales, 2);
        // end::head[]
        assertEquals(3, firstThree.getRowCount());
        assertArrayEquals(new Object[]{"Lausanne", "Basel"}, ColumnSliceKt.readValues(lastTwo, "city"));
    }
}
