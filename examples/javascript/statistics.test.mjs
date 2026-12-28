// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Statistics: of whole columns, describe, value counts.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { sales as loadSales } from './data.mjs';

const sales = loadSales();

test('column statistics', () => {
    // tag::column-statistics[]
    // groupBy with no key: one row, the statistics of the whole frame
    const stats = sales.groupBy([]).agg([
        'sum(units) as total',
        'mean(price) as mean',
        'median(units) as median',
        'std(price) as std',
        'min(price) as cheapest',
    ]);
    console.log(stats.toRecords()[0]);
    // { total: 55, mean: 790.83…, median: 4, std: 310.23…, cheapest: 480 }
    // end::column-statistics[]
    const s = stats.toRecords()[0];
    assert.equal(s.total, 55);
    assert.equal(s.median, 4);
    assert.equal(s.cheapest, 480);
    assert.ok(Math.abs(s.mean - 790.8333333) < 1e-6);
    assert.ok(Math.abs(s.std - 310.2332944) < 1e-6);
});

test('describe', () => {
    // tag::describe[]
    const description = sales.describe();
    // a row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max
    console.log(description.toText());
    // end::describe[]
    const units = description.toRecords().find((r) => r.name === 'units');
    assert.equal(units.count, 12);
    assert.equal(units.max, 10);
    assert.equal(units.median, 4);
});

test('value counts', () => {
    // tag::value-counts[]
    const regions = sales.valueCounts('region');      // the most frequent first
    console.log(regions.toRecords());
    // [ { region: 'West', count: 4 }, { region: 'East', count: 3 },
    //   { region: 'Central', count: 3 }, { region: 'North', count: 2 } ]
    // end::value-counts[]
    assert.deepEqual(regions.getColumn('region'), ['West', 'East', 'Central', 'North']);
    assert.deepEqual(regions.getColumn('count'), [4, 3, 3, 2]);
});
