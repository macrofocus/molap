// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'dart:io';
import 'dart:typed_data';

import 'package:molap/molap.dart';
import 'package:test/test.dart';

import 'data.dart';

void main() {
  test('csv', () {
    // tag::csv[]
    final sales = DataFrame.readCsv(salesCsv);
    final semicolons = DataFrame.fromCsv('city;units\nZurich;3\nBern;4', delimiter: ';');

    final text = sales.select(['city', 'units']).head(2).toCsv();
    // city,units
    // Zurich,3
    // Geneva,10
    // end::csv[]
    expect(semicolons.height, 2);
    expect(text.replaceAll('\r\n', '\n'), 'city,units\nZurich,3\nGeneva,10\n');
  });

  test('json', () {
    final sales = salesFrame();
    // tag::json[]
    final json = sales.select(['city', 'units']).head(2).toJson();
    // [{"city":"Zurich","units":3},{"city":"Geneva","units":10}]

    final back = DataFrame.fromJson(json);
    // end::json[]
    expect(json.replaceAll(RegExp(r'\s'), ''), '[{"city":"Zurich","units":3},{"city":"Geneva","units":10}]');
    expect(back.ints('units')[1], 10);
  });

  test('parquet', () {
    final sales = salesFrame();
    final folder = Directory.systemTemp.createTempSync('molap-examples');
    final file = '${folder.path}/sales.parquet';
    // tag::parquet[]
    sales.writeParquet(file);
    final again = DataFrame.readParquet(file);

    // or in memory, as bytes
    final Uint8List bytes = sales.toParquet();
    final same = DataFrame.fromParquet(bytes);
    // end::parquet[]
    folder.deleteSync(recursive: true);
    expect(again.height, 12);
    expect(again.columns, sales.columns);
    expect(again.doubles('price')[0], 1200);
    expect(same.shape, (12, 6));
  });
}
