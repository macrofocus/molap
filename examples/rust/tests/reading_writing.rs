// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::{SALES_CSV, sales};
use molap::{DataFrame, Result};

#[test]
fn csv() -> Result<()> {
    // tag::csv[]
    let sales = DataFrame::read_csv(SALES_CSV)?;
    let semicolons = DataFrame::from_str_csv_with_delimiter("city;units\nZurich;3\nBern;4", ';')?;

    let text = sales.select(["city", "units"])?.head(2)?.to_csv()?;
    // city,units
    // Zurich,3
    // Geneva,10
    // end::csv[]
    assert_eq!(semicolons.height(), 2);
    assert_eq!(text.replace("\r\n", "\n"), "city,units\nZurich,3\nGeneva,10\n");
    Ok(())
}

#[test]
fn json() -> Result<()> {
    let sales = sales();
    // tag::json[]
    let json = sales.select(["city", "units"])?.head(2)?.to_json()?;
    // [{"city":"Zurich","units":3},{"city":"Geneva","units":10}]

    let back = DataFrame::from_str_json(&json)?;
    // end::json[]
    assert_eq!(
        json.split_whitespace().collect::<String>(),
        r#"[{"city":"Zurich","units":3},{"city":"Geneva","units":10}]"#
    );
    assert_eq!(back.column_i32("units")?[1], Some(10));
    Ok(())
}

#[test]
fn parquet() -> Result<()> {
    let sales = sales();
    let folder = std::env::temp_dir().join(format!("molap-examples-{}", std::process::id()));
    std::fs::create_dir_all(&folder).unwrap();
    let file = folder.join("sales.parquet");
    // tag::parquet[]
    sales.write_parquet(&file)?;
    let again = DataFrame::read_parquet(&file)?;

    // or in memory, as bytes
    let bytes: Vec<u8> = sales.to_parquet()?;
    let same = DataFrame::from_parquet_bytes(&bytes)?;
    // end::parquet[]
    std::fs::remove_dir_all(&folder).unwrap();
    assert_eq!(again.height(), 12);
    assert_eq!(again.columns(), sales.columns());
    assert_eq!(again.column_f64("price")?[0], Some(1200.0));
    assert_eq!(same.shape(), (12, 6));
    Ok(())
}
