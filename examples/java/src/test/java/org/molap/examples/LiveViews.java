/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples;

import org.junit.jupiter.api.Test;
import org.molap.convert.BasicAutoConverter;
import org.molap.csv.ReadCsvKt;
import org.molap.dataframe.ColumnStoreDataFrame;
import org.molap.dataframe.GroupByKt;
import org.molap.dataframe.MutableColumnStoreDataFrame;
import org.molap.dataframe.OperationsKt;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveViews {
    @Test
    void liveView() {
        var store = ReadCsvKt.readCsv(ColumnStoreDataFrame.Companion, Data.salesCsv(), ',', new BasicAutoConverter());
        // tag::live-view[]
        var table = new MutableColumnStoreDataFrame<>(store);
        var bigOrders = OperationsKt.filterDouble(table, "units", units -> units >= 5);
        var unitsByRegion = GroupByKt.groupBy(table, "region").sum("units");
        System.out.println(bigOrders.getRowCount()); // 5

        var changes = new AtomicInteger();
        bigOrders.addDataFrameListener(event -> changes.incrementAndGet());

        table.setValueAt(3, "units", 9); // Bern: 4 tablets become 9
        System.out.println(bigOrders.getRowCount()); // 6: the views follow their source
        // end::live-view[]
        assertEquals(6, bigOrders.getRowCount());
        assertTrue(changes.get() > 0);
        assertEquals(13L, unitsByRegion.getValueAt(2, "units"));
    }
}
