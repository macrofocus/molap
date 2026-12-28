# molap

Data frames of [MOLAP](https://www.molap.org), the data frame library of Macrofocus, in Dart: a binding with dart:ffi
over its C library, libmolap. Reading CSV, JSON and Parquet, filters and computed columns in MOLAP's expression
language, sorting, grouping, joins, reshaping, statistics and SQL.

```dart
import 'package:molap/molap.dart';

void main() {
  final sales = DataFrame.readCsv('sales.csv');
  final big = sales.filter('units >= 5').withColumn('revenue', 'units * price');
  print(big.sql('SELECT city, SUM(revenue) AS revenue FROM self GROUP BY city'));
}
```

The build hook of the package gives Dart libmolap for macOS arm64, Linux x64 and arm64, and Windows x64: the archive
of the platform, downloaded from www.molap.org at the version pinned and checked by SHA-256. Another libmolap is given
in the application's `pubspec.yaml`:

```yaml
hooks:
  user_defines:
    molap:
      lib: path/to/libmolap.dylib
```

Documentation: <https://www.molap.org/documentation/>
