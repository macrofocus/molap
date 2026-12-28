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
import org.molap.dataframe.WrappedDataFrame;
import org.molap.expression.ExpressionCalculatedColumn;

import static kotlin.jvm.JvmClassMappingKt.getKotlinClass;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ComputedColumns {
    private final DataFrame<Integer, String, Object> sales =
            ReadCsvKt.readCsv(DataFrame.Companion, Data.salesCsv(), ',', new BasicAutoConverter());

    @Test
    void addLambda() {
        // tag::add-lambda[]
        // the class of the new column is given as a KClass (the reified Kotlin overload is not callable from Java)
        var withRevenue = OperationsKt.add(sales, "revenue", getKotlinClass(Double.class),
                row -> ((Number) row.get("units")).doubleValue() * (Double) row.get("price"));
        // end::add-lambda[]
        assertEquals(3600.0, withRevenue.getValueAt(0, "revenue"));
        double total = 0;
        for (Object v : ColumnSliceKt.readValues(withRevenue, "revenue")) total += (Double) v;
        assertEquals(37_600.0, total);
    }

    @Test
    void expression() {
        // tag::expression[]
        // columns computed by expressions of MOLAP's expression language, given as strings
        var df = new WrappedDataFrame<>(sales);
        df.addOriginalColumns();
        df.addDerivedColumn(new ExpressionCalculatedColumn<>("revenue", "units * price"));
        df.addDerivedColumn(new ExpressionCalculatedColumn<>("size", "IF units >= 5 THEN 'large' ELSE 'small'"));
        // end::expression[]
        assertEquals(getKotlinClass(Double.class), df.getColumnClass("revenue"));
        assertEquals(6500.0, df.getValueAt(1, "revenue"));
        assertArrayEquals(new Object[]{"small", "large", "large"}, ColumnSliceKt.readValues(OperationsKt.head(df, 3), "size"));
    }
}
