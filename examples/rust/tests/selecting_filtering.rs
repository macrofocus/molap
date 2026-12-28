// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::{sales, strings};
use molap::Result;

#[test]
fn columns() -> Result<()> {
    let sales = sales();
    // tag::select-columns[]
    let slim = sales.select(["city", "units"])?;
    let no_date = sales.drop(["date"])?;
    let renamed = sales.rename("units", "quantity")?;

    // the numeric columns, from the types of the columns
    let numeric: Vec<String> =
        sales.columns().into_iter().zip(sales.dtypes()).filter(|(_, t)| t.is_numeric()).map(|(c, _)| c).collect();
    let numbers = sales.select(&numeric)?; // units, price
    // end::select-columns[]
    assert_eq!(slim.columns(), ["city", "units"]);
    assert_eq!(no_date.width(), 5);
    assert_eq!(numbers.columns(), ["units", "price"]);
    assert_eq!(renamed.columns()[4], "quantity");
    Ok(())
}

#[test]
fn rows() -> Result<()> {
    let sales = sales();
    // tag::rows[]
    let first_three = sales.head(3)?;
    let last_two = sales.tail(2)?;
    let skip_ten = sales.slice(10, 2)?;
    let city = &sales.column_str("city")?[0]; // Some("Zurich")
    // end::rows[]
    assert_eq!(first_three.height(), 3);
    assert_eq!(strings(&last_two, "city"), ["Lausanne", "Basel"]);
    assert_eq!(skip_ten.height(), 2);
    assert_eq!(city.as_deref(), Some("Zurich"));
    Ok(())
}

#[test]
fn filter() -> Result<()> {
    let sales = sales();
    // tag::filter[]
    let zurich = sales.filter("city = 'Zurich'")?;
    let big_orders = sales.filter("units >= 5 AND product != 'Laptop'")?;
    // end::filter[]
    assert_eq!(zurich.height(), 3);
    assert_eq!(big_orders.column_i32("units")?, [Some(10), Some(7), Some(5), Some(6), Some(8)]);
    Ok(())
}

#[test]
fn xs() -> Result<()> {
    let sales = sales();
    // tag::xs[]
    // the rows of the values given
    let zurich_phones = sales.filter("city = 'Zurich' AND product = 'Phone'")?;
    // the rows of distinct values, the first of each
    let products = sales.unique(["product"])?;
    // end::xs[]
    assert_eq!(zurich_phones.height(), 1);
    assert_eq!(strings(&products, "product"), ["Laptop", "Phone", "Tablet"]);
    Ok(())
}
