// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::strings;
use molap::{DataFrame, Result, df};

fn readings() -> Result<DataFrame> {
    // tag::data[]
    let readings = df!(
        "station" => ["Zurich", "Bern", "Basel", "Geneva"],
        "temperature" => [Some(3.5), None, Some(f64::NAN), Some(6.0)],
        "rain" => [Some(1.2), Some(0.0), None, Some(2.4)],
    )?;
    // end::data[]
    Ok(readings)
}

#[test]
fn drop() -> Result<()> {
    let readings = readings()?;
    // tag::drop[]
    let with_temperature = readings.drop_nulls(["temperature"])?; // Basel's NaN kept
    let complete = readings.drop_nulls::<_, &str>([])?; // a null in any column: dropped
    // end::drop[]
    assert_eq!(with_temperature.height(), 3);
    assert_eq!(strings(&complete, "station"), ["Zurich", "Geneva"]);
    Ok(())
}

#[test]
fn fill() -> Result<()> {
    let readings = readings()?;
    // tag::fill[]
    let zeros = readings.fill_null("rain", 0.0)?;

    // the average of the known temperatures, computed in Rust (None and NaN left out)
    let known: Vec<f64> = readings.column_f64("temperature")?.into_iter().flatten().filter(|t| !t.is_nan()).collect();
    let average = known.iter().sum::<f64>() / known.len() as f64; // 4.75
    let filled = readings.fill_null("temperature", average)?;
    // end::fill[]
    assert_eq!(zeros.column_f64("rain")?[2], Some(0.0));
    let t = filled.column_f64("temperature")?;
    assert_eq!((t[0], t[1], t[3]), (Some(3.5), Some(4.75), Some(6.0)));
    assert!(t[2].unwrap().is_nan());
    Ok(())
}

#[test]
fn statistics() -> Result<()> {
    let readings = readings()?;
    // tag::statistics-skip[]
    // statistics leave the nulls out; NaN is a number, which makes them NaN
    let stats = readings.group_by::<_, &str>([]).agg(["sum(rain) as rain", "mean(temperature) as temperature"])?;
    println!("{:?}", stats.column_f64("rain")?); // [Some(3.6)]
    println!("{:?}", stats.column_f64("temperature")?); // [Some(NaN)]
    // end::statistics-skip[]
    assert!((stats.column_f64("rain")?[0].unwrap() - 3.6).abs() < 1e-9);
    assert!(stats.column_f64("temperature")?[0].unwrap().is_nan());
    Ok(())
}
