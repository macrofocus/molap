// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! MOLAP data frames in Rust: a safe binding over the C library of MOLAP (`molap.h`).
//!
//! A [`DataFrame`] owns a handle to a MOLAP frame and releases it when dropped. Every operation returns a new frame and
//! leaves its input as it was (filters, sorts and computed columns are views of their source in MOLAP; [`DataFrame::collect`]
//! copies one into columns). Expressions are in MOLAP's language: `"price > 100 AND city = 'Zurich'"`,
//! `"price * quantity"`, `"IF quantity > 10 THEN 'bulk' ELSE 'retail'"`.
//!
//! The [guide](https://www.molap.org/documentation/rust/) has examples of every operation. The C library is downloaded when
//! the crate `molap-sys` is compiled first; on Windows, `molap.dll` must be beside the program (the
//! [README](https://crates.io/crates/molap) says more).
//!
//! SQL queries a frame ([`DataFrame::sql`], the table `self`) or several registered in a [`SqlContext`]; dates go in and
//! out as [`Date`] and [`DateTime`].
//!
//! ```no_run
//! use molap::DataFrame;
//!
//! let sales = DataFrame::read_csv("sales.csv")?;
//! let big = sales.with_column("revenue", "units * price")?.filter("revenue > 4000")?;
//! println!("{big}");
//! # Ok::<(), molap::Error>(())
//! ```

mod builder;
mod date;
mod error;
mod frame;
mod sql;

pub use builder::{Column, ColumnData, Element, FrameBuilder, IntoColumn};
pub use date::{Date, DateTime, ParseDateError};
pub use error::{Error, Result};
pub use frame::{Aggregate, DataFrame, DataType, FillValue, GroupBy, JoinArgs, JoinType};
pub use sql::SqlContext;

/// The version of the MOLAP library linked.
pub fn version() -> String {
    // SAFETY: molap_version returns a malloc'ed, NUL-terminated string that we own.
    unsafe { error::take_string(molap_sys::molap_version()) }.unwrap_or_default()
}

/// A frame of the named columns, each an array or a `Vec` of values (`f64`, `i32`, `i64`, `bool`, `&str`, `String`,
/// [`Date`], [`DateTime`], or `Option`s of them for nulls), all of the same length:
///
/// ```
/// let cities = molap::df!(
///     "city" => ["Zurich", "Geneva", "Basel"],
///     "population" => [443_037, 209_061, 177_571],
///     "area" => [87.88, 15.93, 23.91],
/// )?;
/// assert_eq!(cities.shape(), (3, 3));
/// # Ok::<(), molap::Error>(())
/// ```
#[macro_export]
macro_rules! df {
    ($($name:expr => $values:expr),+ $(,)?) => {
        $crate::DataFrame::builder()
            $(.column($name, $values))+
            .build()
    };
}
