// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:test/test.dart';

import 'data.dart';

void main() {
  final sales = salesFrame();

  test('group, sum', () {
    // tag::group-sum[]
    final unitsByRegion = sales.groupBy(['region']).agg(['sum(units)']);
    // region  | units
    // East    | 15
    // West    | 22
    // Central | 8
    // North   | 10
    // end::group-sum[]
    expect(unitsByRegion.strings('region'), ['East', 'West', 'Central', 'North']);
    expect(unitsByRegion.ints('units'), [15, 22, 8, 10]);
  });

  test('group, aggregate', () {
    // tag::group-aggregate[]
    final summary = sales.groupBy(['product']).agg([
      'sum(units)',
      'mean(price) as average price',
      'count() as orders',
      'n_unique(city) as cities',
      'median(units) as median units',
    ]);
    // end::group-aggregate[]
    expect(summary.columns, ['product', 'units', 'average price', 'orders', 'cities', 'median units']);
    expect(summary.strings('product'), ['Laptop', 'Phone', 'Tablet']);
    expect(summary.ints('orders'), [4, 5, 3]);
    expect(summary.doubles('median units'), [2, 7, 5]);
  });

  test('group keys', () {
    // tag::group-keys[]
    final byRegionAndProduct = sales.groupBy(['region', 'product']).agg(['sum(units)']);
    final orders = sales.groupBy(['city']).count(); // a column "count"
    final largestFirst = orders.sort(['count'], descending: [true]);
    // end::group-keys[]
    expect(byRegionAndProduct.columns, ['region', 'product', 'units']);
    expect(byRegionAndProduct.height, 11);
    expect(largestFirst.ints('count'), [3, 2, 2, 2, 2, 1]);
    expect(largestFirst.strings('city').first, 'Zurich');
  });

  test('whole frame', () {
    // tag::group-all[]
    // no key: one row, the aggregations of the whole frame
    final totals = sales.groupBy([]).agg(['sum(units) as units', 'mean(price) as average price']);
    // end::group-all[]
    expect(totals.ints('units'), [55]);
  });
}
