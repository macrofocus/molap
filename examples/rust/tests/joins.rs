// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::{sales, strings};
use molap::{DataFrame, JoinArgs, JoinType, Result, df};

fn cantons() -> Result<DataFrame> {
    // tag::cantons[]
    let cantons = df!(
        "city" => ["Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Winterthur"],
        "canton" => ["ZH", "GE", "BE", "VD", "BS", "ZH"],
    )?;
    // end::cantons[]
    Ok(cantons)
}

#[test]
fn inner_left() -> Result<()> {
    let (sales, cantons) = (sales(), cantons()?);
    // tag::inner-left[]
    let inner = sales.join(&cantons, JoinArgs::new(["city"]))?; // Lucerne is not in the cantons: its sale left out
    let left = sales.join(&cantons, JoinArgs::new(["city"]).how(JoinType::Left))?; // every sale, the canton of Lucerne null
    let full = sales.join(&cantons, JoinArgs::new(["city"]).how(JoinType::Full))?; // and Winterthur, without sales
    // end::inner-left[]
    assert_eq!(inner.height(), 11);
    assert_eq!(left.height(), 12);
    assert_eq!(full.height(), 13);
    assert_eq!(left.column_str("canton")?[9], None);
    Ok(())
}

#[test]
fn semi_anti() -> Result<()> {
    let (sales, cantons) = (sales(), cantons()?);
    // tag::semi-anti[]
    let in_cantons = sales.join(&cantons, JoinArgs::new(["city"]).how(JoinType::Semi))?; // the sales of a city in the cantons
    let elsewhere = sales.join(&cantons, JoinArgs::new(["city"]).how(JoinType::Anti))?; // the others
    // end::semi-anti[]
    assert_eq!(in_cantons.height(), 11);
    assert_eq!(in_cantons.columns(), sales.columns());
    assert_eq!(strings(&elsewhere, "city"), ["Lucerne"]);
    Ok(())
}

#[test]
fn collisions() -> Result<()> {
    let sales = sales();
    // tag::collisions[]
    let targets = df!("city" => ["Zurich", "Geneva"], "units" => [20, 15])?;
    // a column in both frames (other than the key) gets a suffix: "_right" unless given
    let vs_target = sales.join(&targets, JoinArgs::new(["city"]).suffix("_target"))?;
    // end::collisions[]
    assert_eq!(vs_target.columns(), ["date", "region", "city", "product", "units", "price", "units_target"]);
    Ok(())
}

#[test]
fn different_names() -> Result<()> {
    let sales = sales();
    // tag::join-on[]
    let towns = df!("town" => ["Zurich", "Basel"], "lake" => [true, false])?;
    let by_lake = sales.join(&towns, JoinArgs::new(["city"]).right_on(["town"]))?;
    // end::join-on[]
    assert_eq!(by_lake.height(), 5);
    assert_eq!(by_lake.column_bool("lake")?[0], Some(true));
    Ok(())
}
