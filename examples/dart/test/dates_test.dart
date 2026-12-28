// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'package:molap/molap.dart';
import 'package:test/test.dart';

import 'data.dart';

void main() {
  test('dates', () {
    // tag::dates[]
    // the CSV reader keeps ISO dates as text: TO_DATE makes them dates
    final sales = DataFrame.readCsv(salesCsv).withColumn('date', 'TO_DATE(date)');
    final days = sales.dates('date'); // DateTimes in UTC at midnight: 2026-01-05, 2026-01-05, 2026-01-12...
    final february = sales.filter("date >= TO_DATE('2026-02-01')"); // 4 rows

    // from Dart: a DateList is a column of dates, a list of DateTimes one of date-times (of no time zone)
    final visits = DataFrame.fromColumns({
      'day': DateList([DateTime(2026, 3, 1), DateTime(2026, 3, 2), DateTime(2026, 3, 3)]),
      'opened': [DateTime(2026, 3, 1, 8, 30), DateTime(2026, 3, 2, 12), DateTime(2026, 3, 3, 17, 45)],
    });
    print(visits.dtypes); // [DataType.date, DataType.datetime]
    print(visits['opened'].first); // 2026-03-01 08:30:00.000Z
    // end::dates[]
    expect(sales.dtype('date'), DataType.date);
    expect(days.first, DateTime.utc(2026, 1, 5));
    expect(february.height, 4);
    expect(visits.dtypes, [DataType.date, DataType.datetime]);
    expect(visits.dates('day'), [DateTime.utc(2026, 3, 1), DateTime.utc(2026, 3, 2), DateTime.utc(2026, 3, 3)]);
    expect(visits.dateTimes('opened'),
        [DateTime.utc(2026, 3, 1, 8, 30), DateTime.utc(2026, 3, 2, 12), DateTime.utc(2026, 3, 3, 17, 45)]);
  });
}
