// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The common benchmark of benchmark/languages/README.md in Dart: MOLAP (the molap package over libmolap)
// against idiomatic hand-written Dart (a list of records, maps, sets), there being no widely used data frame library
// for Dart. On the million rows of build/dataframe-benchmark/dataset.csv; each operation 2 warm-up runs, then 5 timed
// runs, the median; every result materialised and checked against MOLAP's. Writes
// benchmark/results/languages/dart-collections.json.
//
//     dart run bin/bench.dart        # from benchmark/languages/dart
//     DATASET=… OUT=… dart run bin/bench.dart
import 'dart:io';
import 'dart:isolate';

import 'package:collection/collection.dart';
import 'package:molap/molap.dart';

const warmup = 2;
const runs = 5;

/// The median wall-clock time of [f] in milliseconds, and its last result, after the warm-up runs.
(double, T) time<T>(T Function() f) {
  for (var i = 0; i < warmup; i++) {
    f();
  }
  final times = <double>[];
  late T last;
  for (var i = 0; i < runs; i++) {
    final watch = Stopwatch()..start();
    last = f();
    times.add(watch.elapsedMicroseconds / 1000);
  }
  times.sort();
  return (times[runs ~/ 2], last);
}

void close(double a, double b, String what) {
  final tolerance = 1e-6 * [a.abs(), b.abs(), 1.0].reduce((x, y) => x > y ? x : y);
  if ((a - b).abs() > tolerance) throw StateError('$what: MOLAP $a, Dart $b');
}

void check(bool ok, String what) {
  if (!ok) throw StateError(what);
}

typedef Sale = ({int id, String category, double value, int qty});
typedef Amount = ({int id, String category, double value, int qty, double amount});
typedef Joined = ({int id, String category, double value, int qty, String region, double weight});
typedef Category = ({String category, String region, double weight});

/// Accumulates the three aggregates of a group.
class Aggregates {
  double sum = 0;
  int qty = 0;
  int count = 0;
}

double molapSum(DataFrame df, String column) => df.doublesNaN(column).fold(0.0, (a, b) => b.isNaN ? a : a + b);

double molapCat7(DataFrame df, String column) => df.filter("category = 'cat-7'").doubles(column).first!;

String shell(String command, List<String> args) => Process.runSync(command, args).stdout.toString().trim();

void main() {
  final package = Isolate.resolvePackageUriSync(Uri.parse('package:molap_benchmark/'));
  final root = (package ?? File(Platform.script.toFilePath()).parent.uri).resolve('../../../../');
  final env = Platform.environment;
  final dataset = env['DATASET'] ?? root.resolve('build/dataframe-benchmark/dataset.csv').toFilePath();
  if (!File(dataset).existsSync())
    throw StateError('$dataset missing: python3 benchmark/languages/make_dataset.py');
  final out = env['OUT'] ?? root.resolve('benchmark/results/languages/dart-collections.json').toFilePath();
  final tmp = Directory.systemTemp.createTempSync('molap-bench-dart');

  final rows = <Map<String, Object>>[];
  void record(String name, double molap, double other) {
    print(
        '${name.padRight(24)} MOLAP ${molap.toStringAsFixed(2).padLeft(9)} ms   Dart ${other.toStringAsFixed(2).padLeft(9)} ms');
    rows.add({
      'name': name,
      'molap_ms': double.parse(molap.toStringAsFixed(2)),
      'other_ms': double.parse(other.toStringAsFixed(2))
    });
  }

  // Read CSV
  final (mRead, md) = time(() => DataFrame.readCsv(dataset));
  final (dRead, dd) = time(() {
    final lines = File(dataset).readAsLinesSync();
    return <Sale>[
      for (var i = 1; i < lines.length; i++)
        if (lines[i].split(',') case [final id, final category, final value, final qty])
          (id: int.parse(id), category: category, value: double.parse(value), qty: int.parse(qty))
    ];
  });
  check(md.height == 1000000 && dd.length == 1000000, 'Read CSV: rows');
  close(molapSum(md, 'value'), dd.fold(0.0, (a, r) => a + r.value), 'Read CSV');
  record('Read CSV', mRead, dRead);

  // Filter
  {
    final (m, mr) = time(() => md.filter('value > 0.5').collect());
    final (d, dr) = time(() => dd.where((r) => r.value > 0.5).toList());
    check(mr.height == dr.length, 'Filter: rows');
    close(molapSum(mr, 'qty'), dr.fold(0.0, (a, r) => a + r.qty), 'Filter');
    record('Filter', m, d);
  }

  // Computed column
  {
    final (m, mr) = time(() => md.withColumn('amount', 'value * qty').collect());
    final (d, dr) = time(() => <Amount>[
          for (final r in dd) (id: r.id, category: r.category, value: r.value, qty: r.qty, amount: r.value * r.qty)
        ]);
    close(molapSum(mr, 'amount'), dr.fold(0.0, (a, r) => a + r.amount), 'Computed column');
    record('Computed column', m, d);
  }

  void checkIds(DataFrame m, List<Sale> d, String what) {
    final ids = m.ints('id');
    for (final i in [0, 1, 500000, 999999]) {
      check(ids[i] == d[i].id, '$what, row $i: MOLAP ${ids[i]}, Dart ${d[i].id}');
    }
  }

  // Sort by value
  {
    final (m, mr) = time(() => md.sort(['value']).collect());
    final (d, dr) = time(() => List.of(dd)..sort((a, b) => a.value.compareTo(b.value)));
    checkIds(mr, dr, 'Sort by value');
    record('Sort by value', m, d);
  }

  // Sort by category (stable: List.sort is not, package:collection's mergeSort is)
  {
    final (m, mr) = time(() => md.sort(['category']).collect());
    final (d, dr) =
        time(() => List.of(dd)..let((l) => mergeSort(l, compare: (a, b) => a.category.compareTo(b.category))));
    checkIds(mr, dr, 'Sort by category');
    record('Sort by category', m, d);
  }

  // Group by, sum
  {
    final (m, mr) = time(() => md.groupBy(['category']).agg(['sum(value)']).collect());
    final (d, dr) = time(() {
      final sums = <String, double>{};
      for (final r in dd) {
        sums.update(r.category, (s) => s + r.value, ifAbsent: () => r.value);
      }
      return sums;
    });
    check(mr.height == 1000 && dr.length == 1000, 'Group by, sum: groups');
    close(molapSum(mr, 'value'), dr.values.sum, 'Group by, sum');
    close(molapCat7(mr, 'value'), dr['cat-7']!, 'Group by, sum (cat-7)');
    record('Group by, sum', m, d);
  }

  // Group by, 3 aggregates
  {
    final (m, mr) = time(() => md.groupBy(['category']).agg(['sum(value)', 'mean(qty)', 'count()']).collect());
    final (d, dr) = time(() {
      final groups = <String, Aggregates>{};
      for (final r in dd) {
        final g = groups.putIfAbsent(r.category, Aggregates.new);
        g.sum += r.value;
        g.qty += r.qty;
        g.count++;
      }
      return {
        for (final MapEntry(:key, :value) in groups.entries)
          key: (sum: value.sum, mean: value.qty / value.count, count: value.count)
      };
    });
    check(mr.height == dr.length, 'Group by, 3 aggregates: groups');
    close(molapSum(mr, 'count'), dr.values.map((g) => g.count).sum.toDouble(), 'Group by, 3 aggregates (count)');
    close(molapCat7(mr, 'qty'), dr['cat-7']!.mean, 'Group by, 3 aggregates (mean qty of cat-7)');
    record('Group by, 3 aggregates', m, d);
  }

  // Join
  {
    final categories = <Category>[
      for (var i = 0; i < 1000; i++) (category: 'cat-$i', region: 'region-${i % 10}', weight: i / 1000)
    ];
    final mc = DataFrame.fromColumns({
      'category': [for (final c in categories) c.category],
      'region': [for (final c in categories) c.region],
      'weight': [for (final c in categories) c.weight],
    });
    final (m, mr) = time(() => md.join(mc, on: ['category']).collect());
    final (d, dr) = time(() {
      final byName = {for (final c in categories) c.category: c};
      return <Joined>[
        for (final r in dd)
          if (byName[r.category] case final c?)
            (id: r.id, category: r.category, value: r.value, qty: r.qty, region: c.region, weight: c.weight)
      ];
    });
    check(mr.height == dr.length, 'Join: rows');
    close(molapSum(mr, 'weight'), dr.fold(0.0, (a, r) => a + r.weight), 'Join');
    record('Join', m, d);
  }

  // Filter, group by
  {
    final (m, mr) = time(() => md.filter('value > 0.5').groupBy(['category']).agg(['sum(qty)']).collect());
    final (d, dr) = time(() {
      final sums = <String, int>{};
      for (final r in dd) {
        if (r.value > 0.5) sums.update(r.category, (s) => s + r.qty, ifAbsent: () => r.qty);
      }
      return sums;
    });
    check(mr.height == dr.length, 'Filter, group by: groups');
    close(molapSum(mr, 'qty'), dr.values.sum.toDouble(), 'Filter, group by');
    close(molapCat7(mr, 'qty'), dr['cat-7']!.toDouble(), 'Filter, group by (cat-7)');
    record('Filter, group by', m, d);
  }

  // Unique
  {
    final (m, mr) = time(() => md.unique(['category']).select(['category']).collect());
    final (d, dr) = time(() => {for (final r in dd) r.category});
    check(mr.height == 1000 && dr.length == 1000, 'Unique: count');
    check(mr.strings('category').toSet().containsAll(dr), 'Unique: values');
    record('Unique', m, d);
  }

  // Value counts
  {
    final (m, mr) = time(() => md.valueCounts('category').collect());
    final (d, dr) = time(() {
      final counts = <String, int>{};
      for (final r in dd) {
        counts.update(r.category, (n) => n + 1, ifAbsent: () => 1);
      }
      return counts.entries.toList()..sort((a, b) => b.value.compareTo(a.value));
    });
    check(mr.height == dr.length, 'Value counts: rows');
    close(molapSum(mr, 'count'), dr.map((e) => e.value).sum.toDouble(), 'Value counts');
    close(mr.doubles('count').first!, dr.first.value.toDouble(), 'Value counts (most frequent)');
    record('Value counts', m, d);
  }

  // Write CSV
  {
    final mf = '${tmp.path}/molap.csv', df = '${tmp.path}/dart.csv';
    final (m, _) = time(() => md.writeCsv(mf));
    final (d, _) = time(() {
      final b = StringBuffer('id,category,value,qty\n');
      for (final r in dd) {
        b
          ..write(r.id)
          ..write(',')
          ..write(r.category)
          ..write(',')
          ..write(r.value)
          ..write(',')
          ..write(r.qty)
          ..write('\n');
      }
      File(df).writeAsStringSync(b.toString());
    });
    check(File(mf).readAsLinesSync().length == 1000001 && File(df).readAsLinesSync().length == 1000001,
        'Write CSV: lines');
    record('Write CSV', m, d);
  }
  tmp.deleteSync(recursive: true);

  final target = Platform.environment['MOLAP_BENCHMARK_TARGET'] ?? 'macosArm64';
  final machine = Platform.environment['MOLAP_BENCHMARK_MACHINE'] ??
      '${shell('sysctl', ['-n', 'machdep.cpu.brand_string'])}, ${shell('sysctl', ['-n', 'hw.ncpu'])} cores, macOS ${shell('sw_vers', ['-productVersion'])}';
  final dart = Platform.version.split(' ').first;
  final notes =
      'Dart $dart (the VM, JIT, dart run); MOLAP $molapVersion through its C library (libmolap, Kotlin/Native, '
      '$target) and the molap package (dart:ffi). There is no widely used data frame library for Dart: on pub.dev '
      '(December 2026) the most used, ml_dataframe (17 likes, about 8k downloads a month, mostly through ml_algo), '
      'holds data for machine learning and has no filter, sort, group-by or join. MOLAP is therefore compared with '
      'what a Dart developer writes by hand: a list of records (id, category, value, qty), list comprehensions, '
      'maps and sets, the CSV split by hand (the data has no quotes), the stable sort mergeSort of package:collection '
      '(List.sort is not stable), all on one isolate. Median of $runs runs after $warmup warm-ups, wall clock measured '
      'in Dart, the cost of crossing into the C library included. Every result materialised (MOLAP\'s views with '
      'collect, new lists and maps in Dart) and checked against MOLAP\'s: sizes, sums, the ids of sorted rows, the '
      'aggregates of one category, the lines written. MOLAP works on several threads at reading '
      'and writing CSV, the group-bys, the join, the distinct values and the value counts (from 131,072 rows), '
      'and at copying its views into columns; on one core otherwise.';
  final json = '''{
  "language": "Dart",
  "library": "Dart collections",
  "machine": "$machine",
  "date": "${shell('date', ['+%Y-%m-%d'])}",
  "rows": 1000000,
  "title": "Dart: MOLAP vs hand-written Dart collections",
  "source": "benchmark/languages/dart (dart run bin/bench.dart)",
  "notes": "${notes.replaceAll('"', r'\"')}",
  "operations": [
${rows.map((r) => '    { "name": "${r['name']}", "molap_ms": ${r['molap_ms']}, "other_ms": ${r['other_ms']} }').join(',\n')}
  ]
}
''';
  File(out).writeAsStringSync(json);
  print('written $out');
}

extension<T> on T {
  /// Calls [f] with this value, for a statement in an expression.
  T let(void Function(T) f) {
    f(this);
    return this;
  }
}
