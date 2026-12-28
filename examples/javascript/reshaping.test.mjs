// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Reshaping: pivot (long to wide), melt (wide to long), concatenation.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { sales as loadSales } from './data.mjs';

const sales = loadSales();

test('pivot', () => {
    // tag::pivot[]
    // a row per region, a column per product, the units sold
    const wide = sales.pivot(['region'], 'product', 'units', 'sum');
    // region  | Laptop | Phone | Tablet
    // East    |    3.0 |   7.0 |    5.0
    // West    |    2.0 |  14.0 |    6.0
    // Central |    1.0 |   3.0 |    4.0
    // North   |    2.0 |   8.0 |   null
    const counts = sales.pivot(['region'], 'product', 'units', 'count');
    // end::pivot[]
    assert.deepEqual(wide.columns, ['region', 'Laptop', 'Phone', 'Tablet']);
    assert.deepEqual(wide.getColumn('Phone'), [7, 14, 3, 8]);
    assert.equal(wide.get(3, 'Tablet'), null);
    assert.deepEqual(counts.getColumn('Phone'), [1, 2, 1, 1]);
});

test('melt', () => {
    // tag::gather[]
    // units and price as rows: a row per sale and column
    const long = sales.select(['city', 'units', 'price']).melt(['city'], ['units', 'price'], 'measure', 'amount');
    console.log(long.head(2).toRecords());
    // [ { city: 'Zurich', measure: 'units', amount: 3 }, { city: 'Zurich', measure: 'price', amount: 1200 } ]
    // end::gather[]
    assert.equal(long.height, 24);
    assert.deepEqual(long.columns, ['city', 'measure', 'amount']);
    assert.deepEqual(long.head(2).toRecords(), [
        { city: 'Zurich', measure: 'units', amount: 3 },
        { city: 'Zurich', measure: 'price', amount: 1200 },
    ]);
});

test('concat', () => {
    // tag::transpose-concat[]
    const january = sales.filter("date < '2026-02-01'");
    const february = sales.filter("date >= '2026-02-01'");
    const both = january.concat([february]);
    // end::transpose-concat[]
    assert.equal(january.height, 8);
    assert.equal(both.height, 12);
    assert.deepEqual(both.toRecords(), sales.toRecords());
});
