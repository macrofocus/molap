// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::{sales, strings};
use molap::Result;

#[test]
fn group_sum() -> Result<()> {
    let sales = sales();
    // tag::group-sum[]
    let units_by_region = sales.group_by(["region"]).agg(["sum(units)"])?;
    // region  | units
    // East    | 15
    // West    | 22
    // Central | 8
    // North   | 10
    // end::group-sum[]
    assert_eq!(strings(&units_by_region, "region"), ["East", "West", "Central", "North"]);
    assert_eq!(units_by_region.column_i64("units")?, [Some(15), Some(22), Some(8), Some(10)]);
    Ok(())
}

#[test]
fn group_aggregate() -> Result<()> {
    let sales = sales();
    // tag::group-aggregate[]
    let summary = sales.group_by(["product"]).agg([
        "sum(units)",
        "mean(price) as average price",
        "count() as orders",
        "n_unique(city) as cities",
        "median(units) as median units",
    ])?;
    // end::group-aggregate[]
    assert_eq!(summary.columns(), ["product", "units", "average price", "orders", "cities", "median units"]);
    assert_eq!(strings(&summary, "product"), ["Laptop", "Phone", "Tablet"]);
    assert_eq!(summary.column_i32("orders")?, [Some(4), Some(5), Some(3)]);
    assert_eq!(summary.column_f64("median units")?, [Some(2.0), Some(7.0), Some(5.0)]);
    Ok(())
}

#[test]
fn group_keys() -> Result<()> {
    let sales = sales();
    // tag::group-keys[]
    let by_region_and_product = sales.group_by(["region", "product"]).agg(["sum(units)"])?;
    let orders = sales.group_by(["city"]).count()?; // a column "count"
    let largest_first = orders.sort(["count"], &[true])?;
    // end::group-keys[]
    assert_eq!(by_region_and_product.columns(), ["region", "product", "units"]);
    assert_eq!(by_region_and_product.height(), 11);
    assert_eq!(largest_first.column_i32("count")?, [Some(3), Some(2), Some(2), Some(2), Some(2), Some(1)]);
    assert_eq!(strings(&largest_first, "city")[0], "Zurich");
    Ok(())
}

#[test]
fn whole_frame() -> Result<()> {
    let sales = sales();
    // tag::group-all[]
    // no key: one row, the aggregations of the whole frame
    let totals = sales.group_by::<_, &str>([]).agg(["sum(units) as units", "mean(price) as average price"])?;
    // end::group-all[]
    assert_eq!(totals.column_i64("units")?, [Some(55)]);
    Ok(())
}
