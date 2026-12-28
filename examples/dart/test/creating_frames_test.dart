// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'dart:typed_data';

import 'package:molap/molap.dart';
import 'package:test/test.dart';

import 'data.dart';

void main() {
  test('from columns', () {
    // tag::from-columns[]
    final cities = DataFrame.fromColumns({
      'city': ['Zurich', 'Geneva', 'Basel'],
      'population': [443037, 209061, 177571],
      'area': [87.88, 15.93, 23.91],
    });
    // end::from-columns[]
    expect(cities.columns, ['city', 'population', 'area']);
    expect(cities.dtypes, [DataType.str, DataType.i64, DataType.f64]);
    expect(cities.ints('population')[1], 209061);
  });

  test('builder', () {
    // tag::builder[]
    final cities = DataFrame.fromColumns({
      'city': ['Zurich', 'Geneva', 'Basel'],
      'population': Int32List.fromList([443037, 209061, 177571]), // 32-bit integers
      'area': [87.88, 15.93, null], // a missing value
    });
    // end::builder[]
    expect(cities.height, 3);
    expect(cities.dtype('population'), DataType.i32);
    expect(cities.doubles('area')[2], isNull);
  });

  test('from objects', () {
    // tag::from-objects[]
    final list = [
      (name: 'Zurich', population: 443037, area: 87.88),
      (name: 'Geneva', population: 209061, area: 15.93),
    ];

    // a column per field, mapped from the records
    final cities = DataFrame.fromColumns({
      'city': [for (final c in list) c.name],
      'density': [for (final c in list) c.population / c.area],
    });
    // end::from-objects[]
    expect(cities.strings('city')[1], 'Geneva');
    expect(cities.doubles('density')[0], 443037 / 87.88);
  });

  test('from csv', () {
    // tag::from-csv[]
    final sales = DataFrame.readCsv(salesCsv);
    print(sales.columns); // [date, region, city, product, units, price]
    print(sales.height); // 12
    // end::from-csv[]
    expect(sales.height, 12);
    expect(sales.columns, ['date', 'region', 'city', 'product', 'units', 'price']);
  });
}
