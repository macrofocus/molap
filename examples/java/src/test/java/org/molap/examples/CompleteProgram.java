/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

// tag::complete[]
import kotlin.Unit;
import org.molap.convert.BasicAutoConverter;
import org.molap.csv.ReadCsvKt;
import org.molap.dataframe.ColumnSliceKt;
import org.molap.dataframe.DataFrame;
import org.molap.dataframe.GroupByKt;
import org.molap.dataframe.OperationsKt;

public class CompleteProgram {
    /** The units and the average price of each product, of the orders of at least 2 units, the largest first. */
    static DataFrame<Integer, String, Object> unitsByProduct(String csv) {
        var sales = ReadCsvKt.readCsv(DataFrame.Companion, csv, ',', new BasicAutoConverter());
        var several = OperationsKt.filter(sales, row -> ((Number) row.get("units")).intValue() >= 2);
        var byProduct = GroupByKt.groupBy(several, "product").aggregate(a -> {
            a.sum("units", "units");
            a.mean("price", "average price");
            return Unit.INSTANCE;
        });
        return OperationsKt.sortByDescending(byProduct, "units");
    }

    public static void main(String[] args) {
        var products = unitsByProduct("product,units,price\nLaptop,3,1200.0\nPhone,10,650.0\nPhone,1,600.0\nTablet,4,480.0");
        for (Integer row : products.rows()) {
            System.out.println(products.getValueAt(row, "product") + ": " + products.getValueAt(row, "units"));
        }
        Object[] names = ColumnSliceKt.readValues(products, "product");     // [Phone, Tablet, Laptop]
    }
    // end::complete[]

    /** A whole program, imports included, for the documentation of coding agents (src/docs/llms). */
    @Test
    void products() {
        var products = unitsByProduct("product,units,price\nLaptop,3,1200.0\nPhone,10,650.0\nPhone,1,600.0\nTablet,4,480.0");
        assertArrayEquals(new Object[]{"Phone", "Tablet", "Laptop"}, ColumnSliceKt.readValues(products, "product"));
        assertArrayEquals(new Object[]{10L, 4L, 3L}, ColumnSliceKt.readValues(products, "units"));
        main(new String[0]);
    }
}
