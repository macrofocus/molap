// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! The binding against the C library: every wrapper called, its result checked.
use molap::{Aggregate, DataFrame, DataType, Date, DateTime, Error, JoinArgs, JoinType, SqlContext, df};
use std::sync::Arc;

const SALES: &str = "city,product,price,quantity\nZurich,apple,1.5,10\nZurich,pear,2.0,4\nBern,apple,1.2,7\nGeneva,pear,2.5,\nBern,pear,2.1,3\n";

fn sales() -> DataFrame {
    DataFrame::from_str_csv(SALES).unwrap()
}

#[test]
fn version() {
    assert!(molap::version().starts_with("20"), "{}", molap::version());
}

#[test]
fn shape_names_types() {
    let df = sales();
    assert_eq!(df.shape(), (5, 4));
    assert_eq!(df.columns(), ["city", "product", "price", "quantity"]);
    assert_eq!(df.dtype("price").unwrap(), DataType::F64);
    assert_eq!(df.dtypes()[0], DataType::Str);
    assert!(df.dtypes()[3].is_numeric());
    assert!(matches!(df.dtype("nope"), Err(Error::Molap(_))));
}

#[test]
fn values_with_nulls() {
    let df = sales();
    assert_eq!(df.column_str("city").unwrap()[3].as_deref(), Some("Geneva"));
    assert_eq!(df.column_f64("quantity").unwrap()[3], None);
    assert_eq!(df.column_i32("quantity").unwrap()[0], Some(10));
    assert_eq!(df.column_i64("quantity").unwrap()[4], Some(3));
    assert!(df.column_f64_nan("quantity").unwrap()[3].is_nan());
}

#[test]
fn errors_carry_the_message() {
    let err = sales().filter("cost > 3").unwrap_err();
    assert!(err.to_string().contains("cost"), "{err}");
    assert!(matches!(sales().select(["a\0b"]), Err(Error::Nul(_))));
    assert!(matches!(DataFrame::read_csv("/no/such/file.csv"), Err(Error::Molap(_))));
}

#[test]
fn builder_and_macro() {
    let df = df!(
        "x" => [1.5, 2.5, 3.5],
        "maybe" => vec![Some(1.0), None, Some(3.0)],
        "n" => [1, 2, 3],
        "big" => [1i64 << 40, 2, 3],
        "flag" => [true, false, true],
        "name" => vec![Some("a"), None, Some("c")],
        "owned" => vec!["p".to_string(), "q".to_string(), "r".to_string()],
    )
    .unwrap();
    assert_eq!(df.shape(), (3, 7));
    assert_eq!(df.column_f64("maybe").unwrap(), [Some(1.0), None, Some(3.0)]);
    assert_eq!(df.column_i64("big").unwrap()[0], Some(1 << 40));
    assert_eq!(df.column_bool("flag").unwrap(), [Some(true), Some(false), Some(true)]);
    assert_eq!(df.column_str("name").unwrap(), [Some("a".into()), None, Some("c".into())]);
    assert_eq!(df.dtype("n").unwrap(), DataType::I32);
    assert_eq!(df.dtype("big").unwrap(), DataType::I64);
    assert!(matches!(df!("a" => [1, 2], "b" => [1]), Err(Error::Shape(_))));
    let empty = DataFrame::builder().column("a", Vec::<f64>::new()).column("s", Vec::<&str>::new()).build().unwrap();
    assert_eq!(empty.shape(), (0, 2));
}

#[test]
fn rows() {
    let df = sales();
    assert_eq!(df.head(2).unwrap().height(), 2);
    assert_eq!(df.tail(1).unwrap().column_str("city").unwrap()[0].as_deref(), Some("Bern"));
    assert_eq!(df.slice(1, 2).unwrap().column_str("product").unwrap(), [Some("pear".into()), Some("apple".into())]);
    let sorted = df.sort(["city", "price"], &[false, true]).unwrap();
    assert_eq!(sorted.column_f64("price").unwrap()[0], Some(2.1));
    assert!(df.sort(["city"], &[true, false]).is_err());
    assert_eq!(df.unique(["city"]).unwrap().height(), 3);
    assert_eq!(df.unique::<_, &str>([]).unwrap().height(), 5);
    assert_eq!(df.drop_nulls::<_, &str>([]).unwrap().height(), 4);
    assert_eq!(df.fill_null("quantity", 0).unwrap().column_f64("quantity").unwrap()[3], Some(0.0));
}

#[test]
fn columns() {
    let df = sales();
    assert_eq!(df.select(["price", "city"]).unwrap().columns(), ["price", "city"]);
    assert_eq!(df.drop(["price"]).unwrap().width(), 3);
    assert_eq!(df.rename("city", "town").unwrap().columns()[0], "town");
    let revenue = df.with_column("revenue", "price * quantity").unwrap();
    assert_eq!(revenue.column_f64("revenue").unwrap()[0], Some(15.0));
    let replaced = df.with_column("price", "price * 2").unwrap();
    assert_eq!(replaced.columns(), df.columns());
    assert_eq!(replaced.column_f64("price").unwrap()[0], Some(3.0));
}

#[test]
fn groups_and_joins() {
    let df = sales();
    let g = df
        .group_by(["city"])
        .agg(["sum(quantity) as units", "mean(price)", "count()"])
        .unwrap()
        .sort(["city"], &[])
        .unwrap();
    assert_eq!(g.columns(), ["city", "units", "price", "count"]);
    assert_eq!(g.column_f64("units").unwrap(), [Some(10.0), Some(0.0), Some(14.0)]);
    assert_eq!(df.group_by(["product"]).count().unwrap().height(), 2);

    let cantons = df!("city" => ["Zurich", "Bern"], "canton" => ["ZH", "BE"]).unwrap();
    assert_eq!(df.join(&cantons, JoinArgs::new(["city"])).unwrap().height(), 4);
    assert_eq!(df.join(&cantons, JoinArgs::new(["city"]).how(JoinType::Left)).unwrap().height(), 5);
    assert_eq!(df.join(&cantons, JoinArgs::new(["city"]).how(JoinType::Anti)).unwrap().height(), 1);
    let towns = cantons.rename("city", "town").unwrap();
    let j = df.join(&towns, JoinArgs::new(["city"]).right_on(["town"]).how(JoinType::Semi));
    assert!(j.is_err(), "a semi join matches columns of the same names");
    let suffixed = df
        .join(
            &df.select(["city", "price"]).unwrap().unique(["city"]).unwrap(),
            JoinArgs::new(["city"]).suffix("_first"),
        )
        .unwrap();
    assert!(suffixed.columns().contains(&"price_first".to_string()));

    let both = DataFrame::concat(&[&df, &df]).unwrap();
    assert_eq!(both.height(), 10);
    assert_eq!(df.vstack(&df).unwrap().height(), 10);
}

#[test]
fn reshaping_and_statistics() {
    let df = sales();
    let wide = df.pivot(["city"], "product", "quantity", Aggregate::Sum).unwrap();
    assert_eq!(wide.columns(), ["city", "apple", "pear"]);
    let long = df.select(["city", "price", "quantity"]).unwrap().melt(["city"], Vec::<&str>::new()).unwrap();
    assert_eq!(long.shape(), (10, 3));
    let named = df.melt_into(["city"], ["price"], "what", "amount").unwrap();
    assert_eq!(named.columns(), ["city", "what", "amount"]);
    let counts = df.value_counts("city").unwrap();
    assert_eq!(counts.column_str("city").unwrap()[0].as_deref().map(|c| c == "Zurich" || c == "Bern"), Some(true));
    assert_eq!(counts.column_i64("count").unwrap()[0], Some(2));
    let summary = df.describe().unwrap(); // a row per column
    assert_eq!(summary.height(), 4);
    assert_eq!(summary.column_f64("mean").unwrap()[2], Some(1.86));
    assert_eq!(df.filter("price > 2").unwrap().collect().unwrap().height(), 2);
}

#[test]
fn output_round_trips() {
    let df = sales();
    let csv = df.to_csv().unwrap();
    assert_eq!(DataFrame::from_str_csv(&csv).unwrap().shape(), (5, 4));
    let parsed: DataFrame = csv.parse().unwrap();
    assert_eq!(parsed.height(), 5);
    let json = df.to_json().unwrap();
    assert_eq!(DataFrame::from_str_json(&json).unwrap().height(), 5);
    let bytes = df.to_parquet().unwrap();
    assert_eq!(DataFrame::from_parquet_bytes(&bytes).unwrap().shape(), (5, 4));

    let dir = std::env::temp_dir().join(format!("molap-rust-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    df.write_csv(dir.join("s.csv")).unwrap();
    df.write_parquet(dir.join("s.parquet")).unwrap();
    assert_eq!(DataFrame::read_csv(dir.join("s.csv")).unwrap().height(), 5);
    assert_eq!(DataFrame::read_parquet(dir.join("s.parquet")).unwrap().height(), 5);
    std::fs::remove_dir_all(dir).unwrap();

    let text = format!("{df}");
    assert!(text.contains("Geneva"), "{text}");
    assert!(format!("{df:?}").starts_with("DataFrame: 5 rows × 4 columns"));
}

#[test]
fn derived_frames_outlive_their_source() {
    let filtered = {
        let df = sales();
        df.filter("price > 2").unwrap()
    };
    assert_eq!(filtered.column_str("city").unwrap(), [Some("Geneva".into()), Some("Bern".into())]);
}

#[test]
fn frames_are_shared_between_threads() {
    let df = Arc::new(sales().with_column("revenue", "price * quantity").unwrap());
    let handles: Vec<_> = (0..8)
        .map(|i| {
            let df = Arc::clone(&df);
            std::thread::spawn(move || {
                for _ in 0..50 {
                    let g = df.group_by(["city"]).agg(["sum(revenue)"]).unwrap();
                    assert_eq!(g.height(), 3);
                    assert!(df.filter(&format!("quantity > {}", i % 5)).is_ok());
                    // errors are per thread
                    let err = df.filter(&format!("nothing{i} > 1")).unwrap_err();
                    assert!(err.to_string().contains(&format!("nothing{i}")), "{err}");
                }
            })
        })
        .collect();
    for h in handles {
        h.join().unwrap();
    }
}

#[test]
fn sql_over_one_frame() {
    let revenue = sales()
        .sql("SELECT city, SUM(price * quantity) AS revenue, COUNT(*) AS n FROM self GROUP BY city ORDER BY revenue DESC")
        .unwrap();
    assert_eq!(revenue.columns(), ["city", "revenue", "n"]);
    assert_eq!(revenue.column_str("city").unwrap()[0].as_deref(), Some("Zurich"));
    let r = revenue.column_f64("revenue").unwrap();
    assert_eq!(r[0], Some(23.0));
    assert!((r[1].unwrap() - 14.7).abs() < 1e-9);
    assert_eq!(r[2], None); // Geneva: a null quantity, last
    let err = sales().sql("SELECT city, ROW_NUMBER() OVER () FROM self").unwrap_err();
    assert!(matches!(err, Error::Molap(_)), "{err}");
    assert!(matches!(sales().sql("SELECT \0"), Err(Error::Nul(_))));
}

#[test]
fn sql_context() {
    let mut ctx = SqlContext::new().unwrap();
    assert!(ctx.tables().unwrap().is_empty());
    {
        // the context keeps the frames: they may be dropped once registered
        let cities = DataFrame::from_str_csv("name,country\nZurich,CH\nBern,CH\nParis,FR\n").unwrap();
        ctx.register("sales", &sales()).unwrap().register("cities", &cities).unwrap();
    }
    assert_eq!(ctx.tables().unwrap(), ["sales", "cities"]);
    let joined = ctx
        .execute(
            "SELECT c.country, SUM(s.quantity) AS units FROM sales s \
             LEFT JOIN cities c ON s.city = c.name GROUP BY c.country ORDER BY 1",
        )
        .unwrap();
    assert_eq!(joined.column_str("country").unwrap(), [Some("CH".into()), None]);
    assert_eq!(joined.column_i64("units").unwrap()[0], Some(24));
    let err = ctx.execute("SELECT nope FROM sales").unwrap_err();
    assert!(err.to_string().contains("Unknown column 'nope'"), "{err}");
    assert!(ctx.unregister("cities").unwrap());
    assert!(!ctx.unregister("cities").unwrap());
    assert!(ctx.execute("SELECT * FROM cities").is_err());
    assert_eq!(format!("{ctx:?}"), r#"SqlContext { tables: ["sales"] }"#);
    // a context moves to another thread
    let h =
        std::thread::spawn(move || ctx.execute("SELECT COUNT(*) AS n FROM sales").unwrap().column_i64("n").unwrap());
    assert_eq!(h.join().unwrap(), [Some(5)]);
}

#[test]
fn contexts_and_clones_are_released() {
    let df = sales();
    for i in 0..20_000 {
        let copy = df.clone();
        let mut ctx = SqlContext::new().unwrap();
        ctx.register("t", &copy).unwrap();
        drop(copy);
        if i % 5_000 == 0 {
            assert_eq!(ctx.execute("SELECT * FROM t").unwrap().height(), 5);
        }
    }
}

#[test]
fn clone_is_another_handle() {
    let a = sales().filter("price > 2").unwrap();
    let b = a.clone();
    drop(a);
    assert_eq!(b.column_str("city").unwrap(), [Some("Geneva".into()), Some("Bern".into())]);
    let frames = [b.clone(), b];
    assert_eq!(DataFrame::concat(&frames.iter().collect::<Vec<_>>()).unwrap().height(), 4);
}

#[test]
fn dates_in_and_out() {
    let day = |d| Date::from_ymd(2026, 3, d).unwrap();
    let df = df!(
        "day" => [day(1), day(2), day(3)],
        "maybe" => [Some(day(1)), None, Some(Date::from_ymd(1969, 12, 31).unwrap())],
        "at" => [
            DateTime::from_ymd_hms(2026, 3, 1, 8, 30, 0).unwrap(),
            DateTime::from_ymd_hms(2026, 3, 2, 12, 0, 0).unwrap().plus_micros(250),
            DateTime::from_micros(-1),
        ],
    )
    .unwrap();
    assert_eq!(df.dtypes(), [DataType::Date, DataType::Date, DataType::Datetime]);
    assert_eq!(df.column_date("day").unwrap(), [Some(day(1)), Some(day(2)), Some(day(3))]);
    assert_eq!(df.column_date("maybe").unwrap()[1], None);
    assert_eq!(df.column_date("maybe").unwrap()[2].unwrap().days(), -1);
    let at = df.column_datetime("at").unwrap();
    assert_eq!(at[1].unwrap().to_string(), "2026-03-02T12:00:00.000250");
    assert_eq!(at[2].unwrap().to_string(), "1969-12-31T23:59:59.999999");
    // a date read as a date-time is its midnight
    assert_eq!(df.column_datetime("day").unwrap()[0], Some(day(1).at_midnight()));
    // the expression language and SQL see them as dates
    assert_eq!(df.filter("day >= TO_DATE('2026-03-02')").unwrap().height(), 2);
    let years = df.with_column("year", "YEAR(day)").unwrap();
    assert_eq!(years.column_i32("year").unwrap()[0], Some(2026));
    let last = df.sql("SELECT MAX(day) AS last FROM self").unwrap();
    assert_eq!(last.column_date("last").unwrap(), [Some(day(3))]);
    // text to dates
    let text = DataFrame::from_str_csv("d,t\n2026-01-05,2026-01-05T10:15:30\n2024-02-29,\n").unwrap();
    let parsed = text.with_column("d", "TO_DATE(d)").unwrap().with_column("t", "TO_DATETIME(t)").unwrap();
    assert_eq!(
        parsed.column_date("d").unwrap(),
        [Some("2026-01-05".parse().unwrap()), Some("2024-02-29".parse().unwrap())]
    );
    assert_eq!(parsed.column_datetime("t").unwrap(), [Some("2026-01-05T10:15:30".parse().unwrap()), None]);
    // round trip through Parquet, which keeps date-times to the microsecond
    let back = DataFrame::from_parquet_bytes(&df.to_parquet().unwrap()).unwrap();
    assert_eq!(back.column_date("maybe").unwrap(), df.column_date("maybe").unwrap());
    assert_eq!(back.column_datetime("at").unwrap(), df.column_datetime("at").unwrap());
    assert!(sales().column_date("price").is_err());
}

#[test]
fn fill_null_of_each_type() {
    let df = DataFrame::from_str_csv("n,x,ok,s,key\n1,1.5,true,a,k1\n,,,,k2\n").unwrap();
    assert_eq!(df.dtypes()[..4], [DataType::I32, DataType::F64, DataType::Bool, DataType::Str]);
    let n = df.fill_null("n", 7).unwrap();
    assert_eq!((n.dtype("n").unwrap(), n.column_i32("n").unwrap()[1]), (DataType::I32, Some(7)));
    let n = df.fill_null("n", 2.0).unwrap();
    assert_eq!((n.dtype("n").unwrap(), n.column_i32("n").unwrap()[1]), (DataType::I32, Some(2)));
    let err = df.fill_null("n", 2.5).unwrap_err();
    assert!(err.to_string().contains("2.5"), "{err}");
    let x = df.fill_null("x", 7).unwrap();
    assert_eq!((x.dtype("x").unwrap(), x.column_f64("x").unwrap()[1]), (DataType::F64, Some(7.0)));
    let ok = df.fill_null("ok", false).unwrap();
    assert_eq!(ok.column_bool("ok").unwrap(), [Some(true), Some(false)]);
    let s = df.fill_null("s", "none").unwrap();
    assert_eq!(s.column_str("s").unwrap()[1].as_deref(), Some("none"));
}

#[test]
fn builder_errors_release_the_builder() {
    // a string refused after the builder of the library was made and a column added: the builder is freed
    for _ in 0..2_000 {
        let nul = DataFrame::builder().column("a", [1.0]).column("s", ["x\0y"]).build();
        assert!(matches!(nul, Err(Error::Nul(_))));
    }
    // two columns of one name: refused (the library would keep the first's values under both)
    let dup = DataFrame::builder().column("a", [1.0, 2.0]).column("a", [3.0, 4.0]).build();
    assert!(matches!(dup, Err(Error::Shape(_))), "{dup:?}");
}
