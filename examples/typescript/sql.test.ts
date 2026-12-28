// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// SQL: a query over one frame (the table self), several frames registered in a context, errors.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { fromColumns, SqlContext, type DataFrame } from '@macrofocus/molap';
import { sales as loadSales } from './data.ts';

const sales: DataFrame = loadSales();

test('one frame', () => {
    // tag::sql-query[]
    // the frame is the table "self"
    const byCity: DataFrame = sales.sql(`
        SELECT city, SUM(units) AS units, ROUND(AVG(price), 2) AS "average price"
        FROM self
        WHERE product <> 'Laptop'
        GROUP BY city
        ORDER BY units DESC`);
    console.log(byCity.head(3).toRecords());
    // [ { city: 'Geneva', units: 16, 'average price': 565 },
    //   { city: 'Zurich', units: 12, 'average price': 565 },
    //   { city: 'Basel', units: 8, 'average price': 650 } ]
    // end::sql-query[]
    assert.deepEqual(byCity.columns, ['city', 'units', 'average price']);
    assert.deepEqual(byCity.getColumn('city'), ['Geneva', 'Zurich', 'Basel', 'Bern', 'Lausanne', 'Lucerne']);
    assert.deepEqual(byCity.getColumn('units').map(Number), [16, 12, 8, 4, 4, 3]);
    assert.equal(byCity.get(0, 'average price'), 565);
});

test('context and join', () => {
    // tag::sql-context[]
    const cantons = fromColumns({
        city: ['Zurich', 'Geneva', 'Bern', 'Lausanne', 'Basel', 'Lucerne'],
        canton: ['ZH', 'GE', 'BE', 'VD', 'BS', 'LU'],
        population: [1620000, 520000, 1060000, 840000, 200000, 420000],
    });
    const sql: SqlContext = new SqlContext()
        .register('sales', sales)
        .register('cantons', cantons);
    console.log(sql.tables());   // [ 'sales', 'cantons' ]
    // end::sql-context[]

    // tag::sql-join[]
    const perCapita: DataFrame = sql.execute(`
        SELECT c.canton, SUM(s.units * s.price) AS revenue,
               SUM(s.units * s.price) / c.population AS "per inhabitant"
        FROM sales s JOIN cantons c ON s.city = c.city
        GROUP BY c.canton, c.population
        ORDER BY revenue DESC
        LIMIT 3`);
    console.log(perCapita.getColumn('canton'));   // [ 'ZH', 'GE', 'BS' ]
    // end::sql-join[]
    assert.deepEqual(sql.tables(), ['sales', 'cantons']);
    assert.deepEqual(perCapita.getColumn('canton'), ['ZH', 'GE', 'BS']);
    assert.deepEqual(perCapita.getColumn('revenue'), [10550, 9380, 7600]);
    assert.ok(Math.abs(Number(perCapita.get(2, 'per inhabitant')) - 0.038) < 1e-12);
});

test('networks and hierarchies', () => {
    // tag::sql-networks[]
    const staff: DataFrame = fromColumns({
        name: ['Ada', 'Bo', 'Cy', 'Di'],
        boss: [null, 'Ada', 'Ada', 'Bo'],
        salary: [200, 120, 110, 90],
    });
    // the salaries of each and all those below, at any depth
    const totals: DataFrame = staff.sql(`
        SELECT d.ancestor AS name, SUM(s.salary) AS salaries
        FROM descendants(self, 'name', 'boss', include_self => TRUE) d
        JOIN self s ON d.descendant = s.name
        GROUP BY d.ancestor
        ORDER BY salaries DESC, name`);
    console.log(totals.toRecords());
    // [ { name: 'Ada', salaries: 520 }, { name: 'Bo', salaries: 210 },
    //   { name: 'Cy', salaries: 110 }, { name: 'Di', salaries: 90 } ]
    // end::sql-networks[]
    assert.deepEqual(totals.getColumn('name'), ['Ada', 'Bo', 'Cy', 'Di']);
    assert.deepEqual(totals.getColumn('salaries').map(Number), [520, 210, 110, 90]);
});

test('errors', () => {
    // tag::sql-errors[]
    try {
        sales.sql('SELECT city, SUM(units) FROM self GROUP BY');
    } catch (e) {
        console.log((e as Error).message);   // what is wrong, with the position and an excerpt of the query
    }
    // end::sql-errors[]
    assert.throws(() => sales.sql('SELECT city, SUM(units) FROM self GROUP BY'), /position/);
});
