// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Computed columns: added by an expression, or replacing a column.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { sales as loadSales } from './data.mjs';

const sales = loadSales();

test('add computed', () => {
    // tag::add-computed[]
    const withRevenue = sales.withColumn('revenue', 'units * price');
    const withVat = withRevenue.withColumn('with VAT', 'revenue * 1.081');
    console.log(withVat.columns.slice(-2));   // [ 'revenue', 'with VAT' ]
    // end::add-computed[]
    assert.equal(withVat.get(0, 'revenue'), 3600);
    assert.ok(Math.abs(withVat.get(0, 'with VAT') - 3891.6) < 1e-9);
});

test('insert replace', () => {
    // tag::insert-replace[]
    // a column of the same name is replaced, in its place
    const inThousands = sales.withColumn('price', 'price / 1000');
    console.log(inThousands.columns);   // [ 'date', 'region', 'city', 'product', 'units', 'price' ]
    // end::insert-replace[]
    assert.deepEqual(inThousands.columns, sales.columns);
    assert.equal(inThousands.get(0, 'price'), 1.2);
});

test('computed then collected', () => {
    // tag::computed-collect[]
    // a computed column is a view, computed when read; collect() keeps its values
    const revenue = sales.withColumn('revenue', 'units * price').collect();
    const values = revenue.toFloat64Array('revenue');   // a Float64Array
    // end::computed-collect[]
    assert.equal(values.length, 12);
    assert.equal(values[0], 3600);
});
