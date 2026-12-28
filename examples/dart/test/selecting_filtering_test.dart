// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:test/test.dart';

import 'data.dart';

void main() {
  final sales = salesFrame();

  test('columns', () {
    // tag::select-columns[]
    final slim = sales.select(['city', 'units']);
    final noDate = sales.drop(['date']);
    final renamed = sales.rename('units', 'quantity');

    // the numeric columns, from the types of the columns
    final numeric = [
      for (final c in sales.columns)
        if (sales.dtype(c).isNumeric) c
    ];
    final numbers = sales.select(numeric); // units, price
    // end::select-columns[]
    expect(slim.columns, ['city', 'units']);
    expect(noDate.width, 5);
    expect(numbers.columns, ['units', 'price']);
    expect(renamed.columns[4], 'quantity');
  });

  test('rows', () {
    // tag::rows[]
    final firstThree = sales.head(3);
    final lastTwo = sales.tail(2);
    final skipTen = sales.slice(10, 2);
    final city = sales.strings('city').first; // Zurich
    // end::rows[]
    expect(firstThree.height, 3);
    expect(lastTwo.strings('city'), ['Lausanne', 'Basel']);
    expect(skipTen.height, 2);
    expect(city, 'Zurich');
  });

  test('filter', () {
    // tag::filter[]
    final zurich = sales.filter("city = 'Zurich'");
    final bigOrders = sales.filter("units >= 5 AND product != 'Laptop'");
    // end::filter[]
    expect(zurich.height, 3);
    expect(bigOrders.ints('units'), [10, 7, 5, 6, 8]);
  });

  test('xs', () {
    // tag::xs[]
    // the rows of the values given
    final zurichPhones = sales.filter("city = 'Zurich' AND product = 'Phone'");
    // the rows of distinct values, the first of each
    final products = sales.unique(['product']);
    // end::xs[]
    expect(zurichPhones.height, 1);
    expect(products.strings('product'), ['Laptop', 'Phone', 'Tablet']);
  });
}
