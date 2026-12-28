// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::{sales, strings};
use molap::Result;

#[test]
fn column_statistics() -> Result<()> {
    let sales = sales();
    // tag::column-statistics[]
    let stats = sales.group_by::<_, &str>([]).agg([
        "sum(units) as sum",
        "mean(units) as mean",     // 4.583…
        "median(units) as median", // 4.0
        "min(price) as min",       // 480.0
        "max(price) as max",       // 1200.0
        "std(units) as std",       // the sample standard deviation
    ])?;
    println!("{stats}");
    // end::column-statistics[]
    assert_eq!(stats.column_i64("sum")?, [Some(55)]);
    assert_eq!(stats.column_f64("median")?, [Some(4.0)]);
    assert_eq!(stats.column_f64("min")?, [Some(480.0)]);
    Ok(())
}

#[test]
fn describe() -> Result<()> {
    let sales = sales();
    // tag::describe[]
    let summary = sales.describe()?;
    // a row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max
    // end::describe[]
    assert_eq!(
        summary.columns(),
        [
            "name", "type", "count", "unique", "nulls", "top", "freq", "mean", "std", "min", "p25", "median", "p75",
            "max"
        ]
    );
    assert_eq!(summary.height(), 6);
    Ok(())
}

#[test]
fn value_counts() -> Result<()> {
    let sales = sales();
    // tag::value-counts[]
    let products = sales.value_counts("product")?;
    // product | count
    // Phone   | 5
    // Laptop  | 4
    // Tablet  | 3
    // end::value-counts[]
    assert_eq!(products.columns(), ["product", "count"]);
    assert_eq!(strings(&products, "product"), ["Phone", "Laptop", "Tablet"]);
    assert_eq!(products.column_i64("count")?, [Some(5), Some(4), Some(3)]);
    Ok(())
}
