// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The data of the examples: the small table of sales of the Kotlin examples.
import Foundation
import MOLAP

/// The path of `sales.csv`: date, region, city, product, units, price (12 rows).
let salesCSV = URL(fileURLWithPath: #filePath)
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    .deletingLastPathComponent()
    .appendingPathComponent("kotlin/src/test/resources/sales.csv").path

/// The sales, read as "Creating frames" reads them.
func sales() throws -> DataFrame { try DataFrame(csvFile: salesCSV) }
