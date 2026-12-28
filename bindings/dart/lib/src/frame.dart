// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import 'dart:collection';
import 'dart:convert';
import 'dart:ffi';
import 'dart:typed_data';

import 'package:ffi/ffi.dart';

import 'bindings.dart' as c;

/// An error of MOLAP (the message of `molap_last_error`), or of the arguments before they reach it.
class MolapException implements Exception {
  final String message;

  MolapException(this.message);

  /// The last error of MOLAP on this thread.
  factory MolapException.last() {
    final p = c.molapLastError();
    return MolapException(p == nullptr ? 'unknown error of MOLAP' : p.toDartString());
  }

  @override
  String toString() => 'MolapException: $message';
}

/// The type of a column, as MOLAP names it.
enum DataType {
  f64,
  f32,
  i64,
  i32,
  i16,
  i8,

  /// `bool` in MOLAP (a Dart enum value cannot be named after the type).
  boolean,
  str,
  date,
  datetime,
  instant,
  time,
  geometry,
  object;

  static DataType parse(String name) =>
      name == 'bool' ? boolean : DataType.values.firstWhere((t) => t.name == name, orElse: () => object);

  /// Whether the values are numbers.
  bool get isNumeric => index <= i8.index;
}

/// How the rows of two frames are matched by [DataFrame.join].
enum JoinType {
  /// The pairs of rows that match.
  inner,

  /// Every row of the left frame, with the columns of its match or nulls.
  left,

  /// Every row of the right frame.
  right,

  /// Every row of both.
  full,

  /// The rows of the left frame that have a match (its columns only).
  semi,

  /// The rows of the left frame that have none.
  anti,
}

/// How the values of a [DataFrame.pivot] are aggregated.
enum Aggregate { sum, mean, min, max, first, count }

final _finalizer = NativeFinalizer(c.molapFreePointer);
final _contextFinalizer = NativeFinalizer(c.molapContextFreePointer);

/// The values of a column of dates (MOLAP's `date`, days without a time) for [DataFrame.fromColumns]: the year, month
/// and day of each [DateTime], its time ignored. A plain list of [DateTime]s is a `datetime` column.
///
/// ```dart
/// final visits = DataFrame.fromColumns({
///   'day': DateList([DateTime(2026, 3, 1), DateTime(2026, 3, 2)]),
///   'visitors': [120, 135],
/// });
/// ```
final class DateList extends ListBase<DateTime?> {
  final List<DateTime?> _dates;

  DateList(Iterable<DateTime?> dates) : _dates = List.of(dates);

  @override
  int get length => _dates.length;

  @override
  set length(int n) => _dates.length = n;

  @override
  DateTime? operator [](int i) => _dates[i];

  @override
  void operator []=(int i, DateTime? value) => _dates[i] = value;
}

const _microsPerDay = 86400000000;

/// The days since 1970-01-01 of the date of [d] (its year, month and day).
int _epochDay(DateTime d) => DateTime.utc(d.year, d.month, d.day).microsecondsSinceEpoch ~/ _microsPerDay;

/// The microseconds since 1970-01-01T00:00 of the date and time of [d] as written (no time zone: a local DateTime
/// keeps its hours).
int _epochMicros(DateTime d) => d.isUtc
    ? d.microsecondsSinceEpoch
    : DateTime.utc(d.year, d.month, d.day, d.hour, d.minute, d.second, d.millisecond, d.microsecond)
        .microsecondsSinceEpoch;

/// A MOLAP data frame: columns named by strings, rows by their position.
///
/// Frames are immutable: every operation returns a new frame (a view of this one where MOLAP has one), and the frame
/// it came from may be released first. The native frame is released when this object is garbage collected, or at once
/// by [dispose].
final class DataFrame implements Finalizable {
  Pointer<c.MolapFrame> _handle;

  DataFrame._(this._handle) {
    _finalizer.attach(this, _handle.cast(), detach: this);
  }

  /// The frame of a handle returned by the library, or its last error if NULL.
  static DataFrame _of(Pointer<c.MolapFrame> handle) {
    if (handle == nullptr) throw MolapException.last();
    return DataFrame._(handle);
  }

  Pointer<c.MolapFrame> get _h {
    if (_handle == nullptr) throw StateError('This DataFrame was disposed');
    return _handle;
  }

  /// Releases the native frame now (it is released when garbage collected otherwise). The frame cannot be used after.
  void dispose() {
    if (_handle == nullptr) return;
    _finalizer.detach(this);
    c.molapFree(_handle.cast());
    _handle = nullptr;
  }

  /// Another handle on the same frame, released on its own: disposing either leaves the other valid.
  DataFrame clone() => _of(c.molapClone(_h));

  // ---- reading ------------------------------------------------------------------------------------------------------

  /// The frame of the CSV file at [path]: its first line the names of the columns, the types inferred.
  factory DataFrame.readCsv(String path, {String delimiter = ','}) =>
      using((a) => _of(c.molapReadCsvFile(path.toNativeUtf8(allocator: a), _delimiter(delimiter))));

  /// The frame of CSV text.
  factory DataFrame.fromCsv(String text, {String delimiter = ','}) =>
      using((a) => _of(c.molapReadCsv(text.toNativeUtf8(allocator: a), _delimiter(delimiter))));

  /// The frame of a JSON array of objects (nested objects as `a.b` columns).
  factory DataFrame.fromJson(String text) => using((a) => _of(c.molapReadJson(text.toNativeUtf8(allocator: a))));

  /// The frame of the Parquet file at [path].
  factory DataFrame.readParquet(String path) =>
      using((a) => _of(c.molapReadParquetFile(path.toNativeUtf8(allocator: a))));

  /// The frame of the bytes of a Parquet file.
  factory DataFrame.fromParquet(Uint8List bytes) => using((a) {
        final p = a<Uint8>(bytes.isEmpty ? 1 : bytes.length);
        p.asTypedList(bytes.length).setAll(0, bytes);
        return _of(c.molapReadParquet(p, bytes.length));
      });

  // ---- building -----------------------------------------------------------------------------------------------------

  /// The frame of the named [columns], in their order, all of the same length. A column is a list of `double`s
  /// (`f64`), of `int`s (`i64`; an [Int32List] is `i32`), of `bool`s, of `String`s, of [DateTime]s (`datetime`, the
  /// date and time as written: a local DateTime keeps its hours) or a [DateList] (`date`), `null` for a missing value;
  /// a list of `int`s and `double`s is `f64`.
  ///
  /// ```dart
  /// final cities = DataFrame.fromColumns({
  ///   'city': ['Zurich', 'Geneva'],
  ///   'population': [443037, 209061],
  /// });
  /// ```
  factory DataFrame.fromColumns(Map<String, List<Object?>> columns) {
    final rows = columns.isEmpty ? 0 : columns.values.first.length;
    for (final MapEntry(:key, :value) in columns.entries) {
      if (value.length != rows) {
        throw MolapException('the columns of a frame must have the same length: '
            "'${columns.keys.first}' has $rows values, '$key' ${value.length}");
      }
    }
    if (rows > 0x7fffffff) throw MolapException('too many rows for MOLAP: $rows');
    final builder = c.molapBuilderNew(rows);
    if (builder == nullptr) throw MolapException.last();
    try {
      for (final MapEntry(:key, :value) in columns.entries) {
        if (using((a) => _addColumn(builder, key.toNativeUtf8(allocator: a), value, a)) < 0) {
          throw MolapException.last();
        }
      }
    } catch (_) {
      c.molapBuilderFree(builder);
      rethrow;
    }
    return _of(c.molapBuilderFinish(builder));
  }

  static int _addColumn(Pointer<c.MolapBuilder> b, Pointer<Utf8> name, List<Object?> values, Arena a) {
    final n = values.length;
    final size = n == 0 ? 1 : n;
    Pointer<Uint8> validity(List<Object?> v) {
      if (!v.contains(null)) return nullptr;
      final p = a<Uint8>(size);
      for (var i = 0; i < n; i++) {
        p[i] = v[i] == null ? 0 : 1;
      }
      return p;
    }

    if (values is Int32List) {
      final p = a<Int32>(size);
      p.asTypedList(n).setAll(0, values);
      return c.molapBuilderAddI32(b, name, p, nullptr);
    }
    if (values is DateList) {
      final p = a<Int32>(size);
      for (var i = 0; i < n; i++) {
        final d = values[i];
        p[i] = d == null ? 0 : _epochDay(d);
      }
      return c.molapBuilderAddDate(b, name, p, validity(values));
    }
    final present = values.whereType<Object>();
    if (present.isNotEmpty && present.every((v) => v is DateTime)) {
      final p = a<Int64>(size);
      for (var i = 0; i < n; i++) {
        final d = values[i] as DateTime?;
        p[i] = d == null ? 0 : _epochMicros(d);
      }
      return c.molapBuilderAddDatetime(b, name, p, validity(values));
    }
    if (present.isEmpty || present.every((v) => v is String)) {
      final p = a<Pointer<Utf8>>(size);
      for (var i = 0; i < n; i++) {
        final v = values[i] as String?;
        p[i] = v == null ? nullptr : v.toNativeUtf8(allocator: a);
      }
      return c.molapBuilderAddStr(b, name, p);
    }
    if (present.every((v) => v is int)) {
      final p = a<Int64>(size);
      for (var i = 0; i < n; i++) {
        p[i] = (values[i] as int?) ?? 0;
      }
      return c.molapBuilderAddI64(b, name, p, validity(values));
    }
    if (present.every((v) => v is num)) {
      final p = a<Double>(size);
      if (values is Float64List) {
        p.asTypedList(n).setAll(0, values);
      } else {
        for (var i = 0; i < n; i++) {
          p[i] = (values[i] as num?)?.toDouble() ?? 0;
        }
      }
      return c.molapBuilderAddF64(b, name, p, validity(values));
    }
    if (present.every((v) => v is bool)) {
      final p = a<Uint8>(size);
      for (var i = 0; i < n; i++) {
        p[i] = values[i] == true ? 1 : 0;
      }
      return c.molapBuilderAddBool(b, name, p, validity(values));
    }
    throw MolapException('a column holds doubles, ints, bools, Strings or DateTimes: ${values.runtimeType}');
  }

  // ---- shape --------------------------------------------------------------------------------------------------------

  /// The number of rows.
  int get height => c.molapHeight(_h);

  /// The number of columns.
  int get width => c.molapWidth(_h);

  /// (rows, columns)
  (int, int) get shape => (height, width);

  /// The names of the columns, in order.
  List<String> get columns => [for (var i = 0; i < width; i++) _take(c.molapColumnName(_h, i))!];

  /// The type of the column [name].
  DataType dtype(String name) {
    final t = using((a) => _take(c.molapColumnType(_h, name.toNativeUtf8(allocator: a))));
    if (t == null) throw MolapException.last();
    return DataType.parse(t);
  }

  /// The types of the columns, in order.
  List<DataType> get dtypes => [for (final name in columns) dtype(name)];

  // ---- values -------------------------------------------------------------------------------------------------------

  List<T?> _read<N extends NativeType, T>(
    String name,
    Pointer<N> Function(Arena, int) allocate,
    int Function(Pointer<c.MolapFrame>, Pointer<Utf8>, Pointer<N>, Pointer<Uint8>) read,
    List<T> Function(Pointer<N>, int) values,
  ) =>
      using((a) {
        final n = height;
        final out = allocate(a, n == 0 ? 1 : n);
        final valid = a<Uint8>(n == 0 ? 1 : n);
        if (read(_h, name.toNativeUtf8(allocator: a), out, valid) < 0) throw MolapException.last();
        final v = values(out, n);
        final ok = valid.asTypedList(n);
        return [for (var i = 0; i < n; i++) ok[i] != 0 ? v[i] : null];
      });

  /// The values of the column [name] as numbers (converted), `null` where null.
  List<double?> doubles(String name) =>
      _read<Double, double>(name, (a, n) => a<Double>(n), c.molapColumnF64, (p, n) => p.asTypedList(n));

  /// The values of the column [name] as numbers in a [Float64List], NaN where null: no nulls to check.
  Float64List doublesNaN(String name) => using((a) {
        final n = height;
        final out = a<Double>(n == 0 ? 1 : n);
        if (c.molapColumnF64(_h, name.toNativeUtf8(allocator: a), out, nullptr) < 0) throw MolapException.last();
        return Float64List.fromList(out.asTypedList(n));
      });

  /// The values of the column [name] as integers (converted), `null` where null.
  List<int?> ints(String name) =>
      _read<Int64, int>(name, (a, n) => a<Int64>(n), c.molapColumnI64, (p, n) => p.asTypedList(n));

  /// The values of the column [name] as 32-bit integers (converted), `null` where null.
  List<int?> int32s(String name) =>
      _read<Int32, int>(name, (a, n) => a<Int32>(n), c.molapColumnI32, (p, n) => p.asTypedList(n));

  /// The values of the column [name] as booleans, `null` where null.
  List<bool?> bools(String name) => _read<Uint8, bool>(
      name, (a, n) => a<Uint8>(n), c.molapColumnBool, (p, n) => [for (final v in p.asTypedList(n)) v != 0]);

  /// The values of the column [name] as text (numbers and dates formatted by MOLAP), `null` where null.
  List<String?> strings(String name) => using((a) {
        final n = height;
        final offsets = a<Int64>(n + 1);
        final valid = a<Uint8>(n == 0 ? 1 : n);
        final buffer = c.molapColumnStr(_h, name.toNativeUtf8(allocator: a), offsets, valid);
        if (buffer == nullptr) throw MolapException.last();
        try {
          final o = offsets.asTypedList(n + 1);
          final bytes = buffer.cast<Uint8>().asTypedList(o[n]);
          final ok = valid.asTypedList(n);
          return [
            for (var i = 0; i < n; i++) ok[i] != 0 ? utf8.decode(Uint8List.sublistView(bytes, o[i], o[i + 1])) : null
          ];
        } finally {
          c.molapStringFree(buffer);
        }
      });

  /// The values of the column [name], a `date`, as dates: [DateTime]s in UTC at midnight, `null` where null.
  List<DateTime?> dates(String name) => _read<Int32, DateTime>(
      name,
      (a, n) => a<Int32>(n),
      c.molapColumnDate,
      (p, n) =>
          [for (final d in p.asTypedList(n)) DateTime.fromMicrosecondsSinceEpoch(d * _microsPerDay, isUtc: true)]);

  /// The values of the column [name], a `datetime`, `instant` or `date`, as [DateTime]s in UTC (a `datetime`, of no
  /// time zone, with its date and time as written), `null` where null.
  List<DateTime?> dateTimes(String name) => _read<Int64, DateTime>(name, (a, n) => a<Int64>(n), c.molapColumnDatetime,
      (p, n) => [for (final us in p.asTypedList(n)) DateTime.fromMicrosecondsSinceEpoch(us, isUtc: true)]);

  /// The values of the column [name] in the Dart type of its type: `double`, `int`, `bool`, [DateTime] (dates,
  /// date-times and instants, in UTC) or `String`.
  List<Object?> operator [](String name) => switch (dtype(name)) {
        DataType.f64 || DataType.f32 => doubles(name),
        DataType.i64 || DataType.i32 || DataType.i16 || DataType.i8 => ints(name),
        DataType.boolean => bools(name),
        DataType.date => dates(name),
        DataType.datetime || DataType.instant => dateTimes(name),
        _ => strings(name),
      };

  // ---- rows ---------------------------------------------------------------------------------------------------------

  /// The first [n] rows.
  DataFrame head([int n = 5]) => _of(c.molapHead(_h, n));

  /// The last [n] rows.
  DataFrame tail([int n = 5]) => _of(c.molapTail(_h, n));

  /// [length] rows from the row [offset].
  DataFrame slice(int offset, int length) => _of(c.molapSlice(_h, offset, length));

  /// The rows for which the [expression] is true (`"price > 100 AND city = 'Zurich'"`).
  DataFrame filter(String expression) => using((a) => _of(c.molapFilter(_h, expression.toNativeUtf8(allocator: a))));

  /// The rows sorted by the columns [by], each in descending order where [descending] says so (all ascending if
  /// null). The sort is stable.
  DataFrame sort(List<String> by, {List<bool>? descending}) {
    if (descending != null && descending.length != by.length) {
      throw MolapException('${by.length} columns to sort by, ${descending.length} flags of descending');
    }
    return using((a) {
      Pointer<Uint8> flags = nullptr;
      if (descending != null && descending.isNotEmpty) {
        flags = a<Uint8>(descending.length);
        for (var i = 0; i < descending.length; i++) {
          flags[i] = descending[i] ? 1 : 0;
        }
      }
      return _of(c.molapSort(_h, _strings(by, a), flags, by.length));
    });
  }

  /// The rows with distinct values of the columns [subset] (of all if empty), the first of each.
  DataFrame unique([List<String> subset = const []]) =>
      using((a) => _of(c.molapUnique(_h, _strings(subset, a), subset.length)));

  /// The rows without a null in the columns [subset] (in any column if empty).
  DataFrame dropNulls([List<String> subset = const []]) =>
      using((a) => _of(c.molapDropNulls(_h, _strings(subset, a), subset.length)));

  /// The nulls of the column [name] replaced by [value], an `int`, a `double`, a `bool` or a `String`. A number is
  /// converted to the type of the column: `2` or `2.0` into a column of integers is 2, `2.5` is refused.
  DataFrame fillNull(String name, Object value) => using((a) {
        final n = name.toNativeUtf8(allocator: a);
        return switch (value) {
          bool b => _of(c.molapFillNullBool(_h, n, b ? 1 : 0)),
          int i => _of(c.molapFillNullI64(_h, n, i)),
          double d => _of(c.molapFillNullF64(_h, n, d)),
          String s => _of(c.molapFillNullStr(_h, n, s.toNativeUtf8(allocator: a))),
          _ => throw MolapException('fillNull takes an int, a double, a bool or a String: ${value.runtimeType}'),
        };
      });

  // ---- columns ------------------------------------------------------------------------------------------------------

  /// The columns [names], in that order.
  DataFrame select(List<String> names) => using((a) => _of(c.molapSelect(_h, _strings(names, a), names.length)));

  /// The frame without the columns [names].
  DataFrame drop(List<String> names) => using((a) => _of(c.molapDrop(_h, _strings(names, a), names.length)));

  /// The frame with the column [from] named [to].
  DataFrame rename(String from, String to) =>
      using((a) => _of(c.molapRename(_h, from.toNativeUtf8(allocator: a), to.toNativeUtf8(allocator: a))));

  /// The frame with the column [name] computed by the [expression] (`"price * quantity"`), in place of a column of
  /// that name or after the others.
  DataFrame withColumn(String name, String expression) =>
      using((a) => _of(c.molapWithColumn(_h, name.toNativeUtf8(allocator: a), expression.toNativeUtf8(allocator: a))));

  // ---- groups, joins ------------------------------------------------------------------------------------------------

  /// The rows grouped by the values of the columns [keys], to aggregate with [GroupBy.agg].
  GroupBy groupBy(List<String> keys) => GroupBy._(this, List.of(keys));

  /// The rows of this frame joined with those of [other] whose columns [on] (of this frame) and [rightOn] (of
  /// [other], the same names if null) are equal. A column of [other] with a name of this frame gets the [suffix]
  /// (`_right` if null).
  DataFrame join(DataFrame other,
      {required List<String> on, List<String>? rightOn, JoinType how = JoinType.inner, String? suffix}) {
    if (rightOn != null && rightOn.length != on.length) {
      throw MolapException('${on.length} left keys, ${rightOn.length} right keys');
    }
    return using((a) => _of(c.molapJoin(
          _h,
          other._h,
          _strings(on, a),
          rightOn == null ? nullptr : _strings(rightOn, a),
          on.length,
          how.name.toNativeUtf8(allocator: a),
          suffix == null ? nullptr : suffix.toNativeUtf8(allocator: a),
        )));
  }

  /// The rows of the [frames] one after the other (the columns of all of them, null where a frame lacks one).
  static DataFrame concat(List<DataFrame> frames) => using((a) {
        final p = a<Pointer<c.MolapFrame>>(frames.isEmpty ? 1 : frames.length);
        for (var i = 0; i < frames.length; i++) {
          p[i] = frames[i]._h;
        }
        final result = _of(c.molapConcat(p, frames.length));
        for (final f in frames) {
          _keepAlive(f);
        }
        return result;
      });

  // ---- reshaping and statistics -------------------------------------------------------------------------------------

  /// A row per distinct value of the [index] columns, a column per distinct value of the column [columns], the
  /// values of the column [values] aggregated.
  DataFrame pivot(
          {required List<String> index,
          required String columns,
          required String values,
          Aggregate aggregate = Aggregate.sum}) =>
      using((a) => _of(c.molapPivot(_h, _strings(index, a), index.length, columns.toNativeUtf8(allocator: a),
          values.toNativeUtf8(allocator: a), aggregate.name.toNativeUtf8(allocator: a))));

  /// The columns [values] (all but [ids] if empty) gathered into two columns, [variableName] (the name of the column)
  /// and [valueName]: a row per row and column.
  DataFrame melt(
          {required List<String> ids,
          List<String> values = const [],
          String variableName = 'variable',
          String valueName = 'value'}) =>
      using((a) => _of(c.molapMelt(_h, _strings(ids, a), ids.length, _strings(values, a), values.length,
          variableName.toNativeUtf8(allocator: a), valueName.toNativeUtf8(allocator: a))));

  /// Each distinct value of the column [name] with its number of rows (`count`), the most frequent first.
  DataFrame valueCounts(String name) => using((a) => _of(c.molapValueCounts(_h, name.toNativeUtf8(allocator: a))));

  /// A row per column: its name, type, count, unique values, nulls, most frequent value and its frequency, and for
  /// the numeric columns the mean, standard deviation, minimum, quartiles and maximum.
  DataFrame describe() => _of(c.molapDescribe(_h));

  /// A copy held in columns: a view (a filter, a sort…) computed once, independent of its source.
  DataFrame collect() => _of(c.molapCollect(_h));

  // ---- SQL ----------------------------------------------------------------------------------------------------------

  /// The result of the SQL [query] over this frame, the table `self`:
  /// `df.sql('SELECT city, SUM(units) AS units FROM self GROUP BY city ORDER BY units DESC')`. An invalid or
  /// unsupported query throws a [MolapException] saying why and where in the query. See [SqlContext] for several
  /// frames.
  DataFrame sql(String query) => using((a) => _of(c.molapSql(_h, query.toNativeUtf8(allocator: a))));

  // ---- output -------------------------------------------------------------------------------------------------------

  /// The frame as a table of text, at most [maxRows] rows.
  String toText({int maxRows = 10}) => _take(c.molapToText(_h, maxRows)) ?? '';

  @override
  String toString() => toText().trimRight();

  /// The frame as CSV text.
  String toCsv() => _take(c.molapToCsv(_h)) ?? (throw MolapException.last());

  /// The frame as a JSON array of objects.
  String toJson() => _take(c.molapToJson(_h)) ?? (throw MolapException.last());

  /// The frame as the bytes of a Parquet file.
  Uint8List toParquet() => using((a) {
        final length = a<Int64>();
        final p = c.molapToParquet(_h, length);
        if (p == nullptr) throw MolapException.last();
        try {
          return Uint8List.fromList(p.asTypedList(length.value));
        } finally {
          c.molapBytesFree(p);
        }
      });

  /// Writes the frame as CSV to the file at [path].
  void writeCsv(String path) => using((a) {
        if (c.molapWriteCsvFile(_h, path.toNativeUtf8(allocator: a)) < 0) throw MolapException.last();
      });

  /// Writes the frame as a Parquet file at [path].
  void writeParquet(String path) => using((a) {
        if (c.molapWriteParquetFile(_h, path.toNativeUtf8(allocator: a)) < 0) throw MolapException.last();
      });
}

/// The rows of a frame grouped by the values of key columns ([DataFrame.groupBy]).
final class GroupBy {
  final DataFrame _frame;
  final List<String> _keys;

  GroupBy._(this._frame, this._keys);

  /// A row per group with the [aggregations]: each `"function(column)"` or `"function(column) as name"`, the function
  /// one of `sum`, `mean`, `min`, `max`, `median`, `std`, `var`, `first`, `count` (`"count()"`), `n_unique`. A column
  /// is named after its source column (the function for `count`) unless named.
  DataFrame agg(List<String> aggregations) => using((a) => DataFrame._of(
      c.molapGroupBy(_frame._h, _strings(_keys, a), _keys.length, _strings(aggregations, a), aggregations.length)));

  /// A row per group with its number of rows, in a column `count`.
  DataFrame count() => agg(const ['count()']);
}

/// Frames under names, queried together in SQL (joins, subqueries, WITH, UNION...):
///
/// ```dart
/// final sql = SqlContext()
///   ..register('sales', sales)
///   ..register('cities', cities);
/// final result = sql.execute('SELECT c.country, SUM(s.units) AS units FROM sales s JOIN cities c ON s.city = c.name '
///     'GROUP BY c.country');
/// ```
///
/// The context keeps the frames registered (one may be disposed after registering it). Its native context is
/// released when the object is garbage collected, or at once by [dispose].
final class SqlContext implements Finalizable {
  Pointer<c.MolapContext> _handle;

  SqlContext._(this._handle) {
    _contextFinalizer.attach(this, _handle.cast(), detach: this);
  }

  /// An empty context.
  factory SqlContext() {
    final h = c.molapContextNew();
    if (h == nullptr) throw MolapException.last();
    return SqlContext._(h);
  }

  Pointer<c.MolapContext> get _h {
    if (_handle == nullptr) throw StateError('This SqlContext was disposed');
    return _handle;
  }

  /// Releases the native context now (it is released when garbage collected otherwise). The context cannot be used
  /// after; the frames registered stay valid.
  void dispose() {
    if (_handle == nullptr) return;
    _contextFinalizer.detach(this);
    c.molapContextFree(_handle.cast());
    _handle = nullptr;
  }

  /// Registers [frame] as the table [name] (in place of one of that name), and returns this context.
  SqlContext register(String name, DataFrame frame) {
    using((a) {
      if (c.molapContextRegister(_h, name.toNativeUtf8(allocator: a), frame._h) < 0) throw MolapException.last();
    });
    return this;
  }

  /// Removes the table [name]: whether there was one.
  bool unregister(String name) => using((a) {
        final r = c.molapContextUnregister(_h, name.toNativeUtf8(allocator: a));
        if (r < 0) throw MolapException.last();
        return r == 1;
      });

  /// The names of the tables, in the order they were registered.
  List<String> get tables {
    final text = _take(c.molapContextTables(_h)) ?? (throw MolapException.last());
    return text.isEmpty ? [] : text.split('\n');
  }

  /// The result of the SQL [query] over the tables. An invalid or unsupported query throws a [MolapException] saying
  /// why and where in the query.
  DataFrame execute(String query) =>
      using((a) => DataFrame._of(c.molapContextExecute(_h, query.toNativeUtf8(allocator: a))));
}

/// The version of the MOLAP library linked.
String get molapVersion => _take(c.molapVersion()) ?? '';

// ---- helpers --------------------------------------------------------------------------------------------------------

int _delimiter(String d) {
  if (d.length != 1 || d.codeUnitAt(0) > 127) throw MolapException('not an ASCII delimiter: "$d"');
  return d.codeUnitAt(0);
}

/// The string [p] (malloc'ed by the library), released; null if NULL.
String? _take(Pointer<Utf8> p) {
  if (p == nullptr) return null;
  try {
    return p.toDartString();
  } finally {
    c.molapStringFree(p);
  }
}

/// A C array of the C strings of [strings] in the arena (NULL if empty).
Pointer<Pointer<Utf8>> _strings(List<String> strings, Arena a) {
  if (strings.isEmpty) return nullptr;
  final p = a<Pointer<Utf8>>(strings.length);
  for (var i = 0; i < strings.length; i++) {
    p[i] = strings[i].toNativeUtf8(allocator: a);
  }
  return p;
}

/// Keeps [f] reachable until here (its finalizer must not release the handle during a call).
@pragma('vm:never-inline')
void _keepAlive(Object f) {}
