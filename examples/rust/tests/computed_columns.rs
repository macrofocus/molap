// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::{sales, strings};
use molap::{DataType, Result};

#[test]
fn computed() -> Result<()> {
    let sales = sales();
    // tag::add-computed[]
    // computed a whole column at a time by MOLAP, from its expression
    let df = sales.with_column("revenue", "units * price")?;
    let total: f64 = df.column_f64("revenue")?.into_iter().flatten().sum();
    println!("{total}"); // 37600
    // end::add-computed[]
    assert_eq!(total, 37_600.0);
    Ok(())
}

#[test]
fn several() -> Result<()> {
    let sales = sales();
    // tag::add-several[]
    let df = sales.with_column("revenue", "units * price")?.with_column("label", "product + ' in ' + city")?;
    // end::add-several[]
    assert_eq!(strings(&df, "label")[0], "Laptop in Zurich");
    Ok(())
}

#[test]
fn insert_replace() -> Result<()> {
    let sales = sales();
    // tag::insert-replace[]
    // a column of the same name is replaced, in its place
    let doubled = sales.with_column("units", "units * 2")?;
    let cents = sales.with_column("cents", "ROUND(price * 100)")?.drop(["price"])?;
    // computed in Rust, then added as a column
    let ids: Vec<i32> = (1..=sales.height() as i32).collect();
    let numbered = molap::DataFrame::builder().column("id", ids).build()?;
    // end::insert-replace[]
    assert_eq!(doubled.columns(), sales.columns());
    assert_eq!(doubled.column_i32("units")?[0], Some(6));
    assert_eq!(cents.column_f64("cents")?[0], Some(120_000.0));
    assert_eq!(numbered.dtype("id")?, DataType::I32);
    assert_eq!(numbered.height(), 12);
    Ok(())
}
