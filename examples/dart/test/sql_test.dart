// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:molap/molap.dart';
import 'package:test/test.dart';

import 'data.dart';

void main() {
  test('query', () {
    final sales = salesFrame();
    // tag::sql-query[]
    // the frame is the table "self"
    final byCity = sales.sql('''
      SELECT city, SUM(units) AS units, SUM(units * price) AS revenue
      FROM self
      GROUP BY city
      ORDER BY revenue DESC
    ''');
    // city     | units | revenue
    // Zurich   | 15    | 10550.0
    // Geneva   | 16    | 9380.0
    // Basel    | 10    | 7600.0
    // Lausanne | 6     | 5000.0
    // Bern     | 5     | 3120.0
    // Lucerne  | 3     | 1950.0
    // end::sql-query[]
    expect(byCity.columns, ['city', 'units', 'revenue']);
    expect(byCity.strings('city'), ['Zurich', 'Geneva', 'Basel', 'Lausanne', 'Bern', 'Lucerne']);
    expect(byCity.dtype('units'), DataType.i64);
    expect(byCity.ints('units'), [15, 16, 10, 6, 5, 3]);
    expect(byCity.doubles('revenue'), [10550.0, 9380.0, 7600.0, 5000.0, 3120.0, 1950.0]);
  });

  test('context and join', () {
    final sales = salesFrame();
    // tag::sql-context[]
    final cantons = DataFrame.fromColumns({
      'city': ['Zurich', 'Geneva', 'Bern', 'Lausanne', 'Basel', 'Lucerne'],
      'canton': ['ZH', 'GE', 'BE', 'VD', 'BS', 'LU'],
      'population': [1620000, 520000, 1060000, 840000, 200000, 420000],
    });
    // frames under names; the context keeps them, and is released by dispose (or when collected)
    final sql = SqlContext()
      ..register('sales', sales)
      ..register('cantons', cantons);
    print(sql.tables); // [sales, cantons]

    final orders = sql.execute('SELECT region, COUNT(*) AS orders FROM sales GROUP BY region ORDER BY region');
    // region  | orders
    // Central | 3
    // East    | 3
    // North   | 2
    // West    | 4
    // end::sql-context[]

    // tag::sql-join[]
    final top = sql.execute('''
      SELECT c.canton, SUM(s.units * s.price) AS revenue
      FROM sales s JOIN cantons c ON s.city = c.city
      GROUP BY c.canton
      ORDER BY revenue DESC
      LIMIT 3
    ''');
    // canton | revenue
    // ZH     | 10550.0
    // GE     | 9380.0
    // BS     | 7600.0
    sql.dispose();
    // end::sql-join[]
    expect(orders.strings('region'), ['Central', 'East', 'North', 'West']);
    expect(orders.ints('orders'), [3, 3, 2, 4]);
    expect(top.strings('canton'), ['ZH', 'GE', 'BS']);
    expect(top.doubles('revenue'), [10550.0, 9380.0, 7600.0]);
    expect(() => sql.tables, throwsStateError);
  });

  test('errors', () {
    final sales = salesFrame();
    expect(() => sales.sql('SELECT city, SUM(units) FROM self GROUP BY'), throwsA(isA<MolapException>()));
  });
}
