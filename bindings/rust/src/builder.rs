// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! Frames built from Rust values: [`FrameBuilder`], the [`df!`](crate::df) macro and [`Column`].

use crate::date::{Date, DateTime};
use crate::error::{Error, Result, c_string, check, last_error};
use crate::frame::DataFrame;
use molap_sys as sys;
use std::ptr;

/// The values of a column, ready for MOLAP: numbers with their validity (1 where not null), or strings.
#[derive(Debug, Clone, PartialEq)]
pub struct ColumnData(Data);

#[derive(Debug, Clone, PartialEq)]
enum Data {
    F64(Vec<f64>, Option<Vec<u8>>),
    I32(Vec<i32>, Option<Vec<u8>>),
    I64(Vec<i64>, Option<Vec<u8>>),
    Bool(Vec<u8>, Option<Vec<u8>>),
    Str(Vec<Option<String>>),
    Date(Vec<i32>, Option<Vec<u8>>),
    DateTime(Vec<i64>, Option<Vec<u8>>),
}

impl ColumnData {
    /// The number of values.
    pub fn len(&self) -> usize {
        match &self.0 {
            Data::F64(v, _) => v.len(),
            Data::I32(v, _) => v.len(),
            Data::I64(v, _) => v.len(),
            Data::Bool(v, _) => v.len(),
            Data::Str(v) => v.len(),
            Data::Date(v, _) => v.len(),
            Data::DateTime(v, _) => v.len(),
        }
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }
}

/// A type whose values make a column: `f64`, `i32`, `i64`, `bool`, `&str`, `String`, [`Date`], [`DateTime`], and their
/// `Option`s (`None` is null).
pub trait Element: Sized {
    fn into_column_data(values: Vec<Self>) -> ColumnData;
}

fn split<T: Copy + Default>(values: Vec<Option<T>>) -> (Vec<T>, Option<Vec<u8>>) {
    let validity = values.iter().map(|v| v.is_some() as u8).collect();
    (values.into_iter().map(|v| v.unwrap_or_default()).collect(), Some(validity))
}

macro_rules! numeric {
    ($t:ty, $variant:ident) => {
        impl Element for $t {
            fn into_column_data(values: Vec<Self>) -> ColumnData {
                ColumnData(Data::$variant(values, None))
            }
        }
        impl Element for Option<$t> {
            fn into_column_data(values: Vec<Self>) -> ColumnData {
                let (values, validity) = split(values);
                ColumnData(Data::$variant(values, validity))
            }
        }
    };
}
numeric!(f64, F64);
numeric!(i32, I32);
numeric!(i64, I64);

impl Element for bool {
    fn into_column_data(values: Vec<Self>) -> ColumnData {
        ColumnData(Data::Bool(values.into_iter().map(u8::from).collect(), None))
    }
}

impl Element for Option<bool> {
    fn into_column_data(values: Vec<Self>) -> ColumnData {
        let (values, validity) = split(values);
        ColumnData(Data::Bool(values.into_iter().map(u8::from).collect(), validity))
    }
}

macro_rules! temporal {
    ($t:ty, $variant:ident, $value:ident) => {
        impl Element for $t {
            fn into_column_data(values: Vec<Self>) -> ColumnData {
                ColumnData(Data::$variant(values.into_iter().map(<$t>::$value).collect(), None))
            }
        }
        impl Element for Option<$t> {
            fn into_column_data(values: Vec<Self>) -> ColumnData {
                let (values, validity) = split(values);
                ColumnData(Data::$variant(values.into_iter().map(<$t>::$value).collect(), validity))
            }
        }
    };
}
temporal!(Date, Date, days);
temporal!(DateTime, DateTime, micros);

impl Element for String {
    fn into_column_data(values: Vec<Self>) -> ColumnData {
        ColumnData(Data::Str(values.into_iter().map(Some).collect()))
    }
}

impl Element for Option<String> {
    fn into_column_data(values: Vec<Self>) -> ColumnData {
        ColumnData(Data::Str(values))
    }
}

impl Element for &str {
    fn into_column_data(values: Vec<Self>) -> ColumnData {
        ColumnData(Data::Str(values.into_iter().map(|s| Some(s.to_string())).collect()))
    }
}

impl Element for Option<&str> {
    fn into_column_data(values: Vec<Self>) -> ColumnData {
        ColumnData(Data::Str(values.into_iter().map(|s| s.map(str::to_string)).collect()))
    }
}

/// What can be the values of a column: a `Vec`, an array or a slice of [`Element`]s.
pub trait IntoColumn {
    fn into_column(self) -> ColumnData;
}

impl<T: Element> IntoColumn for Vec<T> {
    fn into_column(self) -> ColumnData {
        T::into_column_data(self)
    }
}

impl<T: Element, const N: usize> IntoColumn for [T; N] {
    fn into_column(self) -> ColumnData {
        T::into_column_data(self.into())
    }
}

impl<T: Element + Clone> IntoColumn for &[T] {
    fn into_column(self) -> ColumnData {
        T::into_column_data(self.to_vec())
    }
}

impl IntoColumn for ColumnData {
    fn into_column(self) -> ColumnData {
        self
    }
}

/// A named column of values, to build a frame with [`DataFrame::new`].
#[derive(Debug, Clone, PartialEq)]
pub struct Column {
    name: String,
    data: ColumnData,
}

impl Column {
    pub fn new(name: impl Into<String>, values: impl IntoColumn) -> Self {
        Column { name: name.into(), data: values.into_column() }
    }

    pub fn name(&self) -> &str {
        &self.name
    }

    pub fn len(&self) -> usize {
        self.data.len()
    }

    pub fn is_empty(&self) -> bool {
        self.data.is_empty()
    }
}

/// Builds a frame column by column ([`DataFrame::builder`]); the columns are given to MOLAP by [`build`](Self::build).
#[derive(Debug, Clone, Default)]
pub struct FrameBuilder {
    columns: Vec<Column>,
}

impl FrameBuilder {
    pub fn new() -> Self {
        Self::default()
    }

    /// Adds the column `name` of the `values`.
    pub fn column(mut self, name: impl Into<String>, values: impl IntoColumn) -> Self {
        self.columns.push(Column::new(name, values));
        self
    }

    /// The frame of the columns added, all of the same length.
    pub fn build(self) -> Result<DataFrame> {
        build(self.columns)
    }
}

impl ColumnData {
    /// Whether a value is not null.
    fn has_value(&self) -> bool {
        match &self.0 {
            Data::Str(v) => v.iter().any(Option::is_some),
            Data::F64(_, Some(valid))
            | Data::I32(_, Some(valid))
            | Data::I64(_, Some(valid))
            | Data::Bool(_, Some(valid))
            | Data::Date(_, Some(valid))
            | Data::DateTime(_, Some(valid)) => valid.contains(&1),
            _ => !self.is_empty(),
        }
    }

    /// One more value, not null.
    fn push_value(&mut self) {
        let valid = match &mut self.0 {
            Data::F64(v, valid) => {
                v.push(0.0);
                valid
            }
            Data::I32(v, valid) | Data::Date(v, valid) => {
                v.push(0);
                valid
            }
            Data::I64(v, valid) | Data::DateTime(v, valid) => {
                v.push(0);
                valid
            }
            Data::Bool(v, valid) => {
                v.push(0);
                valid
            }
            Data::Str(v) => return v.push(Some(String::new())),
        };
        if let Some(valid) = valid {
            valid.push(1);
        }
    }
}

pub(crate) fn build(mut columns: Vec<Column>) -> Result<DataFrame> {
    let rows = columns.first().map_or(0, Column::len);
    if let Some(c) = columns.iter().find(|c| c.len() != rows) {
        return Err(Error::Shape(format!(
            "the columns of a frame must have the same length: '{}' has {} values, '{}' {}",
            columns[0].name,
            rows,
            c.name,
            c.len()
        )));
    }
    if let Some((i, c)) = columns.iter().enumerate().find(|(i, c)| columns[..*i].iter().any(|o| o.name == c.name)) {
        return Err(Error::Shape(format!("two columns named '{}' (the column {} and an earlier one)", c.name, i + 1)));
    }
    let rows = i32::try_from(rows).map_err(|_| Error::Shape(format!("too many rows for MOLAP: {rows}")))?;
    // the library takes the type of a column from its values: one without any would have none, so that `x * 2` fails. A
    // row of values is added to all the columns, then left out
    if rows < i32::MAX && columns.iter().any(|c| !c.data.has_value()) {
        columns.iter_mut().for_each(|c| c.data.push_value());
        return finish(&columns, rows + 1)?.head(rows as usize)?.collect();
    }
    finish(&columns, rows)
}

/// The frame of the `columns`, each of `rows` values.
fn finish(columns: &[Column], rows: i32) -> Result<DataFrame> {
    let names = columns.iter().map(|c| c_string(&c.name)).collect::<Result<Vec<_>>>()?;
    // SAFETY: the builder is released by molap_builder_finish, or by molap_builder_free when the guard is dropped on an
    // error (or a panic); every array passed has `rows` values (checked above) and is copied by the library.
    unsafe {
        let b = Unfinished(sys::molap_builder_new(rows));
        if b.0.is_null() {
            return Err(last_error());
        }
        for (column, name) in columns.iter().zip(&names) {
            let (b, name) = (b.0, name.as_ptr());
            let validity = |v: &Option<Vec<u8>>| v.as_ref().map_or(ptr::null(), |v| v.as_ptr());
            let status = match &column.data.0 {
                Data::F64(v, valid) => sys::molap_builder_add_f64(b, name, v.as_ptr(), validity(valid)),
                Data::I32(v, valid) => sys::molap_builder_add_i32(b, name, v.as_ptr(), validity(valid)),
                Data::I64(v, valid) => sys::molap_builder_add_i64(b, name, v.as_ptr(), validity(valid)),
                Data::Bool(v, valid) => sys::molap_builder_add_bool(b, name, v.as_ptr(), validity(valid)),
                Data::Date(v, valid) => sys::molap_builder_add_date(b, name, v.as_ptr(), validity(valid)),
                Data::DateTime(v, valid) => sys::molap_builder_add_datetime(b, name, v.as_ptr(), validity(valid)),
                Data::Str(v) => {
                    let owned = v.iter().map(|s| s.as_deref().map(c_string).transpose()).collect::<Result<Vec<_>>>()?;
                    let mut pointers: Vec<_> =
                        owned.iter().map(|s| s.as_ref().map_or(ptr::null(), |s| s.as_ptr())).collect();
                    // the library refuses a NULL array, even for an empty column
                    if pointers.is_empty() {
                        pointers.push(ptr::null());
                    }
                    sys::molap_builder_add_str(b, name, pointers.as_ptr())
                }
            };
            check(status)?;
        }
        DataFrame::from_raw(sys::molap_builder_finish(b.finish()))
    }
}

/// A builder of the library not finished yet: released by molap_builder_free when dropped.
struct Unfinished(*mut sys::molap_builder);

impl Unfinished {
    /// The builder, to be finished: no longer released by the guard.
    fn finish(self) -> *mut sys::molap_builder {
        let b = self.0;
        std::mem::forget(self);
        b
    }
}

impl Drop for Unfinished {
    fn drop(&mut self) {
        if !self.0.is_null() {
            // SAFETY: a builder of the library, neither finished nor released.
            unsafe { sys::molap_builder_free(self.0) }
        }
    }
}
