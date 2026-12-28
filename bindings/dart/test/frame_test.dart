// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The binding against the C library: every wrapper called, its result checked.
import 'dart:io';
import 'dart:typed_data';

import 'package:molap/molap.dart';
import 'package:test/test.dart';

const salesText = 'city,product,price,quantity\nZurich,apple,1.5,10\nZurich,pear,2.0,4\nBern,apple,1.2,7\n'
    'Geneva,pear,2.5,\nBern,pear,2.1,3\n';

DataFrame sales() => DataFrame.fromCsv(salesText);

void main() {
  test('version', () => expect(molapVersion, startsWith('20')));

  test('shape, names, types', () {
    final df = sales();
    expect(df.shape, (5, 4));
    expect(df.columns, ['city', 'product', 'price', 'quantity']);
    expect(df.dtype('price'), DataType.f64);
    expect(df.dtypes.first, DataType.str);
    expect(df.dtypes[3].isNumeric, isTrue);
    expect(() => df.dtype('nope'), throwsA(isA<MolapException>()));
  });

  test('values with nulls', () {
    final df = sales();
    expect(df.strings('city')[3], 'Geneva');
    expect(df.doubles('quantity')[3], isNull);
    expect(df.ints('quantity')[0], 10);
    expect(df.int32s('quantity')[4], 3);
    expect(df.doublesNaN('quantity')[3].isNaN, isTrue);
    expect(df['city'], ['Zurich', 'Zurich', 'Bern', 'Geneva', 'Bern']);
    expect(df['price'][0], 1.5);
  });

  test('errors carry the message', () {
    expect(() => sales().filter('cost > 3'),
        throwsA(isA<MolapException>().having((e) => e.message, 'message', contains('cost'))));
    expect(() => DataFrame.readCsv('/no/such/file.csv'), throwsA(isA<MolapException>()));
  });

  test('building', () {
    final df = DataFrame.fromColumns({
      'x': [1.5, 2.5, 3.5],
      'maybe': [1.0, null, 3.0],
      'n': [1, 2, 3],
      'n32': Int32List.fromList([1, 2, 3]),
      'mixed': [1, 2.5, null],
      'flag': [true, false, null],
      'name': ['a', null, 'c'],
    });
    expect(df.shape, (3, 7));
    expect(df.doubles('maybe'), [1.0, null, 3.0]);
    expect(df.dtype('n'), DataType.i64);
    expect(df.dtype('n32'), DataType.i32);
    expect(df.dtype('mixed'), DataType.f64);
    expect(df.bools('flag'), [true, false, null]);
    expect(df.strings('name'), ['a', null, 'c']);
    expect(
        () => DataFrame.fromColumns({
              'a': [1, 2],
              'b': [1]
            }),
        throwsA(isA<MolapException>()));
    expect(
        () => DataFrame.fromColumns({
              'a': [Object()]
            }),
        throwsA(isA<MolapException>()));
    expect(DataFrame.fromColumns({'a': <double>[], 's': <String>[]}).shape, (0, 2));
  });

  test('rows', () {
    final df = sales();
    expect(df.head(2).height, 2);
    expect(df.tail(1).strings('city'), ['Bern']);
    expect(df.slice(1, 2).strings('product'), ['pear', 'apple']);
    expect(df.sort(['city', 'price'], descending: [false, true]).doubles('price')[0], 2.1);
    expect(() => df.sort(['city'], descending: [true, false]), throwsA(isA<MolapException>()));
    expect(df.unique(['city']).height, 3);
    expect(df.unique().height, 5);
    expect(df.dropNulls().height, 4);
    expect(df.fillNull('quantity', 0).doubles('quantity')[3], 0);
    expect(df.fillNull('city', '?').height, 5);
  });

  test('columns', () {
    final df = sales();
    expect(df.select(['price', 'city']).columns, ['price', 'city']);
    expect(df.drop(['price']).width, 3);
    expect(df.rename('city', 'town').columns.first, 'town');
    expect(df.withColumn('revenue', 'price * quantity').doubles('revenue')[0], 15);
    expect(df.withColumn('price', 'price * 2').columns, df.columns);
  });

  test('groups and joins', () {
    final df = sales();
    final g = df.groupBy(['city']).agg(['sum(quantity) as units', 'mean(price)', 'count()']).sort(['city']);
    expect(g.columns, ['city', 'units', 'price', 'count']);
    expect(g.doubles('units'), [10, 0, 14]);
    expect(df.groupBy(['product']).count().height, 2);

    final cantons = DataFrame.fromColumns({
      'city': ['Zurich', 'Bern'],
      'canton': ['ZH', 'BE'],
    });
    expect(df.join(cantons, on: ['city']).height, 4);
    expect(df.join(cantons, on: ['city'], how: JoinType.left).height, 5);
    expect(df.join(cantons, on: ['city'], how: JoinType.anti).height, 1);
    expect(df.join(cantons.rename('city', 'town'), on: ['city'], rightOn: ['town']).height, 4);
    final first = df.select(['city', 'price']).unique(['city']);
    expect(df.join(first, on: ['city'], suffix: '_first').columns, contains('price_first'));
    expect(DataFrame.concat([df, df, df]).height, 15);
  });

  test('reshaping and statistics', () {
    final df = sales();
    expect(df.pivot(index: ['city'], columns: 'product', values: 'quantity').columns, ['city', 'apple', 'pear']);
    expect(df.select(['city', 'price', 'quantity']).melt(ids: ['city']).shape, (10, 3));
    expect(df.melt(ids: ['city'], values: ['price'], variableName: 'what', valueName: 'amount').columns,
        ['city', 'what', 'amount']);
    expect(df.valueCounts('city').ints('count').first, 2);
    final summary = df.describe();
    expect(summary.height, 4);
    expect(summary.doubles('mean')[2], 1.86);
    expect(df.filter('price > 2').collect().height, 2);
  });

  test('output round trips', () {
    final df = sales();
    expect(DataFrame.fromCsv(df.toCsv()).shape, (5, 4));
    expect(DataFrame.fromJson(df.toJson()).height, 5);
    expect(DataFrame.fromParquet(df.toParquet()).shape, (5, 4));
    final dir = Directory.systemTemp.createTempSync('molap-dart');
    try {
      df.writeCsv('${dir.path}/s.csv');
      df.writeParquet('${dir.path}/s.parquet');
      expect(DataFrame.readCsv('${dir.path}/s.csv').height, 5);
      expect(DataFrame.readParquet('${dir.path}/s.parquet').height, 5);
    } finally {
      dir.deleteSync(recursive: true);
    }
    expect(df.toString(), contains('Geneva'));
  });

  test('dispose releases at once; derived frames outlive their source', () {
    final df = sales();
    final filtered = df.filter('price > 2');
    df.dispose();
    df.dispose(); // twice: nothing
    expect(() => df.height, throwsStateError);
    expect(filtered.strings('city'), ['Geneva', 'Bern']);
  });

  test('many frames left to the finalizer', () {
    final df = sales();
    for (var i = 0; i < 20000; i++) {
      expect(df.filter('quantity > ${i % 10}').height, lessThanOrEqualTo(4));
    }
  });

  test('describe names the types as MOLAP does, top as text', () {
    final summary = sales().describe();
    expect(summary.strings('type'), ['str', 'str', 'f64', 'i32']);
    expect(summary.dtype('top'), DataType.str);
    expect(summary.strings('top')[0], 'Zurich');
  });

  test('fillNull dispatches on the type of the value', () {
    final df = DataFrame.fromColumns({
      'f': [1.5, null],
      'i': [1, null],
      'b': [true, null],
      's': ['x', null],
    });
    expect(df.dtype('i'), DataType.i64);
    expect(df.fillNull('i', 7).ints('i'), [1, 7]);
    expect(df.fillNull('i', 7).dtype('i'), DataType.i64);
    expect(df.fillNull('i', 2.0).ints('i'), [1, 2]);
    expect(() => df.fillNull('i', 2.5),
        throwsA(isA<MolapException>().having((e) => e.message, 'message', contains('2.5'))));
    expect(df.fillNull('f', 7).doubles('f'), [1.5, 7.0]);
    expect(df.fillNull('f', 0.25).doubles('f'), [1.5, 0.25]);
    expect(df.fillNull('b', false).bools('b'), [true, false]);
    expect(df.fillNull('s', '?').strings('s'), ['x', '?']);
    expect(() => df.fillNull('s', Object()), throwsA(isA<MolapException>()));
    // a CSV column of i32
    expect(sales().fillNull('quantity', 0).int32s('quantity')[3], 0);
    expect(sales().fillNull('quantity', 0).dtype('quantity'), DataType.i32);
  });

  test('dates and date-times in and out', () {
    final df = DataFrame.fromColumns({
      'day': DateList([DateTime(2026, 3, 1), null, DateTime.utc(1969, 12, 31, 23, 59)]),
      'at': [DateTime.utc(2026, 3, 1, 8, 30), null, DateTime(1960, 1, 2, 3, 4, 5, 6, 7)],
    });
    expect(df.dtypes, [DataType.date, DataType.datetime]);
    expect(df.dates('day'), [DateTime.utc(2026, 3, 1), null, DateTime.utc(1969, 12, 31)]);
    expect(df['day'], df.dates('day'));
    // a local DateTime keeps its hours: a date-time has no time zone
    expect(df.dateTimes('at'), [DateTime.utc(2026, 3, 1, 8, 30), null, DateTime.utc(1960, 1, 2, 3, 4, 5, 6, 7)]);
    expect(df['at'], df.dateTimes('at'));
    // a date as a date-time: its midnight
    expect(df.dateTimes('day').first, DateTime.utc(2026, 3, 1));
    expect(df.strings('day').first, '2026-03-01');
    expect(df.filter("day >= TO_DATE('2026-01-01')").height, 1);
    expect(df.withColumn('year', 'YEAR(day)').ints('year'), [2026, null, 1969]);
    expect(() => df.dates('nope'), throwsA(isA<MolapException>()));
    // text into dates, and through Parquet
    final parsed = DataFrame.fromCsv('d\n2026-01-05\n2026-02-09\n').withColumn('d', 'TO_DATE(d)');
    expect(parsed['d'], [DateTime.utc(2026, 1, 5), DateTime.utc(2026, 2, 9)]);
    final back = DataFrame.fromParquet(df.toParquet());
    expect(back.dates('day'), df.dates('day'));
    expect(back.dateTimes('at'), df.dateTimes('at')); // to the microsecond
  });

  test('a failed build releases its builder', () {
    for (var i = 0; i < 1000; i++) {
      expect(
          () => DataFrame.fromColumns({
                'a': [1, 2],
                'b': [Object(), 1],
              }),
          throwsA(isA<MolapException>()));
    }
    expect(
        () => DataFrame.fromColumns({
              'a': [1],
              'a ': [2],
            }),
        returnsNormally);
    // an empty name refused by the library, the builder released all the same
    for (var i = 0; i < 1000; i++) {
      expect(() => DataFrame.fromColumns({'a': [1], '': [3]}), throwsA(isA<MolapException>()));
    }
  });

  test('clone: another handle, released on its own', () {
    final df = sales();
    final copy = df.clone();
    df.dispose();
    expect(copy.shape, (5, 4));
    copy.dispose();
    expect(() => copy.height, throwsStateError);
  });

  test('sql over one frame, the table self', () {
    final revenue = sales().sql('SELECT city, SUM(price * quantity) AS revenue, COUNT(*) AS n FROM self '
        'GROUP BY city ORDER BY revenue DESC');
    expect(revenue.columns, ['city', 'revenue', 'n']);
    expect(revenue.strings('city'), ['Zurich', 'Bern', 'Geneva']);
    expect(revenue.doubles('revenue')[0], 23.0);
    expect(revenue.doubles('revenue')[1], closeTo(14.7, 1e-9));
    expect(revenue.doubles('revenue')[2], isNull);
    expect(() => sales().sql('SELECT city, ROW_NUMBER() OVER () FROM self'), throwsA(isA<MolapException>()));
  });

  test('a SQL context of several frames', () {
    final cities = DataFrame.fromCsv('name,country\nZurich,CH\nBern,CH\nParis,FR\n');
    final sql = SqlContext()
      ..register('sales', sales())
      ..register('cities', cities);
    cities.dispose(); // the context keeps its own
    expect(sql.tables, ['sales', 'cities']);
    final joined = sql.execute('SELECT c.country, SUM(s.quantity) AS units FROM sales s '
        'LEFT JOIN cities c ON s.city = c.name GROUP BY c.country ORDER BY 1');
    expect(joined.strings('country'), ['CH', null]);
    expect(joined.ints('units')[0], 24);
    expect(() => sql.execute('SELECT nope FROM sales'),
        throwsA(isA<MolapException>().having((e) => e.message, 'message', contains("Unknown column 'nope'"))));
    expect(sql.unregister('cities'), isTrue);
    expect(sql.unregister('cities'), isFalse);
    expect(sql.tables, ['sales']);
    expect(() => sql.execute('SELECT * FROM cities'), throwsA(isA<MolapException>()));
    sql.dispose();
    sql.dispose();
    expect(() => sql.tables, throwsStateError);
    expect(joined.height, 2); // results outlive their context
    expect(SqlContext().tables, isEmpty);
  });

  test('many contexts left to the finalizer', () {
    final df = sales();
    for (var i = 0; i < 5000; i++) {
      final sql = SqlContext()..register('t', df);
      expect(sql.execute('SELECT * FROM t WHERE quantity > ${i % 10}').height, lessThanOrEqualTo(4));
    }
  });
}
