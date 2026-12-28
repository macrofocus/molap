// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Reading and writing: CSV, JSON and Parquet, in memory or through files (Node.js).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { readCsv, readJson, readParquet } from '@macrofocus/molap';
import { sales as loadSales } from './data.mjs';

const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'molap-'));
const sales = loadSales();

test('csv', () => {
    // tag::csv[]
    const file = path.join(dir, 'west.csv');
    fs.writeFileSync(file, sales.filter("region = 'West'").toCsv());
    const west = readCsv(fs.readFileSync(file, 'utf8'));
    const semicolons = sales.toCsv(';');               // another delimiter
    const back = readCsv(semicolons, ';');
    // end::csv[]
    assert.equal(west.height, 4);
    assert.deepEqual(west.getColumn('city'), ['Geneva', 'Lausanne', 'Geneva', 'Lausanne']);
    assert.equal(back.height, 12);
});

test('json', () => {
    // tag::json[]
    const json = sales.head(2).toJson();
    // [{"date":"2026-01-05","region":"East","city":"Zurich","product":"Laptop","units":3,"price":1200}, …]
    const frame = readJson(json);
    const nested = readJson('[{"city": "Zurich", "sales": {"units": 3, "price": 1200}}]');
    console.log(nested.columns);     // [ 'city', 'sales.units', 'sales.price' ]
    // end::json[]
    assert.equal(frame.height, 2);
    assert.deepEqual(JSON.parse(json)[0], { date: '2026-01-05', region: 'East', city: 'Zurich', product: 'Laptop', units: 3, price: 1200 });
    assert.deepEqual(nested.columns, ['city', 'sales.units', 'sales.price']);
});

test('parquet', async () => {
    // tag::parquet[]
    const file = path.join(dir, 'sales.parquet');
    fs.writeFileSync(file, sales.toParquet());              // a Uint8Array
    const fromFile = await readParquet(fs.readFileSync(file)); // a Promise of the frame
    console.log(fromFile.dtypes);   // [ 'str', 'str', 'str', 'str', 'i32', 'f64' ]
    // end::parquet[]
    assert.equal(fromFile.height, 12);
    assert.deepEqual(fromFile.dtypes, sales.dtypes);
    assert.deepEqual(fromFile.toRecords(), sales.toRecords());
});
