// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:molap/molap.dart';
import 'package:test/test.dart';

import 'data.dart';

void main() {
  final sales = salesFrame();

  test('computed', () {
    // tag::add-computed[]
    // computed a whole column at a time by MOLAP, from its expression
    final df = sales.withColumn('revenue', 'units * price');
    final total = df.doubles('revenue').nonNulls.fold(0.0, (a, b) => a + b);
    print(total); // 37600.0
    // end::add-computed[]
    expect(total, 37600);
  });

  test('several', () {
    // tag::add-several[]
    final df = sales.withColumn('revenue', 'units * price').withColumn('label', "product + ' in ' + city");
    // end::add-several[]
    expect(df.strings('label')[0], 'Laptop in Zurich');
  });

  test('insert, replace', () {
    // tag::insert-replace[]
    // a column of the same name is replaced, in its place
    final doubled = sales.withColumn('units', 'units * 2');
    final cents = sales.withColumn('cents', 'ROUND(price * 100)').drop(['price']);
    // computed in Dart, then made a column
    final numbered = DataFrame.fromColumns({'id': List.generate(sales.height, (i) => i + 1)});
    // end::insert-replace[]
    expect(doubled.columns, sales.columns);
    expect(doubled.ints('units')[0], 6);
    expect(cents.doubles('cents')[0], 120000);
    expect(numbered.height, 12);
  });
}
