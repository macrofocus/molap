// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Missing values: null (no value) and NaN (a number), dropped or filled.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { fromRecords } from '@macrofocus/molap';

// tag::data[]
const readings = fromRecords([
    { station: 'Zurich', temperature: 3.5, rain: 1.2 },
    { station: 'Bern', temperature: null, rain: 0.0 },
    { station: 'Basel', temperature: NaN, rain: null },
    { station: 'Geneva', temperature: 6.0, rain: 2.4 },
]);
// end::data[]

test('drop', () => {
    // tag::drop[]
    const withTemperature = readings.dropNulls(['temperature']);   // Basel's NaN kept
    const complete = readings.dropNulls();                         // a null in any column: dropped
    // end::drop[]
    assert.equal(withTemperature.height, 3);
    assert.deepEqual(complete.getColumn('station'), ['Zurich', 'Geneva']);
});

test('fill', () => {
    // tag::fill[]
    const zeros = readings.fillNull('rain', 0.0);
    const average = readings.groupBy([]).agg(['mean(rain) as rain']).get(0, 'rain');   // nulls left out
    const filled = readings.fillNull('rain', average);
    // end::fill[]
    assert.deepEqual(zeros.getColumn('rain'), [1.2, 0, 0, 2.4]);
    assert.equal(filled.get(2, 'rain'), 1.2);
});
