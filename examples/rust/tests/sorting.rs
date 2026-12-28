// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::{sales, strings};
use molap::Result;

#[test]
fn sort_by() -> Result<()> {
    let sales = sales();
    // tag::sort-by[]
    let by_city = sales.sort(["city"], &[])?;
    let by_city_then_units = sales.sort(["city", "units"], &[])?;
    let top_sellers = sales.sort(["units"], &[true])?.head(3)?;
    // end::sort-by[]
    assert_eq!(strings(&by_city, "city")[0], "Basel");
    assert_eq!(top_sellers.column_i32("units")?, [Some(10), Some(8), Some(7)]);
    assert_eq!(by_city_then_units.column_i32("units")?[..2], [Some(2), Some(8)]);
    Ok(())
}

#[test]
fn sort_directions() -> Result<()> {
    let sales = sales();
    // tag::sort-dsl[]
    // region ascending, then units descending
    let sorted = sales.sort(["region", "units"], &[false, true])?;
    // end::sort-dsl[]
    assert_eq!(strings(&sorted, "region")[..4], ["Central", "Central", "Central", "East"]);
    assert_eq!(sorted.column_i32("units")?[..3], [Some(4), Some(3), Some(1)]);
    Ok(())
}
