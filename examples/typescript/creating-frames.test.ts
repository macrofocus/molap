// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Creating frames: from columns, from objects, from CSV text.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { fromColumns, fromRecords, readCsv } from '@macrofocus/molap';
import type { Sale } from './data.ts';

test('from columns', () => {
    // tag::from-columns[]
    const cities = fromColumns({
        city: ['Zurich', 'Geneva', 'Bern'],
        population: [443037, 203856, 134591],
        area: Float64Array.of(87.88, 15.93, 51.62),   // typed arrays too
    });
    console.log(cities.dtypes);        // [ 'str', 'i32', 'f64' ]
    console.log(cities.height);        // 3
    // end::from-columns[]
    assert.deepEqual(cities.dtypes, ['str', 'i32', 'f64']);
    assert.deepEqual(cities.columns, ['city', 'population', 'area']);
    assert.equal(cities.get(1, 'city'), 'Geneva');
});

test('from objects', () => {
    // tag::from-objects[]
    const sales = fromRecords([
        { city: 'Zurich', product: 'Laptop', units: 3, price: 1200.0 },
        { city: 'Geneva', product: 'Phone', units: 10, price: 650.0 },
        { city: 'Bern', product: 'Tablet', units: 4, price: null },
    ]);
    console.log(sales.toRecords()[2]);   // { city: 'Bern', product: 'Tablet', units: 4, price: null }
    // end::from-objects[]
    assert.equal(sales.height, 3);
    assert.equal(sales.dtype('units'), 'i32');
    assert.equal(sales.get(2, 'price'), null);
});

test('from CSV', () => {
    // tag::from-csv[]
    const text = fs.readFileSync(new URL('./data/sales.csv', import.meta.url), 'utf8');
    const sales = readCsv(text);
    console.log(sales.columns);   // [ 'date', 'region', 'city', 'product', 'units', 'price' ]
    console.log(sales.height);    // 12
    // end::from-csv[]
    assert.deepEqual(sales.columns, ['date', 'region', 'city', 'product', 'units', 'price']);
    assert.equal(sales.height, 12);
    assert.deepEqual(sales.dtypes, ['str', 'str', 'str', 'str', 'i32', 'f64']);
});

test('typed rows', () => {
    // tag::typed-records[]
    const rows: Sale[] = [
        { date: '2026-01-05', region: 'East', city: 'Zurich', product: 'Laptop', units: 3, price: 1200 },
        { date: '2026-01-05', region: 'West', city: 'Geneva', product: 'Phone', units: 10, price: 650 },
    ];
    const frame = fromRecords(rows);                       // an array of objects of an interface
    const back = frame.filter('units > 5').toRecords() as Sale[];
    const revenue = back.reduce((sum, s) => sum + s.units * s.price, 0);
    // end::typed-records[]
    assert.equal(frame.height, 2);
    assert.equal(revenue, 6500);
});
