// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Joins: inner, left, right, full, semi and anti, on columns of the same or of different names.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { fromColumns } from '@macrofocus/molap';
import { sales as loadSales } from './data.mjs';

const sales = loadSales();

// tag::cantons[]
const cantons = fromColumns({
    city: ['Zurich', 'Geneva', 'Bern', 'Lausanne', 'Basel', 'Winterthur'],
    canton: ['ZH', 'GE', 'BE', 'VD', 'BS', 'ZH'],
});
// end::cantons[]

test('inner and left', () => {
    // tag::inner-left[]
    const inner = sales.join(cantons, ['city']);              // Lucerne is not in the cantons: its sale left out
    const left = sales.join(cantons, ['city'], 'left');       // every sale, the canton of Lucerne null
    const full = sales.join(cantons, ['city'], 'full');       // and Winterthur, without sales
    // end::inner-left[]
    assert.equal(inner.height, 11);
    assert.equal(left.height, 12);
    assert.equal(full.height, 13);
    assert.equal(left.get(9, 'canton'), null);
});

test('semi and anti', () => {
    // tag::semi-anti[]
    const inCantons = sales.join(cantons, ['city'], 'semi');   // the sales of a city in the cantons
    const elsewhere = sales.join(cantons, ['city'], 'anti');   // the others
    // end::semi-anti[]
    assert.equal(inCantons.height, 11);
    assert.deepEqual(elsewhere.getColumn('city'), ['Lucerne']);
});

test('collisions', () => {
    // tag::collisions[]
    const targets = fromColumns({ city: ['Zurich', 'Geneva'], units: [20, 15] });
    // a column in both frames (other than the key) gets a suffix: "_right" unless given
    const vsTarget = sales.join(targets, ['city'], 'inner', '_target');
    // end::collisions[]
    assert.deepEqual(vsTarget.columns, ['date', 'region', 'city', 'product', 'units', 'price', 'units_target']);
    assert.equal(vsTarget.height, 5);
});

test('join on columns of other names', () => {
    // tag::join-on[]
    const places = fromColumns({ town: ['Zurich', 'Basel'], lake: [true, false] });
    const withLake = sales.joinOn(places, ['city'], ['town'], 'inner');
    // end::join-on[]
    assert.equal(withLake.height, 5);
    assert.ok(withLake.columns.includes('lake'));
});
