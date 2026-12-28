// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::SALES_CSV;
use molap::{DataFrame, DataType, Result, df};

#[test]
fn from_columns() -> Result<()> {
    // tag::from-columns[]
    let cities = df!(
        "city" => ["Zurich", "Geneva", "Basel"],
        "population" => [443_037, 209_061, 177_571],
        "area" => [87.88, 15.93, 23.91],
    )?;
    // end::from-columns[]
    assert_eq!(cities.columns(), ["city", "population", "area"]);
    assert_eq!(cities.dtypes(), [DataType::Str, DataType::I32, DataType::F64]);
    assert_eq!(cities.column_i32("population")?[1], Some(209_061));
    Ok(())
}

#[test]
fn builder() -> Result<()> {
    // tag::builder[]
    let cities = DataFrame::builder()
        .column("city", vec!["Zurich", "Geneva", "Basel"])
        .column("population", vec![443_037i64, 209_061, 177_571])
        .column("area", vec![Some(87.88), Some(15.93), None]) // a missing value
        .build()?;
    // end::builder[]
    assert_eq!(cities.height(), 3);
    assert_eq!(cities.dtype("population")?, DataType::I64);
    assert_eq!(cities.column_f64("area")?[2], None);
    Ok(())
}

#[test]
fn from_objects() -> Result<()> {
    // tag::from-objects[]
    struct City {
        name: String,
        population: i32,
        area: f64,
    }
    let list = [City { name: "Zurich".into(), population: 443_037, area: 87.88 },
        City { name: "Geneva".into(), population: 209_061, area: 15.93 }];

    // a column per field, collected from the structs
    let cities = DataFrame::builder()
        .column("city", list.iter().map(|c| c.name.as_str()).collect::<Vec<_>>())
        .column("density", list.iter().map(|c| c.population as f64 / c.area).collect::<Vec<_>>())
        .build()?;
    // end::from-objects[]
    assert_eq!(cities.column_str("city")?[1].as_deref(), Some("Geneva"));
    assert_eq!(cities.column_f64("density")?[0], Some(443_037.0 / 87.88));
    Ok(())
}

#[test]
fn from_csv() -> Result<()> {
    // tag::from-csv[]
    let sales = DataFrame::read_csv(SALES_CSV)?;
    println!("{:?}", sales.columns()); // ["date", "region", "city", "product", "units", "price"]
    println!("{}", sales.height()); // 12
    // end::from-csv[]
    assert_eq!(sales.height(), 12);
    assert_eq!(sales.columns(), ["date", "region", "city", "product", "units", "price"]);
    Ok(())
}
