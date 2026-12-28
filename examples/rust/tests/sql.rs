// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

mod common;
use common::{sales, strings};
use molap::{Result, SqlContext, df};

#[test]
fn query() -> Result<()> {
    let sales = sales();
    // tag::sql-query[]
    // a frame queried in SQL is the table "self"
    let by_city = sales.sql(
        "SELECT city, SUM(units) AS units, SUM(units * price) AS revenue
         FROM self
         GROUP BY city
         ORDER BY revenue DESC",
    )?;
    // city     | units | revenue
    // Zurich   | 15    | 10550.0
    // Geneva   | 16    | 9380.0
    // Basel    | 10    | 7600.0
    // Lausanne | 6     | 5000.0
    // Bern     | 5     | 3120.0
    // Lucerne  | 3     | 1950.0
    // end::sql-query[]
    assert_eq!(by_city.columns(), ["city", "units", "revenue"]);
    assert_eq!(strings(&by_city, "city"), ["Zurich", "Geneva", "Basel", "Lausanne", "Bern", "Lucerne"]);
    assert_eq!(by_city.column_i64("units")?, [15, 16, 10, 6, 5, 3].map(Some));
    assert_eq!(by_city.column_f64("revenue")?, [10550.0, 9380.0, 7600.0, 5000.0, 3120.0, 1950.0].map(Some));
    Ok(())
}

#[test]
fn context_and_join() -> Result<()> {
    let sales = sales();
    // tag::sql-context[]
    let cantons = df!(
        "city" => ["Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Lucerne"],
        "canton" => ["ZH", "GE", "BE", "VD", "BS", "LU"],
        "population" => [1_620_000, 520_000, 1_060_000, 840_000, 200_000, 420_000],
    )?;
    // frames registered under names (the context keeps them: they may be dropped); the context is released when dropped
    let mut sql = SqlContext::new()?;
    sql.register("sales", &sales)?.register("cantons", &cantons)?;
    println!("{:?}", sql.tables()?); // ["sales", "cantons"]

    let orders = sql.execute("SELECT region, COUNT(*) AS orders FROM sales GROUP BY region ORDER BY region")?;
    // region  | orders
    // Central | 3
    // East    | 3
    // North   | 2
    // West    | 4
    // end::sql-context[]
    assert_eq!(sql.tables()?, ["sales", "cantons"]);
    assert_eq!(strings(&orders, "region"), ["Central", "East", "North", "West"]);
    assert_eq!(orders.column_i64("orders")?, [3, 3, 2, 4].map(Some));

    // tag::sql-join[]
    let top = sql.execute(
        "SELECT c.canton, SUM(s.units * s.price) AS revenue
         FROM sales s JOIN cantons c ON s.city = c.city
         GROUP BY c.canton
         ORDER BY revenue DESC
         LIMIT 3",
    )?;
    // canton | revenue
    // ZH     | 10550.0
    // GE     | 9380.0
    // BS     | 7600.0
    // end::sql-join[]
    assert_eq!(strings(&top, "canton"), ["ZH", "GE", "BS"]);
    assert_eq!(top.column_f64("revenue")?, [10550.0, 9380.0, 7600.0].map(Some));
    Ok(())
}
