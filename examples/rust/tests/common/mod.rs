// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! The data of the examples: the small table of sales of the Kotlin examples.
#![allow(dead_code)]

use molap::DataFrame;

/// The path of `sales.csv`: date, region, city, product, units, price (12 rows).
pub const SALES_CSV: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/../kotlin/src/test/resources/sales.csv");

/// The sales, read as "Creating frames" reads them.
pub fn sales() -> DataFrame {
    DataFrame::read_csv(SALES_CSV).expect("sales.csv")
}

/// The values of a column as text, for the assertions.
pub fn strings(df: &DataFrame, column: &str) -> Vec<String> {
    df.column_str(column).unwrap().into_iter().map(|v| v.unwrap_or_default()).collect()
}
