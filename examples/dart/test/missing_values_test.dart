// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:molap/molap.dart';
import 'package:test/test.dart';

void main() {
  // tag::data[]
  final readings = DataFrame.fromColumns({
    'station': ['Zurich', 'Bern', 'Basel', 'Geneva'],
    'temperature': [3.5, null, double.nan, 6.0],
    'rain': [1.2, 0.0, null, 2.4],
  });
  // end::data[]

  test('drop', () {
    // tag::drop[]
    final withTemperature = readings.dropNulls(['temperature']); // Basel's NaN kept
    final complete = readings.dropNulls(); // a null in any column: dropped
    // end::drop[]
    expect(withTemperature.height, 3);
    expect(complete.strings('station'), ['Zurich', 'Geneva']);
  });

  test('fill', () {
    // tag::fill[]
    final zeros = readings.fillNull('rain', 0);

    // the average of the known temperatures, computed in Dart (null and NaN left out)
    final known = readings.doubles('temperature').nonNulls.where((t) => !t.isNaN).toList();
    final average = known.reduce((a, b) => a + b) / known.length; // 4.75
    final filled = readings.fillNull('temperature', average);
    // end::fill[]
    expect(zeros.doubles('rain')[2], 0);
    final t = filled.doubles('temperature');
    expect([t[0], t[1], t[3]], [3.5, 4.75, 6.0]);
    expect(t[2]!.isNaN, isTrue);
  });

  test('statistics', () {
    // tag::statistics-skip[]
    // statistics leave the nulls out; NaN is a number, which makes them NaN
    final stats = readings.groupBy([]).agg(['sum(rain) as rain', 'mean(temperature) as temperature']);
    print(stats.doubles('rain')); // [3.6]
    print(stats.doubles('temperature')); // [NaN]
    // end::statistics-skip[]
    expect(stats.doubles('rain')[0], closeTo(3.6, 1e-9));
    expect(stats.doubles('temperature')[0]!.isNaN, isTrue);
  });
}
