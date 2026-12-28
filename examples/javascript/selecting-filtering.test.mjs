// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Selecting columns and rows, and filtering rows with an expression.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { sales as loadSales } from './data.mjs';

const sales = loadSales();

test('select columns', () => {
    // tag::select-columns[]
    const narrow = sales.select(['city', 'units']);
    const withoutDate = sales.drop(['date']);
    const renamed = sales.rename('units', 'quantity');
    // end::select-columns[]
    assert.deepEqual(narrow.columns, ['city', 'units']);
    assert.equal(withoutDate.width, 5);
    assert.ok(renamed.columns.includes('quantity'));
});

test('rows', () => {
    // tag::rows[]
    const first = sales.head(3);
    const last = sales.tail(2);
    const middle = sales.slice(4, 2);                 // 2 rows from the 5th
    console.log(sales.get(0, 'city'));                // Zurich
    console.log(last.getColumn('city'));              // [ 'Lausanne', 'Basel' ]
    // end::rows[]
    assert.equal(first.height, 3);
    assert.deepEqual(last.getColumn('city'), ['Lausanne', 'Basel']);
    assert.deepEqual(middle.getColumn('city'), ['Lausanne', 'Zurich']);
});

test('filter', () => {
    // tag::filter[]
    const big = sales.filter('units >= 5');
    const westPhones = sales.filter("region = 'West' AND product = 'Phone'");
    const notZurich = sales.filter("city != 'Zurich' AND (price > 1000 OR units > 7)");
    // end::filter[]
    assert.equal(big.height, 5);
    assert.equal(westPhones.height, 2);
    assert.deepEqual(notZurich.getColumn('city'), ['Geneva', 'Lausanne', 'Bern', 'Basel', 'Basel']);
});
