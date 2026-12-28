// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::{sales, strings};
use molap::{Aggregate, DataFrame, Result, df};

#[test]
fn pivot() -> Result<()> {
    let sales = sales();
    // tag::pivot[]
    // a row per region, a column per product, the units sold
    let wide = sales.pivot(["region"], "product", "units", Aggregate::Sum)?;
    // region  | Laptop | Phone | Tablet
    // East    | 3.0    | 7.0   | 5.0
    // West    | 2.0    | 14.0  | 6.0
    // Central | 1.0    | 3.0   | 4.0
    // North   | 2.0    | 8.0   | null
    let counts = sales.pivot(["region"], "product", "units", Aggregate::Count)?;
    // end::pivot[]
    assert_eq!(wide.columns(), ["region", "Laptop", "Phone", "Tablet"]);
    assert_eq!(wide.column_f64("Phone")?, [Some(7.0), Some(14.0), Some(3.0), Some(8.0)]);
    assert_eq!(wide.column_f64("Tablet")?[3], None);
    assert_eq!(counts.column_i32("Laptop")?, [Some(1); 4]);
    Ok(())
}

#[test]
fn gather() -> Result<()> {
    // tag::gather[]
    let wide = df!("city" => ["Zurich", "Bern"], "2025" => [10, 4], "2026" => [12, 6])?;
    let long = wide.melt_into(["city"], ["2025", "2026"], "year", "units")?;
    // city   | year | units
    // Zurich | 2025 | 10
    // Bern   | 2025 | 4
    // Zurich | 2026 | 12
    // Bern   | 2026 | 6
    // end::gather[]
    assert_eq!(long.columns(), ["city", "year", "units"]);
    let mut rows: Vec<(String, String, i32)> = strings(&long, "city")
        .into_iter()
        .zip(strings(&long, "year"))
        .zip(long.column_i32("units")?)
        .map(|((c, y), u)| (c, y, u.unwrap()))
        .collect();
    rows.sort();
    assert_eq!(rows[0], ("Bern".to_string(), "2025".to_string(), 4));
    assert_eq!(rows.len(), 4);
    Ok(())
}

#[test]
fn concat() -> Result<()> {
    // tag::concat[]
    let january = df!("city" => ["Zurich"], "units" => [15])?;
    let february = df!("city" => ["Basel"], "units" => [10])?;
    let both = DataFrame::concat(&[&january, &february])?; // the rows of one after the other
    // end::concat[]
    assert_eq!(strings(&both, "city"), ["Zurich", "Basel"]);
    Ok(())
}
