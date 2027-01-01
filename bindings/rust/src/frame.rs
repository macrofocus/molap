// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

use crate::builder::{self, Column, FrameBuilder};
use crate::date::{Date, DateTime};
use crate::error::{CStrings, Error, Result, c_string, check, last_error, take_string};
use molap_sys as sys;
use std::ffi::CString;
use std::fmt;
use std::path::Path;
use std::ptr::{self, NonNull};
use std::str::FromStr;

/// A MOLAP data frame: columns named by strings, rows by their position. The handle is released when dropped.
///
/// Frames are immutable: every operation returns a new frame (a view of this one where MOLAP has one), and the frame
/// it came from may be dropped first.
///
/// A view is worked out from its source each time it is read, and the library calls itself once per view: in a loop that
/// adds a column or rows to the frame of the turn before, call [`collect`](Self::collect) every hundred turns or so, or
/// give all the frames to one [`concat`](Self::concat). Thousands of views over one another exhaust the stack, which
/// ends the program, and so does an expression or a query with hundreds of nested parentheses: limit the length of those
/// that come from someone else.
pub struct DataFrame {
    raw: NonNull<sys::molap_frame>,
}

// SAFETY: a frame is immutable once made, and molap.h states that frames may be used from several threads at once for
// reading (the library holds them as Kotlin/Native objects, shared between threads by its memory model; its errors are
// thread-local). Every method takes &self and only reads; Drop releases the handle once, from whichever thread.
unsafe impl Send for DataFrame {}
unsafe impl Sync for DataFrame {}

/// Another handle on the same frame (`molap_clone`): frames never change, so nothing is copied.
impl Clone for DataFrame {
    fn clone(&self) -> Self {
        // SAFETY: a valid handle; the new one is owned by the result. NULL only if the library cannot allocate.
        let raw = unsafe { sys::molap_clone(self.raw()) };
        DataFrame { raw: NonNull::new(raw).unwrap_or_else(|| panic!("molap_clone: {}", last_error())) }
    }
}

impl Drop for DataFrame {
    fn drop(&mut self) {
        // SAFETY: the handle is ours and released once.
        unsafe { sys::molap_free(self.raw.as_ptr()) }
    }
}

/// The type of a column, as MOLAP names it (`molap_column_type`).
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
#[non_exhaustive]
pub enum DataType {
    F64,
    F32,
    I64,
    I32,
    I16,
    I8,
    Bool,
    Str,
    Date,
    Datetime,
    Instant,
    Time,
    Geometry,
    Object,
    Other(String),
}

impl DataType {
    fn parse(name: &str) -> DataType {
        match name {
            "f64" => DataType::F64,
            "f32" => DataType::F32,
            "i64" => DataType::I64,
            "i32" => DataType::I32,
            "i16" => DataType::I16,
            "i8" => DataType::I8,
            "bool" => DataType::Bool,
            "str" => DataType::Str,
            "date" => DataType::Date,
            "datetime" => DataType::Datetime,
            "instant" => DataType::Instant,
            "time" => DataType::Time,
            "geometry" => DataType::Geometry,
            "object" => DataType::Object,
            other => DataType::Other(other.to_string()),
        }
    }

    /// Whether the values are numbers.
    pub fn is_numeric(&self) -> bool {
        matches!(self, DataType::F64 | DataType::F32 | DataType::I64 | DataType::I32 | DataType::I16 | DataType::I8)
    }
}

impl fmt::Display for DataType {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(match self {
            DataType::F64 => "f64",
            DataType::F32 => "f32",
            DataType::I64 => "i64",
            DataType::I32 => "i32",
            DataType::I16 => "i16",
            DataType::I8 => "i8",
            DataType::Bool => "bool",
            DataType::Str => "str",
            DataType::Date => "date",
            DataType::Datetime => "datetime",
            DataType::Instant => "instant",
            DataType::Time => "time",
            DataType::Geometry => "geometry",
            DataType::Object => "object",
            DataType::Other(name) => name,
        })
    }
}

/// How the rows of two frames are matched by [`DataFrame::join`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
#[non_exhaustive]
pub enum JoinType {
    /// The pairs of rows that match.
    #[default]
    Inner,
    /// Every row of the left frame, with the columns of its match or nulls.
    Left,
    /// Every row of the right frame.
    Right,
    /// Every row of both.
    Full,
    /// The rows of the left frame that have a match (its columns only); the key columns have the same names in both.
    Semi,
    /// The rows of the left frame that have none; the key columns have the same names in both.
    Anti,
}

impl JoinType {
    fn name(self) -> &'static str {
        match self {
            JoinType::Inner => "inner",
            JoinType::Left => "left",
            JoinType::Right => "right",
            JoinType::Full => "full",
            JoinType::Semi => "semi",
            JoinType::Anti => "anti",
        }
    }
}

/// The arguments of a join: the key columns, how rows are matched, the suffix of the right columns whose name is taken.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
#[non_exhaustive]
pub struct JoinArgs {
    /// The key columns of the left frame (and of the right one unless [right_on](Self::right_on) is given).
    pub on: Vec<String>,
    /// The key columns of the right frame, matched in order with [on](Self::on).
    pub right_on: Option<Vec<String>>,
    pub how: JoinType,
    /// Added to the name of a column of the right frame that the left frame has too (`_right` if `None`).
    pub suffix: Option<String>,
}

impl JoinArgs {
    /// An inner join on the columns `on`.
    pub fn new<I, S>(on: I) -> Self
    where
        I: IntoIterator<Item = S>,
        S: Into<String>,
    {
        JoinArgs { on: on.into_iter().map(Into::into).collect(), ..Default::default() }
    }

    pub fn how(mut self, how: JoinType) -> Self {
        self.how = how;
        self
    }

    pub fn right_on<I, S>(mut self, right_on: I) -> Self
    where
        I: IntoIterator<Item = S>,
        S: Into<String>,
    {
        self.right_on = Some(right_on.into_iter().map(Into::into).collect());
        self
    }

    pub fn suffix(mut self, suffix: impl Into<String>) -> Self {
        self.suffix = Some(suffix.into());
        self
    }
}

/// How the values of a [pivot](DataFrame::pivot) are aggregated.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
#[non_exhaustive]
pub enum Aggregate {
    #[default]
    Sum,
    Mean,
    Min,
    Max,
    First,
    Count,
}

impl Aggregate {
    fn name(self) -> &'static str {
        match self {
            Aggregate::Sum => "sum",
            Aggregate::Mean => "mean",
            Aggregate::Min => "min",
            Aggregate::Max => "max",
            Aggregate::First => "first",
            Aggregate::Count => "count",
        }
    }
}

/// The value that replaces the nulls of a column ([`DataFrame::fill_null`]): a number, a boolean, a date, a
/// date-time or a string. MOLAP gives a number the type of its column: `2.0` fills a column of integers with `2`, `2.5`
/// is refused there.
#[derive(Debug, Clone, PartialEq)]
#[non_exhaustive]
pub enum FillValue {
    F64(f64),
    I64(i64),
    Bool(bool),
    Str(String),
    Date(Date),
    DateTime(DateTime),
}

impl From<Date> for FillValue {
    fn from(v: Date) -> Self {
        FillValue::Date(v)
    }
}

impl From<DateTime> for FillValue {
    fn from(v: DateTime) -> Self {
        FillValue::DateTime(v)
    }
}

impl From<f64> for FillValue {
    fn from(v: f64) -> Self {
        FillValue::F64(v)
    }
}

impl From<i32> for FillValue {
    fn from(v: i32) -> Self {
        FillValue::I64(v as i64)
    }
}

impl From<i64> for FillValue {
    fn from(v: i64) -> Self {
        FillValue::I64(v)
    }
}

impl From<bool> for FillValue {
    fn from(v: bool) -> Self {
        FillValue::Bool(v)
    }
}

impl From<&str> for FillValue {
    fn from(v: &str) -> Self {
        FillValue::Str(v.to_string())
    }
}

impl From<String> for FillValue {
    fn from(v: String) -> Self {
        FillValue::Str(v)
    }
}

/// The rows of a frame grouped by the values of key columns ([`DataFrame::group_by`]).
pub struct GroupBy<'a> {
    frame: &'a DataFrame,
    keys: Vec<String>,
}

impl GroupBy<'_> {
    /// A row per group with the `aggregations`: each `"function(column)"` or `"function(column) as name"`, the function
    /// one of `sum`, `mean`, `min`, `max`, `median`, `std`, `var`, `first`, `count` (`"count()"`), `n_unique`,
    /// `"quantile(column, q)"` and `"percentile(column, p)"`. Nulls are left out, but `count(column)` counts every row and
    /// `n_unique` counts null as a value. A column is named after its source column (the function for `count`) unless named.
    pub fn agg<I, S>(&self, aggregations: I) -> Result<DataFrame>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
    {
        let keys = CStrings::new(&self.keys)?;
        let aggregations = CStrings::new(aggregations)?;
        // SAFETY: the arrays are valid for the call and hold as many strings as said.
        unsafe {
            DataFrame::from_raw(sys::molap_group_by(
                self.frame.raw(),
                keys.ptr(),
                keys.len(),
                aggregations.ptr(),
                aggregations.len(),
            ))
        }
    }

    /// A row per group with its number of rows, in a column `count`.
    pub fn count(&self) -> Result<DataFrame> {
        self.agg(["count()"])
    }
}

/// The path for the library, which opens the file itself; `None` for one it cannot open, read or written here then: a
/// path that is not Unicode, and on Windows one that is not ASCII, which it would read in the code page of the system.
fn path_string(path: &Path) -> Result<Option<CString>> {
    path.to_str().filter(|p| !cfg!(windows) || p.is_ascii()).map(c_string).transpose()
}

fn read_file(path: &Path) -> Result<Vec<u8>> {
    std::fs::read(path).map_err(|e| Error::Molap(format!("Cannot read {}: {e}", path.display())))
}

fn write_file(path: &Path, bytes: &[u8]) -> Result<()> {
    std::fs::write(path, bytes).map_err(|e| Error::Molap(format!("Cannot write {}: {e}", path.display())))
}

/// The whole number a value is, if it is one that an `i64` holds.
fn whole(v: f64) -> Option<i64> {
    // i64::MAX as f64 is 2⁶³, one too many
    (v.fract() == 0.0 && v >= i64::MIN as f64 && v < i64::MAX as f64).then_some(v as i64)
}

/// The bytes of text the library is given or asked for at once.
const MAX_TEXT: usize = i32::MAX as usize - 1;

/// An error if the library, whose arrays have at most `i32::MAX` values, cannot hold `length` bytes.
fn fits(length: usize, what: &str) -> Result<()> {
    if length > MAX_TEXT {
        return Err(Error::Shape(format!("{what} of {length} bytes, more than the 2 GiB MOLAP reads at once")));
    }
    Ok(())
}

/// A number of rows for the library, whose frames have at most `i32::MAX` of them.
fn rows(n: usize) -> i64 {
    n.min(i32::MAX as usize) as i64
}

fn delimiter(d: char) -> Result<std::ffi::c_char> {
    if d.is_ascii() {
        Ok(d as u8 as std::ffi::c_char)
    } else {
        Err(Error::Shape(format!("not an ASCII delimiter: {d:?}")))
    }
}

impl DataFrame {
    /// The frame of a handle returned by the library, or its last error if NULL.
    ///
    /// # Safety
    /// `raw` is NULL or a frame handle that nothing else releases.
    pub(crate) unsafe fn from_raw(raw: *mut sys::molap_frame) -> Result<DataFrame> {
        let frame = NonNull::new(raw).map(|raw| DataFrame { raw }).ok_or_else(last_error)?;
        // the columns of some views are worked out when first asked for: two of the same name are found then
        // SAFETY: a valid handle.
        check(unsafe { sys::molap_width(frame.raw()) })?;
        Ok(frame)
    }

    /// The handle, for the C API (still owned by this frame).
    pub(crate) fn raw(&self) -> *const sys::molap_frame {
        self.raw.as_ptr()
    }

    // ---- reading -----------------------------------------------------------------------------------------------------

    /// The frame of the CSV file at `path`: its first line the names of the columns, the types inferred.
    pub fn read_csv(path: impl AsRef<Path>) -> Result<DataFrame> {
        Self::read_csv_with_delimiter(path, ',')
    }

    /// As [read_csv](Self::read_csv), the values separated by `delimiter` (`';'`, `'\t'`…).
    pub fn read_csv_with_delimiter(path: impl AsRef<Path>, delimiter: char) -> Result<DataFrame> {
        let path = path.as_ref();
        let Some(name) = path_string(path)? else {
            return Self::from_str_csv_with_delimiter(&String::from_utf8_lossy(&read_file(path)?), delimiter);
        };
        // SAFETY: a valid C string; the handle is owned by the result.
        unsafe { Self::from_raw(sys::molap_read_csv_file(name.as_ptr(), self::delimiter(delimiter)?)) }
    }

    /// The frame of CSV text.
    pub fn from_str_csv(text: &str) -> Result<DataFrame> {
        Self::from_str_csv_with_delimiter(text, ',')
    }

    /// As [from_str_csv](Self::from_str_csv), the values separated by `delimiter`.
    pub fn from_str_csv_with_delimiter(text: &str, delimiter: char) -> Result<DataFrame> {
        fits(text.len(), "CSV text")?;
        let text = c_string(text)?;
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_read_csv(text.as_ptr(), self::delimiter(delimiter)?)) }
    }

    /// The frame of a JSON array of objects (nested objects as `a.b` columns).
    pub fn from_str_json(text: &str) -> Result<DataFrame> {
        fits(text.len(), "JSON text")?;
        let text = c_string(text)?;
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_read_json(text.as_ptr())) }
    }

    /// The frame of the Parquet file at `path`.
    pub fn read_parquet(path: impl AsRef<Path>) -> Result<DataFrame> {
        let path = path.as_ref();
        let Some(name) = path_string(path)? else { return Self::from_parquet_bytes(&read_file(path)?) };
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_read_parquet_file(name.as_ptr())) }
    }

    /// The frame of the bytes of a Parquet file.
    pub fn from_parquet_bytes(bytes: &[u8]) -> Result<DataFrame> {
        fits(bytes.len(), "a Parquet file")?;
        // SAFETY: the library copies `length` bytes from the slice.
        unsafe { Self::from_raw(sys::molap_read_parquet(bytes.as_ptr(), bytes.len() as i64)) }
    }

    // ---- building ----------------------------------------------------------------------------------------------------

    /// A builder of a frame from Rust values, a column at a time (see also [`df!`](crate::df)).
    pub fn builder() -> FrameBuilder {
        FrameBuilder::new()
    }

    /// The frame of the `columns`, all of the same length.
    pub fn new(columns: Vec<Column>) -> Result<DataFrame> {
        builder::build(columns)
    }

    // ---- shape -------------------------------------------------------------------------------------------------------

    /// The number of rows.
    pub fn height(&self) -> usize {
        // SAFETY: a valid handle.
        unsafe { sys::molap_height(self.raw()).max(0) as usize }
    }

    /// The number of columns.
    pub fn width(&self) -> usize {
        // SAFETY: a valid handle.
        unsafe { sys::molap_width(self.raw()).max(0) as usize }
    }

    /// (rows, columns)
    pub fn shape(&self) -> (usize, usize) {
        (self.height(), self.width())
    }

    /// The names of the columns, in order.
    pub fn columns(&self) -> Vec<String> {
        (0..self.width() as i32)
            // SAFETY: an index within the width; the string is ours.
            .filter_map(|i| unsafe { take_string(sys::molap_column_name(self.raw(), i)) })
            .collect()
    }

    /// The type of the column `name`.
    pub fn dtype(&self, name: &str) -> Result<DataType> {
        let name = c_string(name)?;
        // SAFETY: a valid handle and C string; the result is ours.
        unsafe { take_string(sys::molap_column_type(self.raw(), name.as_ptr())) }
            .map(|t| DataType::parse(&t))
            .ok_or_else(last_error)
    }

    /// The types of the columns, in order.
    pub fn dtypes(&self) -> Vec<DataType> {
        self.columns().iter().map(|c| self.dtype(c).unwrap_or(DataType::Object)).collect()
    }

    // ---- values ------------------------------------------------------------------------------------------------------

    fn read<T: Copy + Default>(
        &self,
        name: &str,
        read: unsafe extern "C" fn(*const sys::molap_frame, *const std::ffi::c_char, *mut T, *mut u8) -> i32,
    ) -> Result<(Vec<T>, Vec<u8>)> {
        let name = c_string(name)?;
        let height = self.height();
        let mut values = vec![T::default(); height];
        let mut valid = vec![0u8; height];
        // SAFETY: both arrays have room for the height of the frame.
        check(unsafe { read(self.raw(), name.as_ptr(), values.as_mut_ptr(), valid.as_mut_ptr()) })?;
        Ok((values, valid))
    }

    /// The type of the column `name`, an error unless it is numbers, or booleans where `boolean`: the library would give
    /// zeros for the values of another type. A column of no single type (`Object`) is accepted if each of its values is,
    /// and one of any type if it has no value, such as an empty column of a CSV file, which is of text.
    fn expect(&self, name: &str, boolean: bool) -> Result<DataType> {
        let dtype = self.dtype(name)?;
        let accepted = match dtype {
            DataType::Bool => boolean,
            // the library gives NaN for what is not a number, false for what is not a boolean
            DataType::Object if boolean => {
                let (values, valid) = self.read(name, sys::molap_column_bool)?;
                let texts = self.column_str(name)?;
                valid
                    .iter()
                    .zip(values)
                    .zip(texts)
                    .all(|((ok, v), t)| *ok == 0 || t.as_deref() == Some(if v != 0 { "true" } else { "false" }))
            }
            DataType::Object => {
                let values = self.optional(name, sys::molap_column_f64)?;
                !values.contains(&None) && values.iter().flatten().all(|v| !v.is_nan())
                    || values
                        .iter()
                        .zip(self.column_str(name)?)
                        .all(|(v, t)| v.is_none_or(|v| !v.is_nan() || t.as_deref() == Some("NaN")))
            }
            _ => !boolean && dtype.is_numeric(),
        };
        if accepted || self.read(name, sys::molap_column_bool)?.1.iter().all(|valid| *valid == 0) {
            Ok(dtype)
        } else {
            let wanted = if boolean { "booleans" } else { "numbers" };
            Err(Error::Molap(format!("Column '{name}' holds {dtype}, not {wanted}: read it with column_str")))
        }
    }

    /// The whole numbers of the column `name`, an error for one that is not whole or not of the type `T`.
    fn integers<T: Copy + Default + TryFrom<i64>>(
        &self,
        name: &str,
        direct: DataType,
        read: unsafe extern "C" fn(*const sys::molap_frame, *const std::ffi::c_char, *mut T, *mut u8) -> i32,
    ) -> Result<Vec<Option<T>>> {
        let refused = |v: String| Error::Molap(format!("Column '{name}' holds {v}, not a whole number of that size"));
        match self.expect(name, false)? {
            dtype if dtype == direct => self.optional(name, read),
            DataType::F64 | DataType::F32 | DataType::Object => self
                .column_f64(name)?
                .into_iter()
                .map(|v| v.map(|v| whole(v).and_then(|w| T::try_from(w).ok()).ok_or_else(|| refused(v.to_string()))))
                .map(Option::transpose)
                .collect(),
            _ => self
                .optional(name, sys::molap_column_i64)?
                .into_iter()
                .map(|v| v.map(|v| T::try_from(v).map_err(|_| refused(v.to_string()))).transpose())
                .collect(),
        }
    }

    fn optional<T: Copy + Default>(
        &self,
        name: &str,
        read: unsafe extern "C" fn(*const sys::molap_frame, *const std::ffi::c_char, *mut T, *mut u8) -> i32,
    ) -> Result<Vec<Option<T>>> {
        let (values, valid) = self.read(name, read)?;
        Ok(values.into_iter().zip(valid).map(|(v, ok)| (ok != 0).then_some(v)).collect())
    }

    /// The values of the column `name`, of numbers, as `f64`, `None` where null (integers beyond 2⁵³ rounded).
    pub fn column_f64(&self, name: &str) -> Result<Vec<Option<f64>>> {
        self.expect(name, false)?;
        self.optional(name, sys::molap_column_f64)
    }

    /// The values of the column `name`, of numbers, as 32-bit integers, `None` where null; an error if one is not whole
    /// or does not fit.
    pub fn column_i32(&self, name: &str) -> Result<Vec<Option<i32>>> {
        self.integers(name, DataType::I32, sys::molap_column_i32)
    }

    /// The values of the column `name`, of numbers, as 64-bit integers, `None` where null; an error if one is not whole.
    pub fn column_i64(&self, name: &str) -> Result<Vec<Option<i64>>> {
        self.integers(name, DataType::I64, sys::molap_column_i64)
    }

    /// The values of the column `name`, of booleans, `None` where null.
    pub fn column_bool(&self, name: &str) -> Result<Vec<Option<bool>>> {
        self.expect(name, true)?;
        Ok(self.optional(name, sys::molap_column_bool)?.into_iter().map(|v| v.map(|b| b != 0)).collect())
    }

    /// The values of the column `name`, of type `date`, as dates, `None` where null. Text holding ISO dates becomes
    /// dates with `with_column(name, "TO_DATE(name)")`.
    pub fn column_date(&self, name: &str) -> Result<Vec<Option<Date>>> {
        Ok(self.optional(name, sys::molap_column_date)?.into_iter().map(|v| v.map(Date::from_days)).collect())
    }

    /// The values of the column `name`, of type `datetime`, `instant` (read in UTC) or `date` (at midnight), as
    /// date-times, `None` where null.
    pub fn column_datetime(&self, name: &str) -> Result<Vec<Option<DateTime>>> {
        Ok(self.optional(name, sys::molap_column_datetime)?.into_iter().map(|v| v.map(DateTime::from_micros)).collect())
    }

    /// The values of the column `name` as numbers, null as NaN: no `Option` to unwrap, for computations.
    pub fn column_f64_nan(&self, name: &str) -> Result<Vec<f64>> {
        self.expect(name, false)?;
        let name = c_string(name)?;
        let mut values = vec![0.0; self.height()];
        // SAFETY: room for the height of the frame; no validity asked.
        check(unsafe { sys::molap_column_f64(self.raw(), name.as_ptr(), values.as_mut_ptr(), ptr::null_mut()) })?;
        Ok(values)
    }

    /// The values of the column `name` as text (numbers and dates formatted by MOLAP), `None` where null.
    pub fn column_str(&self, name: &str) -> Result<Vec<Option<String>>> {
        // the library writes outside its buffer from 2 GiB of text on: read in parts that stay below
        match self.dtype(name)? {
            DataType::Str => {
                let text = self.select([name])?.rename(name, "text")?.with_column("length", "LENGTH(text)")?;
                self.column_str_in_parts(name, &text.column_f64("length")?)
            }
            // of no known length
            DataType::Geometry | DataType::Object | DataType::Other(_) => {
                let parts = (0..self.height()).step_by(256).map(|from| self.slice(from, 256)?.column_str_at_once(name));
                Ok(parts.collect::<Result<Vec<_>>>()?.into_iter().flatten().collect())
            }
            // numbers, dates: short
            _ => {
                let rows = MAX_TEXT / 64;
                let parts =
                    (0..self.height()).step_by(rows).map(|from| self.slice(from, rows)?.column_str_at_once(name));
                Ok(parts.collect::<Result<Vec<_>>>()?.into_iter().flatten().collect())
            }
        }
    }

    /// The values of the column `name`, of text of the `lengths` (UTF-16 units, each at most 3 bytes of UTF-8).
    fn column_str_in_parts(&self, name: &str, lengths: &[Option<f64>]) -> Result<Vec<Option<String>>> {
        let bytes = |length: &Option<f64>| length.unwrap_or(0.0) as usize * 3;
        let mut values = Vec::with_capacity(lengths.len());
        let mut from = 0;
        while from < lengths.len() {
            let (mut to, mut total) = (from, 0);
            while to < lengths.len() && total + bytes(&lengths[to]) <= MAX_TEXT {
                total += bytes(&lengths[to]);
                to += 1;
            }
            if to == from {
                return Err(Error::Shape(format!("a value of the column '{name}' is too long to be read")));
            }
            if to - from == lengths.len() {
                return self.column_str_at_once(name);
            }
            values.extend(self.slice(from, to - from)?.column_str_at_once(name)?);
            from = to;
        }
        Ok(values)
    }

    fn column_str_at_once(&self, name: &str) -> Result<Vec<Option<String>>> {
        let name = c_string(name)?;
        let height = self.height();
        let mut offsets = vec![0i64; height + 1];
        let mut valid = vec![0u8; height];
        // SAFETY: offsets has height + 1 entries, valid height; the buffer returned holds offsets[height] bytes and is
        // released below.
        unsafe {
            let buffer = sys::molap_column_str(self.raw(), name.as_ptr(), offsets.as_mut_ptr(), valid.as_mut_ptr());
            if buffer.is_null() {
                return Err(last_error());
            }
            let bytes = std::slice::from_raw_parts(buffer as *const u8, offsets[height] as usize);
            let values = (0..height)
                .map(|i| {
                    (valid[i] != 0).then(|| {
                        String::from_utf8_lossy(&bytes[offsets[i] as usize..offsets[i + 1] as usize]).into_owned()
                    })
                })
                .collect();
            sys::molap_string_free(buffer);
            Ok(values)
        }
    }

    // ---- rows --------------------------------------------------------------------------------------------------------

    /// The first `n` rows.
    pub fn head(&self, n: usize) -> Result<DataFrame> {
        // SAFETY: a valid handle; the result is owned.
        unsafe { Self::from_raw(sys::molap_head(self.raw(), rows(n))) }
    }

    /// The last `n` rows.
    pub fn tail(&self, n: usize) -> Result<DataFrame> {
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_tail(self.raw(), rows(n))) }
    }

    /// `length` rows from the row `offset`, or as many as there are (`usize::MAX`: to the last).
    pub fn slice(&self, offset: usize, length: usize) -> Result<DataFrame> {
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_slice(self.raw(), rows(offset), rows(length))) }
    }

    /// The rows for which the `expression` is true (`"price > 100 AND city = 'Zurich'"`).
    pub fn filter(&self, expression: &str) -> Result<DataFrame> {
        let expression = c_string(expression)?;
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_filter(self.raw(), expression.as_ptr())) }
    }

    /// The rows sorted by the columns `by`, each in descending order where `descending` says so (empty: all
    /// ascending). The sort is stable.
    pub fn sort<I, S>(&self, by: I, descending: &[bool]) -> Result<DataFrame>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
    {
        let names = CStrings::new(by)?;
        if !descending.is_empty() && descending.len() != names.len() as usize {
            return Err(Error::Shape(format!(
                "{} columns to sort by, {} flags of descending",
                names.len(),
                descending.len()
            )));
        }
        let flags: Vec<u8> = descending.iter().map(|&d| d as u8).collect();
        let flags = if flags.is_empty() { ptr::null() } else { flags.as_ptr() };
        // SAFETY: the arrays have `count` entries.
        unsafe { Self::from_raw(sys::molap_sort(self.raw(), names.ptr(), flags, names.len())) }
    }

    /// The rows with distinct values of the columns `subset` (of all if empty), the first of each.
    pub fn unique<I, S>(&self, subset: I) -> Result<DataFrame>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
    {
        let names = CStrings::new(subset)?;
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_unique(self.raw(), names.ptr(), names.len())) }
    }

    /// The rows without a null in the columns `subset` (in any column if empty).
    pub fn drop_nulls<I, S>(&self, subset: I) -> Result<DataFrame>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
    {
        let names = CStrings::new(subset)?;
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_drop_nulls(self.raw(), names.ptr(), names.len())) }
    }

    /// The nulls of the column `name` replaced by `value`: an `f64`, `i32` or `i64` (of the type of the column, `2.5`
    /// refused in a column of integers), a `bool`, a string, a [`Date`] or a [`DateTime`].
    pub fn fill_null(&self, name: &str, value: impl Into<FillValue>) -> Result<DataFrame> {
        let value = value.into();
        // the library keeps the low bits of a whole number too large for the column
        let number = match value {
            FillValue::I64(v) => Some(v),
            FillValue::F64(v) if v.fract() == 0.0 => {
                Some(whole(v).unwrap_or(if v < 0.0 { i64::MIN } else { i64::MAX }))
            }
            _ => None,
        };
        if let Some(number) = number {
            let fits = match self.dtype(name)? {
                DataType::I8 => i8::try_from(number).is_ok(),
                DataType::I16 => i16::try_from(number).is_ok(),
                DataType::I32 => i32::try_from(number).is_ok(),
                DataType::I64 => !matches!(value, FillValue::F64(v) if whole(v).is_none()),
                _ => true,
            };
            if !fits {
                return Err(Error::Molap(format!(
                    "Column '{name}' cannot be filled with {value:?}: too large for its type"
                )));
            }
        }
        let name = c_string(name)?;
        // SAFETY: valid C strings.
        unsafe {
            match value {
                FillValue::Date(v) => Self::from_raw(sys::molap_fill_null_date(self.raw(), name.as_ptr(), v.days())),
                FillValue::DateTime(v) => {
                    Self::from_raw(sys::molap_fill_null_datetime(self.raw(), name.as_ptr(), v.micros()))
                }
                FillValue::F64(v) => Self::from_raw(sys::molap_fill_null_f64(self.raw(), name.as_ptr(), v)),
                FillValue::I64(v) => Self::from_raw(sys::molap_fill_null_i64(self.raw(), name.as_ptr(), v)),
                FillValue::Bool(v) => Self::from_raw(sys::molap_fill_null_bool(self.raw(), name.as_ptr(), v as u8)),
                FillValue::Str(s) => {
                    let s = c_string(&s)?;
                    Self::from_raw(sys::molap_fill_null_str(self.raw(), name.as_ptr(), s.as_ptr()))
                }
            }
        }
    }

    // ---- columns -----------------------------------------------------------------------------------------------------

    /// The columns `names`, in that order.
    pub fn select<I, S>(&self, names: I) -> Result<DataFrame>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
    {
        let names = CStrings::new(names)?;
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_select(self.raw(), names.ptr(), names.len())) }
    }

    /// The frame without the columns `names`.
    pub fn drop<I, S>(&self, names: I) -> Result<DataFrame>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
    {
        let names = CStrings::new(names)?;
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_drop(self.raw(), names.ptr(), names.len())) }
    }

    /// The frame with the column `from` named `to`.
    pub fn rename(&self, from: &str, to: &str) -> Result<DataFrame> {
        let (from, to) = (c_string(from)?, c_string(to)?);
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_rename(self.raw(), from.as_ptr(), to.as_ptr())) }
    }

    /// The frame with the column `name` computed by the `expression` (`"price * quantity"`), in place of a column of
    /// that name or after the others.
    pub fn with_column(&self, name: &str, expression: &str) -> Result<DataFrame> {
        let (name, expression) = (c_string(name)?, c_string(expression)?);
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_with_column(self.raw(), name.as_ptr(), expression.as_ptr())) }
    }

    // ---- groups, joins -----------------------------------------------------------------------------------------------

    /// The rows grouped by the values of the columns `keys`, to aggregate with [`GroupBy::agg`].
    pub fn group_by<I, S>(&self, keys: I) -> GroupBy<'_>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
    {
        GroupBy { frame: self, keys: keys.into_iter().map(|k| k.as_ref().to_string()).collect() }
    }

    /// The rows of this frame joined with those of `other` whose key columns are equal (see [`JoinArgs`]).
    pub fn join(&self, other: &DataFrame, args: JoinArgs) -> Result<DataFrame> {
        let left = CStrings::new(&args.on)?;
        let right = args.right_on.as_ref().map(CStrings::new).transpose()?;
        if right.as_ref().is_some_and(|right| right.len() != left.len()) {
            let right = right.map_or(0, |right| right.len());
            return Err(Error::Shape(format!("{} left keys, {right} right keys", left.len())));
        }
        let how = c_string(args.how.name())?;
        let suffix = args.suffix.as_deref().map(c_string).transpose()?;
        // SAFETY: the arrays have `count` entries; NULL right_on and suffix take the defaults.
        unsafe {
            Self::from_raw(sys::molap_join(
                self.raw(),
                other.raw(),
                left.ptr(),
                right.as_ref().map_or(ptr::null(), |r| r.ptr()),
                left.len(),
                how.as_ptr(),
                suffix.as_ref().map_or(ptr::null(), |s| s.as_ptr()),
            ))
        }
    }

    /// The rows of the `frames` one after the other (the columns of all of them, null where a frame lacks one).
    pub fn concat(frames: &[&DataFrame]) -> Result<DataFrame> {
        let handles: Vec<*const sys::molap_frame> = frames.iter().map(|f| f.raw()).collect();
        // SAFETY: the handles are valid while the frames are borrowed.
        unsafe { Self::from_raw(sys::molap_concat(handles.as_ptr(), handles.len() as i32)) }
    }

    /// The rows of this frame then those of `other`.
    pub fn vstack(&self, other: &DataFrame) -> Result<DataFrame> {
        Self::concat(&[self, other])
    }

    // ---- reshaping and statistics ------------------------------------------------------------------------------------

    /// A row per distinct value of the `index` columns, a column per distinct value of the column `columns`, the values
    /// of the column `values` aggregated by `aggregate`.
    pub fn pivot<I, S>(&self, index: I, columns: &str, values: &str, aggregate: Aggregate) -> Result<DataFrame>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
    {
        let index = CStrings::new(index)?;
        let (columns, values, aggregate) = (c_string(columns)?, c_string(values)?, c_string(aggregate.name())?);
        // SAFETY: as above.
        unsafe {
            Self::from_raw(sys::molap_pivot(
                self.raw(),
                index.ptr(),
                index.len(),
                columns.as_ptr(),
                values.as_ptr(),
                aggregate.as_ptr(),
            ))
        }
    }

    /// The columns `values` (all but `ids` if empty) gathered into two columns, `variable` (the name of the column) and
    /// `value`: a row per row and column.
    pub fn melt<I, S, J, T>(&self, ids: I, values: J) -> Result<DataFrame>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
        J: IntoIterator<Item = T>,
        T: AsRef<str>,
    {
        self.melt_into(ids, values, "variable", "value")
    }

    /// As [melt](Self::melt), the two columns named `variable_name` and `value_name`.
    pub fn melt_into<I, S, J, T>(&self, ids: I, values: J, variable_name: &str, value_name: &str) -> Result<DataFrame>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
        J: IntoIterator<Item = T>,
        T: AsRef<str>,
    {
        let (ids, values) = (CStrings::new(ids)?, CStrings::new(values)?);
        let (variable, value) = (c_string(variable_name)?, c_string(value_name)?);
        // SAFETY: as above.
        unsafe {
            Self::from_raw(sys::molap_melt(
                self.raw(),
                ids.ptr(),
                ids.len(),
                values.ptr(),
                values.len(),
                variable.as_ptr(),
                value.as_ptr(),
            ))
        }
    }

    /// Each distinct value of the column `name` with its number of rows (`count`), the most frequent first.
    pub fn value_counts(&self, name: &str) -> Result<DataFrame> {
        let name = c_string(name)?;
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_value_counts(self.raw(), name.as_ptr())) }
    }

    /// A row per column: its name, type, count, unique values, nulls, most frequent value and its frequency, and for
    /// the numeric columns the mean, standard deviation, minimum, quartiles and maximum.
    pub fn describe(&self) -> Result<DataFrame> {
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_describe(self.raw())) }
    }

    /// A copy held in columns: a view (a filter, a sort…) computed once, independent of its source.
    pub fn collect(&self) -> Result<DataFrame> {
        // SAFETY: as above.
        unsafe { Self::from_raw(sys::molap_collect(self.raw())) }
    }

    // ---- output ------------------------------------------------------------------------------------------------------

    /// The frame as a table of text, at most `max_rows` rows.
    pub fn to_text(&self, max_rows: usize) -> String {
        // SAFETY: the string is ours.
        unsafe { take_string(sys::molap_to_text(self.raw(), max_rows.min(i32::MAX as usize) as i32)) }
            .unwrap_or_default()
    }

    /// The frame as CSV text. CSV has no null: a null is an empty value, and where the frame has a single column, an
    /// empty line, which reading skips (use Parquet to keep them). The text ends at the first NUL character of a value,
    /// if there is one; [write_csv](Self::write_csv) writes it all.
    pub fn to_csv(&self) -> Result<String> {
        // SAFETY: as above.
        unsafe { take_string(sys::molap_to_csv(self.raw())) }.ok_or_else(last_error)
    }

    /// The frame as a JSON array of objects.
    pub fn to_json(&self) -> Result<String> {
        // SAFETY: as above.
        unsafe { take_string(sys::molap_to_json(self.raw())) }.ok_or_else(last_error)
    }

    /// The frame as the bytes of a Parquet file.
    pub fn to_parquet(&self) -> Result<Vec<u8>> {
        let mut length = 0i64;
        // SAFETY: the bytes returned are `length` long, copied, then released.
        unsafe {
            let p = sys::molap_to_parquet(self.raw(), &mut length);
            if p.is_null() {
                return Err(last_error());
            }
            let bytes = std::slice::from_raw_parts(p, length as usize).to_vec();
            sys::molap_bytes_free(p);
            Ok(bytes)
        }
    }

    /// Writes the frame as CSV to the file at `path`.
    pub fn write_csv(&self, path: impl AsRef<Path>) -> Result<()> {
        let path = path.as_ref();
        let Some(name) = path_string(path)? else { return write_file(path, self.to_csv()?.as_bytes()) };
        // SAFETY: a valid handle and C string.
        check(unsafe { sys::molap_write_csv_file(self.raw(), name.as_ptr()) })
    }

    /// Writes the frame as a Parquet file at `path`.
    pub fn write_parquet(&self, path: impl AsRef<Path>) -> Result<()> {
        let path = path.as_ref();
        let Some(name) = path_string(path)? else { return write_file(path, &self.to_parquet()?) };
        // SAFETY: as above.
        check(unsafe { sys::molap_write_parquet_file(self.raw(), name.as_ptr()) })
    }
}

/// The frame as a table of text (at most 10 rows; `{:.N}` for N rows).
impl fmt::Display for DataFrame {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let text = self.to_text(f.precision().unwrap_or(10));
        f.write_str(text.trim_end_matches('\n'))
    }
}

impl fmt::Debug for DataFrame {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let (rows, columns) = self.shape();
        writeln!(f, "DataFrame: {rows} rows × {columns} columns")?;
        write!(f, "{self}")
    }
}

/// CSV text parsed into a frame: `let df: DataFrame = "a,b\n1,2".parse()?`.
impl FromStr for DataFrame {
    type Err = Error;

    fn from_str(text: &str) -> Result<Self> {
        DataFrame::from_str_csv(text)
    }
}
