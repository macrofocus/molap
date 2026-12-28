// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Grouping and aggregation: aggregations as text, "function(column) as name".
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { sales as loadSales } from './data.mjs';

const sales = loadSales();

test('group sum', () => {
    // tag::group-sum[]
    const unitsByRegion = sales.groupBy(['region']).agg(['sum(units)']);
    console.log(unitsByRegion.toRecords());
    // [ { region: 'East', units: 15 }, { region: 'West', units: 22 },
    //   { region: 'Central', units: 8 }, { region: 'North', units: 10 } ]
    // end::group-sum[]
    assert.deepEqual(unitsByRegion.getColumn('region'), ['East', 'West', 'Central', 'North']);
    assert.deepEqual(unitsByRegion.getColumn('units'), [15, 22, 8, 10]);
});

test('group aggregate', () => {
    // tag::group-aggregate[]
    const summary = sales.groupBy(['region']).agg([
        'sum(units) as units',
        'mean(price) as average price',
        'max(price) as top price',
        'n_unique(city) as cities',
        'count() as sales',
    ]);
    // end::group-aggregate[]
    assert.deepEqual(summary.columns, ['region', 'units', 'average price', 'top price', 'cities', 'sales']);
    assert.deepEqual(summary.getColumn('sales'), [3, 4, 3, 2]);
    assert.deepEqual(summary.getColumn('cities'), [1, 2, 2, 1]);
    assert.equal(summary.get(3, 'average price'), 925);
});

test('group keys', () => {
    // tag::group-keys[]
    const byRegionAndProduct = sales.groupBy(['region', 'product']).agg(['sum(units)']);
    const counts = sales.groupBy(['product']).count();          // a column "count"
    // end::group-keys[]
    assert.deepEqual(byRegionAndProduct.columns, ['region', 'product', 'units']);
    assert.equal(byRegionAndProduct.height, 11);
    assert.deepEqual(counts.toRecords(), [
        { product: 'Laptop', count: 4 },
        { product: 'Phone', count: 5 },
        { product: 'Tablet', count: 3 },
    ]);
});
