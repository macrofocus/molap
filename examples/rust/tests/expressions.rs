// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::{sales, strings};
use molap::{Error, Result};

#[test]
fn expression_columns() -> Result<()> {
    let sales = sales();
    // tag::expression-columns[]
    let df = sales
        .with_column("revenue", "units * price")?
        .with_column("size", "IF units >= 5 THEN 'large' ELSE 'small'")?
        .with_column("label", "UPPER(LEFT(city, 3)) + '-' + product")?;
    println!("{:?}", df.column_f64("revenue")?[0]); // Some(3600.0)
    println!("{:?}", df.column_str("size")?[1]); // Some("large")
    println!("{:?}", df.column_str("label")?[0]); // Some("ZUR-Laptop")
    // end::expression-columns[]
    assert_eq!(df.column_f64("revenue")?[0], Some(3600.0));
    assert_eq!(df.column_str("size")?[1].as_deref(), Some("large"));
    assert_eq!(df.column_str("label")?[0].as_deref(), Some("ZUR-Laptop"));
    assert_eq!(df.dtype("revenue")?, molap::DataType::F64);
    assert_eq!(df.dtype("size")?, molap::DataType::Str);
    Ok(())
}

#[test]
fn operators() -> Result<()> {
    let sales = sales();
    // tag::operators[]
    let df = sales
        .with_column("discounted", "ROUND(price * 0.9)")?
        .with_column("eastern big", "region = 'East' AND units > 4")?
        .with_column("power", "2 ^ 10 + (7 % 4)")?
        .with_column("row", "ROW() + 1")?; // the position of the row, from 0
    // end::operators[]
    assert_eq!(df.column_f64("discounted")?[0], Some(1080.0));
    let eastern: Vec<_> = df.column_bool("eastern big")?.into_iter().take(6).flatten().collect();
    assert_eq!(eastern, [false, false, true, false, false, true]);
    assert_eq!(df.column_f64("power")?[0], Some(1027.0));
    assert_eq!(df.column_i32("row")?[11], Some(12));
    Ok(())
}

#[test]
fn field_names() -> Result<()> {
    let sales = sales();
    // tag::field-names[]
    let df = sales
        .rename("price", "unit price")?
        // a name with spaces, or one that clashes with a keyword, in brackets
        .with_column("revenue", "units * [unit price]")?
        // a computed column can use another
        .with_column("big", "revenue > 5000")?;
    let big = df.filter("big")?;
    // end::field-names[]
    assert_eq!(strings(&big, "city"), ["Geneva", "Basel"]);
    Ok(())
}

#[test]
fn parse_errors() -> Result<()> {
    let sales = sales();
    // tag::parse-errors[]
    match sales.filter("units * * price") {
        Err(Error::Molap(message)) => println!("{message}"), // Unexpected '*' (at position 8 in "units * * price")
        Err(other) => println!("{other}"),
        Ok(_) => unreachable!(),
    }
    // end::parse-errors[]
    let message = sales.filter("units * * price").unwrap_err().to_string();
    assert!(message.contains("position 8"), "{message}");
    Ok(())
}
