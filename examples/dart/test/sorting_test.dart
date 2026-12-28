// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:test/test.dart';

import 'data.dart';

void main() {
  final sales = salesFrame();

  test('sort by', () {
    // tag::sort-by[]
    final byCity = sales.sort(['city']);
    final byCityThenUnits = sales.sort(['city', 'units']);
    final topSellers = sales.sort(['units'], descending: [true]).head(3);
    // end::sort-by[]
    expect(byCity.strings('city').first, 'Basel');
    expect(topSellers.ints('units'), [10, 8, 7]);
    expect(byCityThenUnits.ints('units').take(2), [2, 8]);
  });

  test('directions', () {
    // tag::sort-dsl[]
    // region ascending, then units descending
    final sorted = sales.sort(['region', 'units'], descending: [false, true]);
    // end::sort-dsl[]
    expect(sorted.strings('region').take(4), ['Central', 'Central', 'Central', 'East']);
    expect(sorted.ints('units').take(3), [4, 3, 1]);
  });
}
