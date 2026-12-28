// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:molap/molap.dart';
import 'package:test/test.dart';

import 'data.dart';

void main() {
  final sales = salesFrame();

  test('pivot', () {
    // tag::pivot[]
    // a row per region, a column per product, the units sold
    final wide = sales.pivot(index: ['region'], columns: 'product', values: 'units');
    // region  | Laptop | Phone | Tablet
    // East    | 3.0    | 7.0   | 5.0
    // West    | 2.0    | 14.0  | 6.0
    // Central | 1.0    | 3.0   | 4.0
    // North   | 2.0    | 8.0   | null
    final counts = sales.pivot(index: ['region'], columns: 'product', values: 'units', aggregate: Aggregate.count);
    // end::pivot[]
    expect(wide.columns, ['region', 'Laptop', 'Phone', 'Tablet']);
    expect(wide.doubles('Phone'), [7, 14, 3, 8]);
    expect(wide.doubles('Tablet')[3], isNull);
    expect(counts.ints('Laptop'), [1, 1, 1, 1]);
  });

  test('gather', () {
    // tag::gather[]
    final wide = DataFrame.fromColumns({
      'city': ['Zurich', 'Bern'],
      '2025': [10, 4],
      '2026': [12, 6],
    });
    final long = wide.melt(ids: ['city'], values: ['2025', '2026'], variableName: 'year', valueName: 'units');
    // city   | year | units
    // Zurich | 2025 | 10
    // Bern   | 2025 | 4
    // Zurich | 2026 | 12
    // Bern   | 2026 | 6
    // end::gather[]
    expect(long.columns, ['city', 'year', 'units']);
    final city = long.strings('city'), year = long.strings('year'), units = long.ints('units');
    final rows = [for (var i = 0; i < long.height; i++) '${city[i]} ${year[i]} ${units[i]}']..sort();
    expect(rows, ['Bern 2025 4', 'Bern 2026 6', 'Zurich 2025 10', 'Zurich 2026 12']);
  });

  test('concat', () {
    // tag::concat[]
    final january = DataFrame.fromColumns({
      'city': ['Zurich'],
      'units': [15],
    });
    final february = DataFrame.fromColumns({
      'city': ['Basel'],
      'units': [10],
    });
    final both = DataFrame.concat([january, february]); // the rows of one after the other
    // end::concat[]
    expect(both.strings('city'), ['Zurich', 'Basel']);
  });
}
