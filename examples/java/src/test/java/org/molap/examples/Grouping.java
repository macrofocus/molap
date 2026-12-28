/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples;

import kotlin.Unit;
import org.junit.jupiter.api.Test;
import org.molap.convert.BasicAutoConverter;
import org.molap.csv.ReadCsvKt;
import org.molap.dataframe.ColumnSliceKt;
import org.molap.dataframe.DataFrame;
import org.molap.dataframe.GroupByKt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class Grouping {
    private final DataFrame<Integer, String, Object> sales =
            ReadCsvKt.readCsv(DataFrame.Companion, Data.salesCsv(), ',', new BasicAutoConverter());

    @Test
    void groupBySum() {
        // tag::group-by-sum[]
        // a row per region, in the order the regions first appear; the sum of an Int column is a Long
        var unitsByRegion = GroupByKt.groupBy(sales, "region").sum("units");
        // end::group-by-sum[]
        assertArrayEquals(new Object[]{"East", "West", "Central", "North"}, ColumnSliceKt.readValues(unitsByRegion, "region"));
        assertArrayEquals(new Object[]{15L, 22L, 8L, 10L}, ColumnSliceKt.readValues(unitsByRegion, "units"));
    }

    @Test
    void groupByAggregate() {
        // tag::group-by-aggregate[]
        // the Kotlin block GroupAggregations.() -> Unit is a lambda that returns Unit.INSTANCE;
        // each aggregation names its source column and its result column
        var byProduct = GroupByKt.groupBy(sales, "product").aggregate(a -> {
            a.sum("units", "units");
            a.mean("price", "average price");
            a.count("orders");
            a.countDistinct("city", "cities");
            return Unit.INSTANCE;
        });
        // end::group-by-aggregate[]
        assertArrayEquals(new Object[]{"Laptop", "Phone", "Tablet"}, ColumnSliceKt.readValues(byProduct, "product"));
        assertArrayEquals(new Object[]{8L, 32L, 15L}, ColumnSliceKt.readValues(byProduct, "units"));
        assertArrayEquals(new Object[]{4, 5, 3}, ColumnSliceKt.readValues(byProduct, "orders"));
        assertArrayEquals(new Object[]{4, 5, 3}, ColumnSliceKt.readValues(byProduct, "cities"));
        assertEquals(650.0, byProduct.getValueAt(1, "average price"));
    }
}
