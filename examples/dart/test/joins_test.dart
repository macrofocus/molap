// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:molap/molap.dart';
import 'package:test/test.dart';

import 'data.dart';

void main() {
  final sales = salesFrame();
  // tag::cantons[]
  final cantons = DataFrame.fromColumns({
    'city': ['Zurich', 'Geneva', 'Bern', 'Lausanne', 'Basel', 'Winterthur'],
    'canton': ['ZH', 'GE', 'BE', 'VD', 'BS', 'ZH'],
  });
  // end::cantons[]

  test('inner, left', () {
    // tag::inner-left[]
    final inner = sales.join(cantons, on: ['city']); // Lucerne is not in the cantons: its sale left out
    final left = sales.join(cantons, on: ['city'], how: JoinType.left); // every sale, the canton of Lucerne null
    final full = sales.join(cantons, on: ['city'], how: JoinType.full); // and Winterthur, without sales
    // end::inner-left[]
    expect(inner.height, 11);
    expect(left.height, 12);
    expect(full.height, 13);
    expect(left.strings('canton')[9], isNull);
  });

  test('semi, anti', () {
    // tag::semi-anti[]
    final inCantons = sales.join(cantons, on: ['city'], how: JoinType.semi); // the sales of a city in the cantons
    final elsewhere = sales.join(cantons, on: ['city'], how: JoinType.anti); // the others
    // end::semi-anti[]
    expect(inCantons.height, 11);
    expect(inCantons.columns, sales.columns);
    expect(elsewhere.strings('city'), ['Lucerne']);
  });

  test('collisions', () {
    // tag::collisions[]
    final targets = DataFrame.fromColumns({
      'city': ['Zurich', 'Geneva'],
      'units': [20, 15],
    });
    // a column in both frames (other than the key) gets a suffix: "_right" unless given
    final vsTarget = sales.join(targets, on: ['city'], suffix: '_target');
    // end::collisions[]
    expect(vsTarget.columns, ['date', 'region', 'city', 'product', 'units', 'price', 'units_target']);
  });

  test('different names', () {
    // tag::join-on[]
    final towns = DataFrame.fromColumns({
      'town': ['Zurich', 'Basel'],
      'lake': [true, false],
    });
    final byLake = sales.join(towns, on: ['city'], rightOn: ['town']);
    // end::join-on[]
    expect(byLake.height, 5);
    expect(byLake.bools('lake').first, isTrue);
  });
}
