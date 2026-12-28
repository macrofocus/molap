// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:molap/molap.dart';
import 'package:test/test.dart';

import 'data.dart';

void main() {
  final sales = salesFrame();

  test('expression columns', () {
    // tag::expression-columns[]
    final df = sales
        .withColumn('revenue', 'units * price')
        .withColumn('size', "IF units >= 5 THEN 'large' ELSE 'small'")
        .withColumn('label', "UPPER(LEFT(city, 3)) + '-' + product");
    print(df.doubles('revenue')[0]); // 3600.0
    print(df.strings('size')[1]); // large
    print(df.strings('label')[0]); // ZUR-Laptop
    // end::expression-columns[]
    expect(df.doubles('revenue')[0], 3600);
    expect(df.strings('size')[1], 'large');
    expect(df.strings('label')[0], 'ZUR-Laptop');
    expect(df.dtype('revenue'), DataType.f64);
    expect(df.dtype('size'), DataType.str);
  });

  test('operators', () {
    // tag::operators[]
    final df = sales
        .withColumn('discounted', 'ROUND(price * 0.9)')
        .withColumn('eastern big', "region = 'East' AND units > 4")
        .withColumn('power', '2 ^ 10 + (7 % 4)')
        .withColumn('row', 'ROW() + 1'); // the position of the row, from 0
    // end::operators[]
    expect(df.doubles('discounted')[0], 1080);
    expect(df.bools('eastern big').take(6), [false, false, true, false, false, true]);
    expect(df.doubles('power')[0], 1027);
    expect(df.ints('row')[11], 12);
  });

  test('field names', () {
    // tag::field-names[]
    final df = sales
        .rename('price', 'unit price')
        // a name with spaces, or one that clashes with a keyword, in brackets
        .withColumn('revenue', 'units * [unit price]')
        // a computed column can use another
        .withColumn('big', 'revenue > 5000');
    final big = df.filter('big');
    // end::field-names[]
    expect(big.strings('city'), ['Geneva', 'Basel']);
  });

  test('parse errors', () {
    // tag::parse-errors[]
    try {
      sales.filter('units * * price');
    } on MolapException catch (e) {
      print(e.message); // Unexpected '*' (at position 8 in "units * * price")
    }
    // end::parse-errors[]
    expect(() => sales.filter('units * * price'),
        throwsA(isA<MolapException>().having((e) => e.message, 'message', contains('position 8'))));
  });
}
