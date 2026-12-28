// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:test/test.dart';

import 'data.dart';

void main() {
  final sales = salesFrame();

  test('column statistics', () {
    // tag::column-statistics[]
    final stats = sales.groupBy([]).agg([
      'sum(units) as sum',
      'mean(units) as mean', // 4.583…
      'median(units) as median', // 4.0
      'min(price) as min', // 480.0
      'max(price) as max', // 1200.0
      'std(units) as std', // the sample standard deviation
    ]);
    print(stats);
    // end::column-statistics[]
    expect(stats.ints('sum'), [55]);
    expect(stats.doubles('median'), [4]);
    expect(stats.doubles('min'), [480]);
  });

  test('describe', () {
    // tag::describe[]
    final summary = sales.describe();
    // a row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max
    // end::describe[]
    expect(summary.columns, [
      'name',
      'type',
      'count',
      'unique',
      'nulls',
      'top',
      'freq',
      'mean',
      'std',
      'min',
      'p25',
      'median',
      'p75',
      'max'
    ]);
    expect(summary.height, 6);
  });

  test('value counts', () {
    // tag::value-counts[]
    final products = sales.valueCounts('product');
    // product | count
    // Phone   | 5
    // Laptop  | 4
    // Tablet  | 3
    // end::value-counts[]
    expect(products.columns, ['product', 'count']);
    expect(products.strings('product'), ['Phone', 'Laptop', 'Tablet']);
    expect(products.ints('count'), [5, 4, 3]);
  });
}
