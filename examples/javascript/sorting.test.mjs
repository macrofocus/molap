// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Sorting by one or several columns, each ascending or descending.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { sales as loadSales } from './data.mjs';

const sales = loadSales();

test('sort by', () => {
    // tag::sort-by[]
    const byUnits = sales.sort(['units']);
    const mostFirst = sales.sort(['units'], [true]);    // descending
    // end::sort-by[]
    assert.deepEqual(byUnits.getColumn('units').slice(0, 3), [1, 2, 2]);
    assert.equal(mostFirst.get(0, 'units'), 10);
});

test('sort by several', () => {
    // tag::sort-dsl[]
    const sorted = sales.sort(['region', 'units'], [false, true]);   // region ascending, units descending
    // end::sort-dsl[]
    assert.deepEqual(sorted.getColumn('region').slice(0, 4), ['Central', 'Central', 'Central', 'East']);
    assert.deepEqual(sorted.getColumn('units').slice(0, 3), [4, 3, 1]);
});
