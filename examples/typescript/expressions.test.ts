// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// MOLAP's expression language, as text: in filters and computed columns.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { sales as loadSales } from './data.ts';

const sales = loadSales();

test('expression columns', () => {
    // tag::expression-columns[]
    const df = sales
        .withColumn('revenue', 'units * price')
        .withColumn('size', "IF units >= 5 THEN 'large' ELSE 'small'")
        .withColumn('label', "UPPER(LEFT(city, 3)) + '-' + product");
    console.log(df.get(0, 'revenue'));   // 3600
    console.log(df.get(1, 'size'));      // large
    console.log(df.get(0, 'label'));     // ZUR-Laptop
    // end::expression-columns[]
    assert.equal(df.get(0, 'revenue'), 3600);
    assert.equal(df.get(1, 'size'), 'large');
    assert.equal(df.get(0, 'label'), 'ZUR-Laptop');
    assert.equal(df.dtype('revenue'), 'f64');
    assert.equal(df.dtype('size'), 'str');
});

test('operators', () => {
    // tag::operators[]
    const df = sales
        .withColumn('discounted', 'ROUND(price * 0.9)')
        .withColumn('eastern big', "region = 'East' AND units > 4")
        .withColumn('power', '2 ^ 10 + (7 % 4)')
        .withColumn('row', 'ROW() + 1');            // the position of the row, from 0
    // end::operators[]
    assert.equal(df.get(0, 'discounted'), 1080);
    assert.deepEqual(df.getColumn('eastern big').slice(0, 6), [false, false, true, false, false, true]);
    assert.equal(df.get(0, 'power'), 1027);
    assert.equal(df.get(11, 'row'), 12);
});

test('field names', () => {
    // tag::field-names[]
    const df = sales
        .rename('price', 'unit price')
        // a name with spaces, or one that clashes with a keyword, in brackets
        .withColumn('revenue', 'units * [unit price]');
    // a computed column can be used by the next expression
    const big = df.filter('revenue > 5000');
    // end::field-names[]
    assert.deepEqual(big.getColumn('city'), ['Geneva', 'Basel']);
});

test('parse errors', () => {
    // tag::parse-errors[]
    try {
        sales.filter('units * * price');
    } catch (error) {
        console.log((error as Error).message);   // Unexpected '*' (at position 8 in "units * * price")
    }
    // an unknown column is named, with the columns there are
    assert.throws(() => sales.withColumn('total', 'units * cost'), /Unknown column 'cost'/);
    // end::parse-errors[]
    assert.throws(() => sales.filter('units * * price'), /position 8/);
});
