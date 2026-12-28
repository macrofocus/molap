// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The data of the examples: the small table of sales of the Kotlin examples.
import 'dart:io';

import 'package:molap/molap.dart';

/// The path of `sales.csv`: date, region, city, product, units, price (12 rows).
final salesCsv = File('../kotlin/src/test/resources/sales.csv').absolute.path;

/// The sales, read as "Creating frames" reads them.
DataFrame sales() => DataFrame.readCsv(salesCsv);

/// The same, for a test whose snippets name their frame `sales`.
DataFrame salesFrame() => sales();
