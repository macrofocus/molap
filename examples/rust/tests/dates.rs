// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::sales;
use molap::{DataType, Date, DateTime, Result, df};

#[test]
fn dates() -> Result<()> {
    let sales = sales();
    // tag::dates[]
    // the CSV reader keeps ISO dates as text: TO_DATE makes them dates
    let sales = sales.with_column("date", "TO_DATE(date)")?;
    let days: Vec<Option<Date>> = sales.column_date("date")?;
    println!("{}", days[0].unwrap()); // 2026-01-05
    let february = sales.filter("date >= TO_DATE('2026-02-01')")?; // 4 rows

    // dates and date-times (of no time zone) from Rust: molap::Date counts days since 1970-01-01, molap::DateTime
    // microseconds since 1970-01-01T00:00 (to and from std::time::SystemTime in UTC)
    let day = |d| Date::from_ymd(2026, 3, d).unwrap();
    let at = |d, h, m| DateTime::from_ymd_hms(2026, 3, d, h, m, 0).unwrap();
    let visits = df!(
        "day" => [day(1), day(2), day(3)],
        "first visit" => [at(1, 8, 30), at(2, 12, 0), at(3, 17, 45)],
    )?;
    println!("{:?}", visits.dtypes()); // [Date, Datetime]
    let first: Vec<Option<DateTime>> = visits.column_datetime("first visit")?;
    println!("{}", first[2].unwrap()); // 2026-03-03T17:45:00
    // end::dates[]
    assert_eq!(sales.dtype("date")?, DataType::Date);
    assert_eq!(days[0], Some(Date::from_ymd(2026, 1, 5).unwrap()));
    assert_eq!(february.height(), 4);
    assert_eq!(visits.dtypes(), [DataType::Date, DataType::Datetime]);
    assert_eq!(visits.column_date("day")?, [day(1), day(2), day(3)].map(Some));
    assert_eq!(first, [at(1, 8, 30), at(2, 12, 0), at(3, 17, 45)].map(Some));
    assert_eq!(first[2].unwrap().to_string(), "2026-03-03T17:45:00");
    Ok(())
}
